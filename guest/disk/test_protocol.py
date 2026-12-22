#!/usr/bin/env python3
"""Tests the disk helper's side of the talk with the phone.

The helper is built for this machine and talks over a socket pair. A stand-in for disk.sh writes
down which steps it was asked for and which keys it got, and answers as the test says.
"""
import os
import pathlib
import socket
import struct
import subprocess
import sys
import tempfile
import time
import unittest

here = pathlib.Path(__file__).resolve().parent
sys.path.insert(0, str(here.parent / "agent"))
from glassvm_agent import MAX_MESSAGE, read_msg, write_msg  # noqa: E402

HELPER = here / "vmdroid-disk"
STATE, FORMAT, UNLOCK, PROGRESS, RESULT, RECOVER = 24, 25, 26, 27, 28, 29
# Every byte value that could end a string or a line early is in here.
KEY = bytes([0, 10, 13, 255]) + os.urandom(60)
NEW_KEY = os.urandom(64)
RECOVERY = b"ABCD-EFGH-JKLM-NPQR-STUV-WXYZ-2345-6789"

FAKE = r"""#!/bin/bash
cd "$(dirname "$0")"
echo "$1" >> steps
echo "$*" >> arguments
env >> environment
[ -e /proc/self/fd/3 ] && cat <&3 > "$1.key3"
[ -e /proc/self/fd/4 ] && cat <&4 > "$1.key4"
[ -e "$1.sh" ] && . "./$1.sh"
[ "$1" = state ] && cat state
exit 0
"""


def two(first, second):
    return struct.pack(">H", len(first)) + first + struct.pack(">H", len(second)) + second


class ProtocolTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        subprocess.run(["make", "-s", "-C", str(here), "clean", "vmdroid-disk"], check=True)

    def start(self, disk="locked", **steps):
        """Starts the helper. `steps` are shell lines that the fake runs in the step of that name."""
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = pathlib.Path(folder.name)
        (self.folder / "state").write_text(disk + "\n")
        for name, lines in steps.items():
            (self.folder / f"{name.replace('_', '-')}.sh").write_text(lines + "\n")
        script = self.folder / "disk.sh"
        script.write_text(FAKE)
        script.chmod(0o755)
        self.phone, guest = socket.socketpair()
        self.addCleanup(self.phone.close)
        self.phone.settimeout(20)
        self.helper = subprocess.Popen([str(HELPER), f"fd={guest.fileno()}", str(script)],
                                       pass_fds=[guest.fileno()], stderr=subprocess.PIPE)
        guest.close()
        self.addCleanup(self.helper.stderr.close)
        self.addCleanup(self.helper.wait)
        self.addCleanup(self.helper.kill)

    def expect(self, kind, payload=None):
        message = read_msg(self.phone)
        self.assertEqual(message[0], kind, message)
        if payload is not None:
            self.assertEqual(message[1], payload)
        return message[1]

    def expect_success(self):
        """The result, then the end of the stream, then a helper that says the disk is open."""
        self.expect(RESULT, b"")
        with self.assertRaises(ConnectionError):
            read_msg(self.phone)
        self.assertEqual(self.helper.wait(20), 0)

    def steps(self):
        return [step for step in (self.folder / "steps").read_text().split() if step != "state"]

    def key(self, name):
        return (self.folder / name).read_bytes()

    def test_state_then_unlock_ok(self):
        self.start("locked")
        self.expect(STATE, b"locked")
        write_msg(self.phone, UNLOCK, KEY)
        self.expect_success()
        self.assertEqual(self.steps(), ["open", "boot"])
        self.assertEqual(self.key("open.key3"), KEY)
        self.assertFalse((self.folder / "open.key4").exists())
        self.assertFalse((self.folder / "boot.key3").exists())

    def test_format(self):
        self.start("blank", install=r"printf ' 1,234  40%% 9MB/s\r 2,345  40%% 9MB/s\r 3,456  80%% 9MB/s\r'")
        self.expect(STATE, b"blank")
        write_msg(self.phone, FORMAT, two(KEY, RECOVERY))
        self.expect(PROGRESS, bytes([0]))
        self.expect(PROGRESS, bytes([40]))
        self.expect(PROGRESS, bytes([80]))
        self.expect(PROGRESS, bytes([100]))
        self.expect_success()
        self.assertEqual(self.steps(), ["format", "add-recovery", "open", "install"])
        self.assertEqual(self.key("format.key3"), KEY)
        self.assertEqual((self.key("add-recovery.key3"), self.key("add-recovery.key4")), (KEY, RECOVERY))
        self.assertEqual(self.key("open.key3"), KEY)

    def test_recover_with_a_new_key(self):
        self.start("locked")
        self.expect(STATE, b"locked")
        write_msg(self.phone, RECOVER, two(RECOVERY, NEW_KEY))
        self.expect_success()
        # The key is replaced last, so an error before it leaves the old one in place.
        self.assertEqual(self.steps(), ["open-recovery", "boot", "drop-key", "add-key"])
        self.assertEqual(self.key("open-recovery.key3"), RECOVERY)
        self.assertEqual(self.key("drop-key.key3"), RECOVERY)
        self.assertEqual((self.key("add-key.key3"), self.key("add-key.key4")), (RECOVERY, NEW_KEY))

    def test_recover_once(self):
        self.start("locked")
        self.expect(STATE, b"locked")
        write_msg(self.phone, RECOVER, two(RECOVERY, b""))
        self.expect_success()
        self.assertEqual(self.steps(), ["open-recovery", "boot"])

    def test_format_refused_when_locked(self):
        self.start("locked")
        self.expect(STATE, b"locked")
        write_msg(self.phone, FORMAT, two(KEY, RECOVERY))
        self.assertIn(b"not blank", self.expect(RESULT))
        self.expect(STATE, b"locked")
        self.assertEqual(self.steps(), [])

    def test_unlock_and_recover_refused_when_blank(self):
        self.start("blank")
        self.expect(STATE, b"blank")
        for kind, payload in ((UNLOCK, KEY), (RECOVER, two(RECOVERY, NEW_KEY))):
            write_msg(self.phone, kind, payload)
            self.assertIn(b"blank", self.expect(RESULT))
            self.expect(STATE, b"blank")
        self.assertEqual(self.steps(), [])

    def test_wrong_key_can_retry(self):
        self.start("locked", open="[ -e tried ] || { touch tried; echo 'error: wrong key'; exit 1; }")
        self.expect(STATE, b"locked")
        write_msg(self.phone, UNLOCK, NEW_KEY)
        self.expect(RESULT, b"wrong key")
        self.expect(STATE, b"locked")
        write_msg(self.phone, UNLOCK, KEY)
        self.expect_success()
        # What the failed attempt left open is closed before the next one.
        self.assertEqual(self.steps(), ["open", "close", "open", "boot"])
        self.assertEqual(self.key("open.key3"), KEY)

    def test_state_is_read_again_after_a_failed_format(self):
        self.start("blank", install="echo locked > state; echo 'error: no space left'; exit 1")
        self.expect(STATE, b"blank")
        write_msg(self.phone, FORMAT, two(KEY, RECOVERY))
        self.expect(PROGRESS, bytes([0]))
        self.expect(RESULT, b"no space left")
        self.expect(STATE, b"locked")

    def test_failure_without_a_reason(self):
        self.start("locked", open="exit 7")
        self.expect(STATE, b"locked")
        write_msg(self.phone, UNLOCK, KEY)
        self.assertRegex(self.expect(RESULT).decode(), "open.*7")
        self.expect(STATE, b"locked")

    def test_state_that_cannot_be_read_is_not_blank(self):
        self.start("blank", state="echo 'error: the data disk cannot be read'; rm state.sh; exit 1")
        self.expect(RESULT, b"the data disk cannot be read")
        self.expect(STATE, b"blank")

    def test_bad_lengths(self):
        for state, kind, payload in (
                ("locked", UNLOCK, KEY[:63]), ("locked", UNLOCK, KEY + b"x"), ("locked", UNLOCK, b""),
                ("locked", UNLOCK, bytes(100_000)),
                ("blank", FORMAT, two(KEY[:63], RECOVERY)), ("blank", FORMAT, two(KEY + b"x", RECOVERY)),
                ("blank", FORMAT, two(KEY, b"")), ("blank", FORMAT, two(KEY, b"A" * 65)),
                ("blank", FORMAT, two(KEY, RECOVERY)[:-1]), ("blank", FORMAT, two(KEY, RECOVERY) + b"x"),
                ("blank", FORMAT, b""), ("blank", FORMAT, b"\0"), ("blank", FORMAT, struct.pack(">H", 64)),
                ("blank", FORMAT, struct.pack(">H", 64) + KEY + b"\0"),
                ("locked", RECOVER, two(b"", NEW_KEY)), ("locked", RECOVER, two(RECOVERY, NEW_KEY[:63])),
                ("locked", RECOVER, two(b"A" * 65, b"")), ("locked", RECOVER, two(RECOVERY, b"")[:-1]),
                ("locked", RECOVER, struct.pack(">H", 0xFFFF) + RECOVERY)):
            with self.subTest(kind=kind, length=len(payload)):
                self.start(state)
                self.expect(STATE, state.encode())
                write_msg(self.phone, kind, payload)
                self.assertTrue(self.expect(RESULT))
                self.expect(STATE, state.encode())
                self.assertEqual(self.steps(), [])
                # The stream is still in step: the next message is understood.
                write_msg(self.phone, 99)
                self.expect(RESULT, b"unexpected message 99")

    def test_message_over_the_limit(self):
        self.start("locked")
        self.expect(STATE, b"locked")
        self.phone.sendall(struct.pack(">BI", UNLOCK, MAX_MESSAGE + 1))
        self.assertIn(b"too large", self.expect(RESULT))
        self.expect(STATE, b"locked")
        self.assertEqual(self.steps(), [])
        self.phone.sendall(bytes(MAX_MESSAGE + 1))
        write_msg(self.phone, UNLOCK, KEY)
        self.expect_success()

    def test_unknown_type(self):
        self.start("locked")
        self.expect(STATE, b"locked")
        write_msg(self.phone, 99, b"anything")
        self.expect(RESULT, b"unexpected message 99")
        self.expect(STATE, b"locked")
        self.assertEqual(self.steps(), [])

    def test_message_in_pieces(self):
        self.start("locked")
        self.expect(STATE, b"locked")
        for byte in struct.pack(">BI", UNLOCK, 64) + KEY:
            self.phone.sendall(bytes([byte]))
            time.sleep(0.002)
        self.expect_success()
        self.assertEqual(self.key("open.key3"), KEY)

    def test_phone_leaves_during_the_install(self):
        """The copy goes on: stopping it would leave half a system."""
        self.start("blank", install="for i in 1 2 3 4 5; do echo ${i}0%; sleep 0.2; done; touch finished")
        self.expect(STATE, b"blank")
        write_msg(self.phone, FORMAT, two(KEY, RECOVERY))
        self.expect(PROGRESS, bytes([0]))
        self.phone.close()
        self.assertEqual(self.helper.wait(20), 0)
        self.assertTrue((self.folder / "finished").exists())

    def test_phone_leaves_before_it_sends_a_key(self):
        self.start("locked")
        self.expect(STATE, b"locked")
        self.phone.sendall(struct.pack(">BI", UNLOCK, 64) + KEY[:10])
        self.phone.close()
        self.assertNotEqual(self.helper.wait(20), 0)
        self.assertEqual(self.steps(), [])

    def test_vsock_refuses_everyone_but_the_phone(self):
        """This machine plays another VM: its address is not the phone's, so it is not answered."""
        helper = subprocess.Popen([str(HELPER), "vsock", "/bin/false"], stderr=subprocess.DEVNULL)
        self.addCleanup(helper.wait)
        self.addCleanup(helper.kill)
        for _ in range(50):
            with socket.socket(socket.AF_VSOCK, socket.SOCK_STREAM) as other:
                other.settimeout(5)
                try:
                    other.connect((1, 7003))  # 1 is the machine itself
                except ConnectionResetError:
                    time.sleep(0.1)  # does not listen yet
                    continue
                except OSError as error:
                    self.skipTest(f"no vsock on this machine: {error}")
                try:
                    self.assertEqual(other.recv(1), b"")
                except ConnectionResetError:
                    pass
                self.assertIsNone(helper.poll())
                return
        self.fail("the helper does not listen")

    def said(self, seconds, way, **environment):
        """What the helper prints when nobody comes to talk to it."""
        helper = subprocess.Popen([str(HELPER), way, "/bin/false"], stderr=subprocess.PIPE, env={**os.environ, **environment})
        time.sleep(seconds)
        self.assertIsNone(helper.poll())
        helper.kill()
        return helper.communicate()[1].decode().splitlines()

    def test_says_that_it_waits(self):
        lines = self.said(3.5, "port", VMDROID_WAIT_SECONDS="1")
        self.assertEqual(set(lines), {"vmdroid: waiting for the phone to open the disk"})
        self.assertIn(len(lines), (3, 4, 5))  # it counts whole seconds of the clock
        self.assertEqual(len(self.said(3.5, "port")), 1)  # every 30 s without the setting

    def test_says_once_why_it_cannot_listen(self):
        first = subprocess.Popen([str(HELPER), "vsock", "/bin/false"], stderr=subprocess.DEVNULL)
        self.addCleanup(first.wait)
        self.addCleanup(first.kill)
        time.sleep(0.5)
        # The port is taken, or this machine has no vsock at all: either way there is a reason.
        lines = [line for line in self.said(3.5, "vsock") if "cannot listen" in line]
        self.assertEqual(len(lines), 1, lines)
        self.assertRegex(lines[0], "^vmdroid: cannot listen for the phone: .+")

    def test_keys_are_not_shown(self):
        self.start("blank", install="echo 10%")
        self.expect(STATE, b"blank")
        write_msg(self.phone, FORMAT, two(KEY, RECOVERY))
        self.assertEqual(self.helper.wait(20), 0)
        for text in (self.key("arguments"), self.key("environment"), self.helper.stderr.read()):
            self.assertNotIn(RECOVERY, text)
            self.assertNotIn(KEY[4:12], text)


if __name__ == "__main__":
    unittest.main(verbosity=2)
