"""Plays the app in tests: answers the guest's file requests from a local folder, and hands over the
key of the encrypted disk.

For tests only. The app's file server is app/src/main/java/dev/silas/glassvm/files/FileServer.kt.
"""
import errno
import os
import pathlib
import socket
import struct
import time

import glassvm_agent as agent
import glassvm_files as files


def info(path):
    s = os.stat(path)
    directory = os.path.isdir(path)
    return files.INFO.pack(directory, 0 if directory else s.st_size, int(s.st_mtime * 1000))


def answer(root, payload):
    op, length = struct.unpack_from(">BH", payload)
    path = payload[3:3 + length].decode()
    offset, size, to_length = struct.unpack_from(">QIH", payload, 3 + length)
    at = 3 + length + 14
    to = payload[at:at + to_length].decode()
    data = payload[at + to_length:]
    if ".." in path.split("/") + to.split("/"):
        return bytes([errno.EACCES])
    real = os.path.join(root, path.lstrip("/"))
    try:
        if op == files.STAT:
            return b"\0" + info(real)
        if op == files.LIST:
            names = sorted(os.listdir(real))
            out = bytearray(b"\0" + struct.pack(">I", len(names)))
            for name in names:
                out += struct.pack(">H", len(name.encode())) + name.encode() + info(os.path.join(real, name))
            return bytes(out)
        if op == files.READ:
            with open(real, "rb") as f:
                f.seek(offset)
                return b"\0" + f.read(size)
        if op == files.WRITE:
            with open(real, "r+b") as f:
                f.seek(offset)
                f.write(data)
        elif op == files.CREATE:
            os.close(os.open(real, os.O_CREAT | os.O_EXCL | os.O_WRONLY))
        elif op == files.MKDIR:
            os.mkdir(real)
        elif op == files.DELETE:
            (os.rmdir if os.path.isdir(real) else os.unlink)(real)
        elif op == files.RENAME:
            os.replace(real, os.path.join(root, to.lstrip("/")))
        elif op == files.TRUNCATE:
            os.truncate(real, offset)
        else:
            return bytes([errno.EINVAL])
        return b"\0"
    except OSError as error:
        return bytes([error.errno or errno.EIO])


def serve(sock, root):
    """Answers until the guest closes the connection."""
    while True:
        try:
            kind, payload = agent.read_msg(sock)
        except ConnectionError:
            return
        assert kind == files.FILE_REQUEST, kind
        print("fake phone: request", payload[:1].hex(), payload[3:3 + payload[2]].decode(errors="replace"), flush=True)
        agent.write_msg(sock, files.FILE_REPLY, answer(root, payload))


# ---------------------------------------------------------------- the encrypted disk

DISK_STATE, DISK_FORMAT, DISK_UNLOCK, DISK_PROGRESS, DISK_RESULT, DISK_RECOVER = 24, 25, 26, 27, 28, 29
DISK_KEY = bytes(range(64))
RECOVERY_KEY = b"ABCD-EFGH-JKLM-NPQR-STUV-WXYZ-2345-6789"
DISK_BOOT = "root=/dev/mapper/vmdroid glassvm.data=/dev/vdb glassvm.disk=port"  # goes with disk_arguments


def new_data_disk(path, size=6 << 30):
    pathlib.Path(path).unlink(missing_ok=True)
    with open(path, "wb") as file:
        file.truncate(size)  # takes no space until something is written


def disk_arguments(system, data, stream):
    """QEMU's arguments for the read-only system disk, the data disk and the stream that open_disk uses."""
    return ["-drive", f"file={system},if=virtio,format=raw,readonly=on",
            "-drive", f"file={data},if=virtio,format=raw,discard=unmap,cache=unsafe",
            "-device", "virtio-serial-pci", "-chardev", f"socket,id=disk,path={stream},server=on,wait=off",
            "-device", "virtserialport,chardev=disk,name=vmdroid.disk"]


def two_keys(first, second):
    return struct.pack(">H", len(first)) + first + struct.pack(">H", len(second)) + second


class DiskLink:
    """The stream to the guest's early boot. See guest/disk/vmdroid-disk.c."""

    def __init__(self, path, timeout=600):
        self.sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.sock.settimeout(timeout)
        deadline = time.time() + 30
        while True:
            try:
                self.sock.connect(str(path))
                return
            except OSError:  # QEMU is still starting
                if time.time() > deadline:
                    raise
                time.sleep(0.2)

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.sock.close()

    def state(self):
        kind, payload = agent.read_msg(self.sock)
        assert kind == DISK_STATE, (kind, payload)
        return payload.decode()

    def request(self, kind, payload):
        """Returns the error text, empty for success, and the progress that was reported."""
        agent.write_msg(self.sock, kind, payload)
        progress = []
        while True:
            kind, payload = agent.read_msg(self.sock)
            if kind == DISK_RESULT:
                return payload.decode(), progress
            assert kind == DISK_PROGRESS and len(payload) == 1, (kind, payload)
            progress.append(payload[0])


def open_disk(path, key=DISK_KEY, recovery=RECOVERY_KEY):
    """Answers the disk step of one boot: installs onto a blank disk, unlocks any other."""
    start = time.time()
    with DiskLink(path) as link:
        state = link.state()
        blank = state == "blank"
        error, _ = link.request(DISK_FORMAT, two_keys(key, recovery)) if blank else link.request(DISK_UNLOCK, key)
    assert not error, f"the {state} disk did not open: {error}"
    print(f"disk: {state}, open after {time.time() - start:.0f} s", flush=True)
