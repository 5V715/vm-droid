#!/usr/bin/env python3
"""Tests the encrypted data disk in QEMU: install, unlock, recovery, update and damaged disks.

This program plays the phone. It hands over the keys on a serial port in place of vsock, and types
commands into a terminal of the running desktop to look at Linux from the inside.
"""
import hashlib
import json
import pathlib
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time

here = pathlib.Path(__file__).parent
sys.path.insert(0, str(here / "agent"))
import fake_phone  # noqa: E402
import glassvm_agent as agent  # noqa: E402
import glassvm_files  # noqa: E402
from fake_phone import DISK_FORMAT, DISK_KEY, DISK_PROGRESS, DISK_RECOVER, DISK_RESULT, DISK_UNLOCK, \
    RECOVERY_KEY, two_keys  # noqa: E402

OUT = here / "out"
SYSTEM, NEWER, DATA, HALF = OUT / "rootfs.img", OUT / "rootfs-newer.img", OUT / "data-disk.img", OUT / "data-half.img"
VERSION = int((here / "overlay/etc/glassvm/version").read_text())
OWNED = "/usr/share/glassvm/owned-files"
DROPPED = "/usr/local/bin/glassvm-gltest"  # a file of the project that the "newer" image has no more
NEW_KEY = DISK_KEY[::-1]
GIB = 1 << 30
folder = tempfile.TemporaryDirectory()  # the socket, and what the guest sees as the phone's files
STREAM = folder.name + "/disk"
PHONE = pathlib.Path(folder.name, "phone")
PHONE.mkdir()


class Machine:
    """One boot of the VM."""

    def __init__(self, name, data=DATA, system=SYSTEM, version=VERSION):
        print(f"\n==== {name}", flush=True)
        self.start = time.time()
        self.version = version  # of the system disk
        self.console = OUT / f"console-disk-{name}.log"
        self.qemu = subprocess.Popen([
            "qemu-system-aarch64", "-M", "virt", "-cpu", "cortex-a72", "-smp", "4", "-m", "3072", "-nographic",
            "-kernel", str(OUT / "vmlinuz"), "-initrd", str(OUT / "initrd.img"),
            *fake_phone.disk_arguments(system, data, STREAM),
            "-append", f"{fake_phone.DISK_BOOT} rw console=ttyAMA0 drm_kms_helper.fbdev_emulation=0 "
                       "glassvm.gpu=software glassvm.listen=tcp",
            "-netdev", f"user,id=n,hostfwd=tcp:127.0.0.1:{agent.CONTROL_PORT}-:{agent.CONTROL_PORT}"
                       f",hostfwd=tcp:127.0.0.1:{glassvm_files.FILES_PORT}-:{glassvm_files.FILES_PORT}",
            "-device", "virtio-net-pci,netdev=n", "-device", "virtio-gpu-pci",
        ], stdin=subprocess.DEVNULL, stdout=open(self.console, "wb"), stderr=subprocess.STDOUT)
        self.control = None
        self.answers = 0

    def __enter__(self):
        return self

    def __exit__(self, *_):
        if self.qemu.poll() is None:
            self.qemu.kill()
            self.qemu.wait()
        text = self.console.read_bytes()
        assert RECOVERY_KEY not in text, "the recovery key is in the log"

    def say(self, *text):
        print(f"[{time.time() - self.start:4.0f} s]", *text, flush=True)

    def hello(self):
        """Waits for the agent. QEMU accepts before the guest listens, so only data counts."""
        deadline = time.time() + 600
        while time.time() < deadline:
            assert self.qemu.poll() is None, "QEMU ended"
            try:
                sock = socket.create_connection(("127.0.0.1", agent.CONTROL_PORT), timeout=5)
                sock.settimeout(60)
                kind, info = agent.read_msg(sock)
                assert kind == agent.HELLO, kind
                self.control = sock
                threading.Thread(target=self.share_folder, daemon=True).start()
                info = json.loads(info)
                self.say("HELLO", info)
                assert type(info.get("image")) is int and info["image"] == self.version, "HELLO has the wrong image version"
                return info
            except OSError:
                time.sleep(2)
        raise AssertionError("the guest agent did not answer")

    def share_folder(self):
        while self.qemu.poll() is None:
            try:
                with socket.create_connection(("127.0.0.1", glassvm_files.FILES_PORT), timeout=5) as sock:
                    sock.settimeout(None)
                    fake_phone.serve(sock, str(PHONE))
            except OSError:
                pass
            time.sleep(1)

    def keys(self, *events):
        for code, value in events:
            agent.write_msg(self.control, agent.INPUT, struct.pack(">HHi", agent.EV_KEY, code, value))
            time.sleep(0.3)

    def run(self, command):
        """Runs a shell command in a new terminal and returns what it printed."""
        self.answers += 1
        answer = PHONE / f"answer-{self.console.stem}-{self.answers}"
        for _ in range(4):  # the desktop may not take keys yet right after its start
            self.keys((125, 1), (28, 1), (28, 0), (125, 0))  # Super+Enter
            time.sleep(8)
            typed = f"{{ {command}; echo END; }} > /tmp/answer 2>&1; cp /tmp/answer /home/glass/Android/{answer.name}; exit"
            agent.write_msg(self.control, agent.TEXT, typed.encode())
            time.sleep(2)
            self.keys((28, 1), (28, 0))
            deadline = time.time() + 45
            while time.time() < deadline:
                assert self.qemu.poll() is None, "QEMU ended"
                if answer.exists() and answer.read_text().endswith("END\n"):
                    text = answer.read_text()[:-4].strip()
                    self.say(f"$ {command}\n{text}")
                    return text
                time.sleep(1)
        raise AssertionError(f"no answer to: {command}")

    def shutdown(self):
        agent.write_msg(self.control, agent.SHUTDOWN)
        self.qemu.wait(timeout=240)
        self.say("shut down")


def luks_header(path):
    """The description of the container: JSON after the first 4096 bytes."""
    with open(path, "rb") as file:
        assert file.read(6) == b"LUKS\xba\xbe", "there is no LUKS header"
        file.seek(4096)
        return json.loads(file.read(12288).split(b"\0")[0])


def check_header():
    header = luks_header(DATA)
    slots = {number: (slot["key_size"], slot["area"]["encryption"], slot["kdf"]) for number, slot in header["keyslots"].items()}
    print("slots:", slots)
    assert header["segments"]["0"]["encryption"] == "aes-xts-plain64"
    assert set(slots) == {"0", "1"} and all(slot[:2] == (64, "aes-xts-plain64") for slot in slots.values())
    disk, recovery = slots["0"][2], slots["1"][2]
    assert disk["type"] == "pbkdf2" and disk["iterations"] == 1000
    assert recovery["type"] == "argon2id" and recovery["memory"] <= 262144 and recovery["cpus"] <= 2


def refused(link, kind, payload, why):
    error, _ = link.request(kind, payload)
    print("refused:", error, flush=True)
    assert why in error, error
    assert link.state() == "locked"


def accepted(link, kind, payload):
    error, progress = link.request(kind, payload)
    assert not error, error
    assert progress == sorted(progress) and (not progress or progress[-1] == 100), progress
    return progress


def install():
    fake_phone.new_data_disk(DATA)
    with Machine("1-install") as vm:
        with fake_phone.DiskLink(STREAM) as link:
            assert link.state() == "blank"
            progress = accepted(link, DISK_FORMAT, two_keys(DISK_KEY, RECOVERY_KEY))
        assert len(progress) > 10, progress
        vm.say(f"installed, {len(progress)} progress messages")
        assert vm.hello()["version"] == VERSION
        root = vm.run("findmnt -n -o SOURCE,FSTYPE,OPTIONS /; findmnt -n -o SIZE /").split()
        assert root[:2] == ["/dev/mapper/vmdroid", "ext4"], root
        assert {"rw", "noatime", "discard"} <= set(root[2].split(",")), root
        # For the later boots: a file of the person, and changes that an update has to undo.
        vm.run(f"echo mine > ~/kept; ls {DROPPED}; sudo touch /usr/local/lib/glassvm/stale; echo changed | sudo tee /etc/asound.conf")
        vm.run("sudo mkdir /usr/local/lib/mine; echo mine | sudo tee /usr/local/bin/mine /usr/local/lib/mine/file; sync")
        vm.shutdown()
    used = DATA.stat().st_blocks * 512
    print(f"the data disk takes {used / GIB:.2f} GiB of {DATA.stat().st_size / GIB:.0f}")
    assert used < 5 * GIB, "the data disk is not sparse"
    check_header()


def unlock():
    with Machine("2-unlock") as vm:
        with fake_phone.DiskLink(STREAM) as link:
            assert link.state() == "locked"
            refused(link, DISK_UNLOCK, NEW_KEY, "wrong key")
            refused(link, DISK_FORMAT, two_keys(NEW_KEY, RECOVERY_KEY), "not blank")
        # The phone may come back. A serial port has no connections, so the guest only notices a
        # change of phones if there is a moment without one. With vsock each has its own.
        time.sleep(2)
        with fake_phone.DiskLink(STREAM) as link:
            assert link.state() == "locked"
            assert accepted(link, DISK_UNLOCK, DISK_KEY) == []  # nothing to update
        vm.hello()
        vm.shutdown()


def recover():
    with Machine("3-recover") as vm:
        with fake_phone.DiskLink(STREAM) as link:
            assert link.state() == "locked"
            refused(link, DISK_RECOVER, two_keys(RECOVERY_KEY[:-1] + b"2", NEW_KEY), "wrong key")
            accepted(link, DISK_RECOVER, two_keys(RECOVERY_KEY, NEW_KEY))
        vm.hello()
        assert vm.run("cat ~/kept") == "mine"
        vm.shutdown()
    check_header()
    with Machine("4-new-key") as vm:
        with fake_phone.DiskLink(STREAM) as link:
            assert link.state() == "locked"
            refused(link, DISK_UNLOCK, DISK_KEY, "wrong key")
            accepted(link, DISK_UNLOCK, NEW_KEY)
        vm.hello()
        vm.shutdown()


def debugfs(image, *commands):
    result = subprocess.run([shutil.which("debugfs") or "/usr/sbin/debugfs", "-w", image], input="\n".join(commands) + "\n",
                            text=True, check=True, capture_output=True)
    print(result.stdout, result.stderr, flush=True)


def newer_system():
    """The system disk with a higher version, one file of the project more and one less."""
    subprocess.run(["cp", "--sparse=always", SYSTEM, NEWER], check=True)
    version, marker, owned = (pathlib.Path(folder.name, name) for name in ("version", "marker", "owned"))
    debugfs(NEWER, f"dump {OWNED} {owned}")
    paths = owned.read_text().splitlines()
    assert DROPPED in paths and "/usr/local" not in paths, paths
    paths.remove(DROPPED)
    owned.write_text("\n".join([*paths, "/usr/local/bin/marker"]) + "\n")
    version.write_text(f"{VERSION + 1}\n")
    marker.write_text("new\n")
    debugfs(NEWER, "rm /etc/glassvm/version", f"write {version} /etc/glassvm/version", f"write {marker} /usr/local/bin/marker",
            f"rm {OWNED}", f"write {owned} {OWNED}", f"rm {DROPPED}")


def update():
    """A newer system disk replaces what the project owns, and nothing else."""
    newer_system()
    with Machine("5-update", system=NEWER, version=VERSION + 1) as vm:
        with fake_phone.DiskLink(STREAM) as link:
            assert link.state() == "locked"
            progress = accepted(link, DISK_UNLOCK, NEW_KEY)
        assert progress, "no progress was reported"
        assert vm.hello()["version"] == VERSION + 1
        found = vm.run("cat /etc/glassvm/version /usr/local/bin/marker").splitlines()
        assert found == [str(VERSION + 1), "new"], found
        found = vm.run("cat ~/kept /usr/local/bin/mine /usr/local/lib/mine/file").splitlines()
        assert found == ["mine"] * 3, "the update touched the person's files"
        found = vm.run(f"ls {DROPPED} /usr/local/lib/glassvm/stale").splitlines()
        assert len(found) == 2 and all("No such file" in line for line in found), "what the image no longer has is still there"
        found = vm.run("cat /etc/asound.conf").splitlines()
        assert found == (here / "overlay/etc/asound.conf").read_text().splitlines(), "a file of the project was not updated"

        # Last, the table with the root directory's entry is wiped, and the power goes.
        table = r"dumpe2fs /dev/mapper/vmdroid 2>/dev/null | sed -n 's/.*Inode table at \([0-9]*\).*/\1/p' | head -1"
        vm.run(f"sudo sync; sudo dd if=/dev/zero of=/dev/mapper/vmdroid bs=4096 count=1 conv=fsync seek=$(sudo {table})")


def damaged_files():
    with Machine("6-damaged-files") as vm, fake_phone.DiskLink(STREAM) as link:
        assert link.state() == "locked"
        for _ in range(2):
            refused(link, DISK_UNLOCK, NEW_KEY, "the Linux file system is damaged")
        vm.say("both refused")


def interrupted():
    """The power goes in the middle of an install: the next start says so and does not boot it."""
    fake_phone.new_data_disk(HALF)
    with Machine("7-interrupted", data=HALF) as vm:
        with fake_phone.DiskLink(STREAM) as link:
            assert link.state() == "blank"
            agent.write_msg(link.sock, DISK_FORMAT, two_keys(DISK_KEY, RECOVERY_KEY))
            while True:
                kind, payload = agent.read_msg(link.sock)
                assert kind == DISK_PROGRESS, (kind, payload)
                if payload[0] >= 20:
                    break
        vm.say(f"power off at {payload[0]} %")
    with Machine("8-half-installed", data=HALF), fake_phone.DiskLink(STREAM) as link:
        assert link.state() == "locked"
        for _ in range(2):
            refused(link, DISK_UNLOCK, DISK_KEY, "the install did not finish")


HEADER = 16384  # each of the two copies: 4096 bytes with the checksum, then JSON


def without_key_slots():
    """The power goes inside the very first format: there is a header, but no key yet."""
    with open(HALF, "r+b") as file:
        for at in (0, HEADER):
            file.seek(at)
            header = bytearray(file.read(HEADER))
            text = json.loads(header[4096:].split(b"\0")[0])
            text["keyslots"] = {}
            for digest in text["digests"].values():
                digest["keyslots"] = []
            header[4096:] = json.dumps(text).encode().ljust(HEADER - 4096, b"\0")
            header[448:512] = bytes(64)  # the checksum is taken with zeros in its place
            header[448:480] = hashlib.sha256(header).digest()
            file.seek(at)
            file.write(header)
    with Machine("9-no-key-slots", data=HALF), fake_phone.DiskLink(STREAM) as link:
        assert link.state() == "locked"
        refused(link, DISK_UNLOCK, DISK_KEY, "the install did not finish")
        refused(link, DISK_RECOVER, two_keys(RECOVERY_KEY, b""), "the install did not finish")


def damaged_header():
    """Both copies of the header are unreadable. That is not a blank disk, and nothing formats it."""
    with open(HALF, "r+b") as file:
        for at in (0, HEADER):
            file.seek(at + 4096)
            file.write(b"x" * 1000)
        file.seek(0)
        before = file.read(16 << 20)
    with Machine("10-damaged-header", data=HALF) as vm, fake_phone.DiskLink(STREAM) as link:
        kind, payload = agent.read_msg(link.sock)
        assert (kind, payload) == (DISK_RESULT, b"the disk's header is damaged"), (kind, payload)
        agent.write_msg(link.sock, DISK_FORMAT, two_keys(DISK_KEY, RECOVERY_KEY))
        link.sock.settimeout(10)
        try:
            raise AssertionError(f"the guest answered {agent.read_msg(link.sock)}")
        except TimeoutError:
            vm.say("the format was ignored")
    with open(HALF, "rb") as file:
        assert file.read(16 << 20) == before, "the damaged disk was written to"


try:
    install()
    unlock()
    recover()
    update()
    damaged_files()
    interrupted()
    without_key_slots()
    damaged_header()
    print("\nthe encrypted disk works")
finally:
    for path in (DATA, HALF, NEWER):
        path.unlink(missing_ok=True)
