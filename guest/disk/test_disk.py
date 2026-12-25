#!/usr/bin/env python3
"""Tests single steps of disk.sh on files, without a VM and without root.

cryptsetup, e2fsck, blkid and rsync are the real ones. Mounting is not possible here, so `mount` does
nothing and the two mounted trees are prepared folders. disk_test.py tests the whole in QEMU.
"""
import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parent / "disk.sh"
MIB = 1 << 20
os.environ["PATH"] += ":/usr/sbin:/sbin"
VERSION = "etc/glassvm/version"
OWNED = "usr/share/glassvm/owned-files"


class DiskTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = pathlib.Path(folder.name)
        self.disk = self.folder / "disk.img"
        self.system, self.data = self.folder / "work/system", self.folder / "work/data"
        self.run_folder = self.folder / "run"
        self.key = self.folder / "key"
        self.key.write_bytes(bytes(range(64)))
        tools = self.folder / "tools"
        tools.mkdir()
        for name in ("mount", "umount"):
            self.tool(tools / name, "exit 0")
        for name in ("e2fsck", "blkid"):
            # The opened disk is a file here.
            real = shutil.which(name)
            self.tool(tools / name, f'for a; do shift; [ "$a" = /dev/mapper/vmdroid ] && a="{self.disk}"; set -- "$@" "$a"; done\n'
                                    f'exec {real} "$@"')
        self.environment = {**os.environ, "PATH": f"{tools}:{os.environ['PATH']}", "VMDROID_DATA": str(self.disk),
                            "VMDROID_WORK": str(self.folder / "work"), "VMDROID_RUN": str(self.run_folder)}

    @staticmethod
    def tool(path, lines):
        path.write_text(f"#!/bin/sh\n{lines}\n")
        path.chmod(0o755)

    def step(self, name):
        """Runs one step. Returns its status, what the phone is told, and the console's lines."""
        result = subprocess.run(["sh", "-c", 'exec 3< "$1"; exec sh "$2" "$3"', "sh", self.key, SCRIPT, name],
                                env=self.environment, capture_output=True, text=True, timeout=120)
        print(f"{name}: {result.returncode} {result.stdout!r} {result.stderr!r}", flush=True)
        return result.returncode, result.stdout.strip(), result.stderr

    # ---------------------------------------------------------------- format

    def blank(self, size=32 * MIB):
        with open(self.disk, "wb") as file:
            file.truncate(size)

    def is_luks(self):
        return subprocess.run(["cryptsetup", "isLuks", self.disk]).returncode == 0

    def test_a_blank_disk_is_formatted(self):
        self.blank()
        self.assertEqual((0, ""), self.step("format")[:2])
        self.assertTrue(self.is_luks())

    def test_a_disk_with_anything_on_it_is_not_formatted(self):
        for at in (0, 4096, 5 * MIB, 16 * MIB - 1):
            with self.subTest(at=at):
                self.blank()
                with open(self.disk, "r+b") as file:
                    file.seek(at)
                    file.write(b"x")
                before = self.disk.read_bytes()
                self.assertEqual((1, "error: the disk's header is damaged"), self.step("format")[:2])
                self.assertEqual(before, self.disk.read_bytes())

    def test_a_locked_disk_is_not_formatted(self):
        self.blank()
        self.step("format")
        before = self.disk.read_bytes()
        self.assertEqual((1, "error: the disk is not blank"), self.step("format")[:2])
        self.assertEqual(before, self.disk.read_bytes())

    # ---------------------------------------------------------------- boot

    def write(self, root, files):
        for path, text in files.items():
            (root / path).parent.mkdir(parents=True, exist_ok=True)
            (root / path).write_text(text)

    def file_system(self):
        self.blank(1200 * MIB)  # large enough for the block size and the backups of a real one
        subprocess.run(["mkfs.ext4", "-q", "-F", "-m", "1", self.disk], check=True)

    def installed(self, system=28, data=28):
        self.file_system()
        self.write(self.system, {VERSION: f"{system}\n", OWNED: "/usr/local/bin/ours\n", "usr/local/bin/ours": "newer"})
        self.write(self.data, {VERSION: f"{data}\n", OWNED: "/usr/local/bin/ours\n", "usr/local/bin/ours": "old",
                               "usr/local/bin/mine": "mine"})

    def test_boot_tells_the_version_of_the_system_disk(self):
        for system in (28, 29, 27):
            with self.subTest(system=system):
                self.installed(system=system)
                self.assertEqual(0, self.step("boot")[0])
                self.assertEqual(f"{system}\n", (self.run_folder / "image-version").read_text())

    def test_a_system_disk_without_a_version_is_not_told(self):
        self.installed()
        (self.system / VERSION).write_text("new\n")
        self.assertEqual(0, self.step("boot")[0])
        self.assertFalse((self.run_folder / "image-version").exists())

    def wipe(self, block):
        with open(self.disk, "r+b") as file:
            file.seek(block * 4096 + (1024 if block == 0 else 0))
            file.write(bytes(1024))

    def test_a_destroyed_superblock_is_repaired_from_a_backup(self):
        for backups in ((), (32768,)):
            with self.subTest(destroyed_backups=backups):
                self.installed()
                for block in (0, *backups):
                    self.wipe(block)
                self.assertEqual((0, ""), self.step("boot")[:2])
                subprocess.run(["e2fsck", "-fn", self.disk], check=True)

    def test_a_disk_without_a_file_system_is_an_unfinished_install(self):
        self.blank()
        self.disk.write_bytes(os.urandom(32 * MIB))
        self.assertEqual((1, "error: the install did not finish"), self.step("boot")[:2])

    def test_a_file_system_without_the_mark_is_an_unfinished_install(self):
        self.installed()
        (self.data / VERSION).unlink()
        self.assertEqual((1, "error: the install did not finish"), self.step("boot")[:2])

    def test_a_file_system_beyond_repair_is_damaged(self):
        self.installed()
        table = subprocess.run("dumpe2fs %s 2>/dev/null | sed -n 's/.*Inode table at \\([0-9]*\\).*/\\1/p' | head -1" % self.disk,
                               shell=True, check=True, capture_output=True, text=True)
        for superblock in ("kept", "destroyed"):
            with self.subTest(superblock=superblock):
                with open(self.disk, "r+b") as file:
                    file.seek(int(table.stdout) * 4096)
                    file.write(bytes(4096))
                if superblock == "destroyed":
                    self.wipe(0)
                self.assertEqual((1, "error: the Linux file system is damaged"), self.step("boot")[:2])

    # ---------------------------------------------------------------- update

    def test_an_update_removes_only_what_the_list_names(self):
        self.installed(system=29)
        self.write(self.data, {OWNED: "/usr/local/bin/ours\n/usr/local/bin/dropped\n", "usr/local/bin/dropped": "old"})
        self.assertEqual(0, self.step("boot")[0])
        self.assertEqual(["mine", "ours"], sorted(os.listdir(self.data / "usr/local/bin")))
        self.assertEqual("newer", (self.data / "usr/local/bin/ours").read_text())
        self.assertEqual("29\n", (self.data / VERSION).read_text())

    def test_a_list_that_hides_a_short_path_is_not_used(self):
        for path in ("/usr/./local", "/usr/.", "/./usr", "/usr/local/.", "/usr/local/../local", "/usr/..", "/usr", "/usr/",
                     "/usr//local", "usr/local", ""):
            with self.subTest(path=path):
                shutil.rmtree(self.data, ignore_errors=True)
                self.installed(system=29)
                (self.data / OWNED).write_text(f"/usr/local/bin/ours\n{path}\n")
                code, _, console = self.step("boot")
                self.assertEqual(0, code)
                self.assertIn("nothing is removed", console)
                self.assertEqual("mine", (self.data / "usr/local/bin/mine").read_text())

    def test_names_with_dots_are_fine(self):
        self.installed(system=29)
        self.write(self.data, {OWNED: "/etc/.hidden\n/etc/a.conf\n/etc/x./y\n/etc/...\n", "etc/.hidden": "old", "etc/a.conf": "old"})
        self.assertNotIn("nothing is removed", self.step("boot")[2])
        self.assertEqual(["glassvm"], os.listdir(self.data / "etc"))

    def test_links_are_copied_as_links(self):
        self.installed(system=29)
        self.write(self.system, {OWNED: "/usr/local/bin/link\n/usr/local/lib/folder\n", "usr/local/lib/real/file": "x"})
        (self.system / "usr/local/bin/link").symlink_to("ours")
        (self.system / "usr/local/lib/folder").symlink_to("real")
        self.assertEqual(0, self.step("boot")[0])
        self.assertEqual("ours", os.readlink(self.data / "usr/local/bin/link"))
        self.assertEqual("real", os.readlink(self.data / "usr/local/lib/folder"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
