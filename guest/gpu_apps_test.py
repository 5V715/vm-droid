#!/usr/bin/env python3
"""Boots the image in "GPU for apps" mode in QEMU, with Mesa's CPU Vulkan driver in place of gfxstream.

It proves everything above the Vulkan driver: the layer, OpenGL on top of Vulkan, and frames that
reach a desktop without GPU buffers.
"""
import pathlib
import subprocess
import sys
import tempfile
import time

here = pathlib.Path(__file__).parent
sys.path.insert(0, str(here / "agent"))
import fake_phone  # noqa: E402

OUT = here / "out"
DATA = OUT / "data-gpu-apps.img"
END = "GPU test survived\n"


def test(level, sockets):
    path = OUT / f"console-gpu-apps-{level}.log"
    with open(path, "wb") as console:
        qemu = subprocess.Popen([
            "qemu-system-aarch64", "-M", "virt", "-cpu", "cortex-a72", "-smp", "4", "-m", "3072", "-nographic",
            "-kernel", str(OUT / "vmlinuz"), "-initrd", str(OUT / "initrd.img"),
            *fake_phone.disk_arguments(OUT / "rootfs.img", DATA, sockets + "/disk"),
            "-append", f"{fake_phone.DISK_BOOT} rw console=ttyAMA0 loglevel=4 drm_kms_helper.fbdev_emulation=0 printk.devkmsg=on "
                       f"glassvm.gpu=lavapipe-apps glassvm.vk={level} glassvm.listen=tcp glassvm.gputest=25",
            "-device", "virtio-gpu-pci",
        ], stdin=subprocess.DEVNULL, stdout=console, stderr=subprocess.STDOUT)
    text = ""
    try:
        fake_phone.open_disk(sockets + "/disk")  # installs at the first level, unlocks at the others
        deadline = time.time() + 300
        while time.time() < deadline and qemu.poll() is None and END not in text.replace("\r", ""):
            time.sleep(2)
            text = path.read_text(errors="replace")
    finally:
        qemu.kill()
        qemu.wait()
    lines = [line for line in text.splitlines() if "glassvm: " in line or "FPS" in line]
    calls = [line for line in text.splitlines() if "] vk " in line]
    print(f"---- {level}", *lines, f"{len(calls)} recorded calls, for example:", *calls[:3], sep="\n")
    print(*[line for line in calls if "CreateShaderModule bytes" in line][:2], sep="\n")
    return (any("app sees: " in line and "zink" in line for line in lines) and any("FPS" in line for line in lines)
            and any("CreateSwapchainKHR" in line for line in calls))


fake_phone.new_data_disk(DATA)
try:
    with tempfile.TemporaryDirectory() as sockets:
        failed = [level for level in ("safe", "basic", "plain") if not test(level, sockets)]
finally:
    DATA.unlink()
if failed:
    sys.exit(f"OpenGL does not work with: {failed}")
