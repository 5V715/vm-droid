#!/usr/bin/env python3
"""Tests the encrypted data disk in QEMU: install, unlock, recovery and update.

This program plays the phone. It hands over the keys on a serial port in place of vsock, and types
commands into a terminal of the running desktop to look at Linux from the inside.
"""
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
from fake_phone import DISK_FORMAT, DISK_KEY, DISK_PROGRESS, DISK_RECOVER, DISK_UNLOCK, RECOVERY_KEY, two_keys  # noqa: E402

OUT = here / "out"
SYSTEM, NEWER, DATA, HALF = OUT / "rootfs.img", OUT / "rootfs-newer.img", OUT / "data-disk.img", OUT / "data-half.img"
VERSION = int((here / "overlay/etc/glassvm/version").read_text())
NEW_KEY = DISK_KEY[::-1]
GIB = 1 << 30
folder = tempfile.TemporaryDirectory()  # the socket, and what the guest sees as the phone's files
STREAM = folder.name + "/disk"
PHONE = pathlib.Path(folder.name, "phone")
PHONE.mkdir()


class Machine:
    """One boot of the VM."""

    def __init__(self, name, data=DATA, system=SYSTEM):
        print(f"\n==== {name}", flush=True)
        self.start = time.time()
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
        vm.run("echo mine > ~/kept; sudo touch /usr/local/stale; echo changed | sudo tee /etc/asound.conf; sync")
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


def update():
    """A newer system disk replaces what the project owns, and nothing else."""
    subprocess.run(["cp", "--sparse=always", SYSTEM, NEWER], check=True)
    version, marker = pathlib.Path(folder.name, "version"), pathlib.Path(folder.name, "marker")
    version.write_text(f"{VERSION + 1}\n")
    marker.write_text("new\n")
    edits = f"rm /etc/glassvm/version\nwrite {version} /etc/glassvm/version\nwrite {marker} /usr/local/marker\n"
    subprocess.run([shutil.which("debugfs") or "/usr/sbin/debugfs", "-w", NEWER], input=edits, text=True, check=True)
    with Machine("5-update", system=NEWER) as vm:
        with fake_phone.DiskLink(STREAM) as link:
            assert link.state() == "locked"
            progress = accepted(link, DISK_UNLOCK, NEW_KEY)
        assert progress, "no progress was reported"
        assert vm.hello()["version"] == VERSION + 1
        found = vm.run("cat /etc/glassvm/version /usr/local/marker ~/kept; ls /usr/local/stale; cat /etc/asound.conf").splitlines()
        assert found[:3] == [str(VERSION + 1), "new", "mine"], found
        assert "No such file" in found[3], "what is no longer in the image is still there"
        assert "changed" not in found[4:], "a file of the project was not updated"
        vm.shutdown()


def interrupted():
    """The power goes in the middle of an install: the next start says so and does not boot it."""
    fake_phone.new_data_disk(HALF)
    with Machine("6-interrupted", data=HALF) as vm:
        with fake_phone.DiskLink(STREAM) as link:
            assert link.state() == "blank"
            agent.write_msg(link.sock, DISK_FORMAT, two_keys(DISK_KEY, RECOVERY_KEY))
            while True:
                kind, payload = agent.read_msg(link.sock)
                assert kind == DISK_PROGRESS, (kind, payload)
                if payload[0] >= 20:
                    break
        vm.say(f"power off at {payload[0]} %")
    with Machine("7-half-installed", data=HALF), fake_phone.DiskLink(STREAM) as link:
        assert link.state() == "locked"
        for _ in range(2):
            refused(link, DISK_UNLOCK, DISK_KEY, "the install did not finish")


try:
    install()
    unlock()
    recover()
    update()
    interrupted()
    print("\nthe encrypted disk works")
finally:
    for path in (DATA, HALF, NEWER):
        path.unlink(missing_ok=True)
