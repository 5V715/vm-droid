#!/bin/bash
# Fails the build if the initramfs lacks something the data disk step needs, instead of the boot.
# Usage: check_initrd.sh <root of the image> <kernel version>
set -euo pipefail
root="$1" kernel="$2"
files="$(mktemp -d "$root/tmp/initrd.XXXXXX")"
trap 'rm -rf "$files"' EXIT
chroot "$root" unmkinitramfs "/boot/initrd.img-$kernel" "${files#"$root"}"
top="$files"
[ -d "$files/main" ] && top="$files/main"
missing=0

for path in usr/lib/vmdroid/vmdroid-disk usr/lib/vmdroid/disk.sh scripts/local-top/vmdroid-disk etc/mke2fs.conf \
  usr/lib/udev/rules.d/{55-dm,95-dm-notify,50-udev-default}.rules; do
  [ -e "$top/$path" ] || { echo "not in the initramfs: $path"; missing=1; }
done
compgen -G "$top/usr/lib/*/libgcc_s.so.1" > /dev/null || { echo "not in the initramfs: libgcc_s"; missing=1; }
grep -q vmdroid-disk "$top/scripts/local-top/ORDER" || { echo "the disk step is not run"; missing=1; }

for module in dm-mod dm-crypt xts aes-ce-blk ext4 virtio_blk virtio_console vmw_vsock_virtio_transport; do
  grep -q "/$module\.ko" "$root/lib/modules/$kernel/modules.builtin" && continue
  [ -n "$(find "$top/usr/lib/modules/$kernel" -name "$module.ko*")" ] || { echo "not in the initramfs: module $module"; missing=1; }
done

# Running them in there shows that their libraries are complete.
chroot "$top" /usr/sbin/cryptsetup --version || missing=1
chroot "$top" /usr/bin/rsync --version > /dev/null || { echo "rsync does not run in the initramfs"; missing=1; }
chroot "$top" /usr/sbin/mkfs.ext4 -V || missing=1
chroot "$top" /usr/sbin/blkid --version || missing=1
chroot "$top" /bin/sh -c '/usr/lib/vmdroid/vmdroid-disk; [ $? = 2 ]' || missing=1
exit $missing
