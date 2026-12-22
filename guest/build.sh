#!/bin/bash
# Builds out/vm-droid-guest.zip. Run as root on an ARM64 Debian or Ubuntu.
set -euo pipefail
cd "$(dirname "$0")"
out="$PWD/out"
root="$(mktemp -d)"
trap 'umount -q "$root/proc" || true; rm -rf --one-file-system "$root"' EXIT
mkdir -p "$out"

make -C present clean glassvm-present
make -C vulkan-layer clean libglassvm_gpu_apps.so
make -C gltest clean glassvm-gltest
make -C disk clean vmdroid-disk

mmdebstrap --arch=arm64 --variant=apt \
  --include="$(grep -v '^#' packages.txt | paste -sd,)" \
  --keyring=/usr/share/keyrings/debian-archive-keyring.gpg \
  trixie "$root" http://deb.debian.org/debian

# Such as /usr/local/man. They are Debian's, not ours, see the list of owned files below.
debian_links="$(cd "$root" && find usr/local -type l)"

cp -r --no-preserve=ownership overlay/. "$root/"
install -Dm644 agent/glassvm_agent.py "$root/usr/local/lib/glassvm/glassvm_agent.py"
install -m644 agent/glassvm_files.py "$root/usr/local/lib/glassvm/glassvm_files.py"
install -m644 vulkan-layer/libglassvm_gpu_apps.so "$root/usr/local/lib/glassvm/"
install -m755 present/glassvm-present "$root/usr/local/bin/glassvm-present"
install -m755 gltest/glassvm-gltest "$root/usr/local/bin/glassvm-gltest"
install -m755 disk/vmdroid-disk "$root/usr/local/lib/glassvm/vmdroid-disk"
install -m755 disk/disk.sh "$root/usr/local/lib/glassvm/vmdroid-disk.sh"
install -Dm755 disk/hook "$root/etc/initramfs-tools/hooks/vmdroid-disk"
install -Dm755 disk/local-top "$root/etc/initramfs-tools/scripts/local-top/vmdroid-disk"
chmod 755 "$root"/usr/local/bin/glassvm-*
chmod 755 "$root/usr/local/bin/firefox-esr" "$root/usr/local/bin/chromium"
chmod 440 "$root/etc/sudoers.d/glass"
echo vm-droid > "$root/etc/hostname"
printf '127.0.0.1 localhost\n127.0.1.1 vm-droid\n' > "$root/etc/hosts"
# The encrypted data disk. The initramfs makes and opens it, see disk/.
echo '/dev/mapper/vmdroid / ext4 defaults,noatime,discard 0 1' > "$root/etc/fstab"
echo 'LANG=C.UTF-8' > "$root/etc/default/locale"
: > "$root/etc/machine-id"

chroot "$root" useradd --create-home --shell /bin/bash --groups video,render,input,sudo glass
install -o "$(stat -c %u "$root/home/glass")" -m644 /dev/null "$root/usr/lib/firefox-esr/defaults/pref/glassvm.js"
# Debian's launchers start the browsers directly. These start them through our wrappers, which
# pick the way of drawing that works here.
mkdir -p "$root/usr/local/share/applications"
for app in chromium firefox-esr; do
  sed -E "s|^(Exec=)[^ ]+|\1/usr/local/bin/$app|" "$root/usr/share/applications/$app.desktop" \
    > "$root/usr/local/share/applications/$app.desktop"
  grep -q "^Exec=/usr/local/bin/$app" "$root/usr/local/share/applications/$app.desktop"
done
chroot "$root" passwd --lock root
chroot "$root" visudo --check
install -d -o "$(stat -c %u "$root/home/glass")" -g "$(stat -c %g "$root/home/glass")" "$root/home/glass/Android"
chroot "$root" systemctl enable glassvm-desktop glassvm-files seatd systemd-networkd systemd-resolved systemd-timesyncd
chroot "$root" systemctl mask systemd-networkd-wait-online
# The desktop session starts it with our configuration.
chroot "$root" systemctl --global mask pulseaudio.service pulseaudio.socket
ln -sf ../run/systemd/resolve/stub-resolv.conf "$root/etc/resolv.conf"

# depmod prefers the updates directory over the driver that came with the kernel.
kernel="$(basename "$(ls -d "$root"/lib/modules/* | sort -V | tail -1)")"
kernel/build.sh "$kernel" "$root/lib/modules/$kernel/updates/virtio-gpu.ko"
chroot "$root" depmod "$kernel"
chroot "$root" modinfo -k "$kernel" -F filename virtio_gpu | grep updates/

driver="$root/usr/local/lib/glassvm/libvulkan_gfxstream.so"
mesa/build.sh "$(chroot "$root" dpkg-query -W -f '${source:Version}' mesa-vulkan-drivers)" "$driver"
chroot "$root" ldd "${driver#"$root"}" | tee /dev/stderr | { ! grep 'not found'; }

# What an update takes from a newer system disk, and removes when a later version no longer lists it.
# Everything else belongs to apt or to the person. In /usr/local that is all but our own files, so
# these are listed one by one. Debian's packages put no files there, only links.
owned="$root/usr/share/glassvm/owned-files"
mkdir -p "$(dirname "$owned")"
{
  printf '%s\n' /usr/local/lib/glassvm /etc/glassvm "/lib/modules/$kernel"
  (cd "$root" && find usr/local -type f -o -type l) | grep -vxF "$debian_links" | sed 's|^|/|' | grep -v '^/usr/local/lib/glassvm/' | sort
  (cd overlay && find . -type f -o -type l) | sed 's|^\.||' | grep -vE '^/(usr/local|etc/glassvm)/' | sort
  printf '%s\n' /etc/initramfs-tools/hooks/vmdroid-disk /etc/initramfs-tools/scripts/local-top/vmdroid-disk \
    /usr/share/glassvm/owned-files
} > "$owned"
while read -r path; do [ -e "$root$path" ] || [ -L "$root$path" ] || { echo "not in the image: $path"; exit 1; }; done < "$owned"

mount -t proc proc "$root/proc"
# The chroot has no name resolution, so the description of Flathub is fetched out here.
curl -fsSL https://dl.flathub.org/repo/flathub.flatpakrepo -o "$root/tmp/flathub.flatpakrepo"
chroot "$root" flatpak remote-add --if-not-exists flathub /tmp/flathub.flatpakrepo
rm "$root/tmp/flathub.flatpakrepo"
chroot "$root" update-initramfs -u -k "$kernel"
disk/check_initrd.sh "$root" "$kernel"
umount "$root/proc"
chroot "$root" apt-get clean
rm -rf "$root"/var/lib/apt/lists/*

python3 extract_kernel.py "$(ls "$root"/boot/vmlinuz-* | sort -V | tail -1)" "$out/vmlinuz"
cp "$(ls "$root"/boot/initrd.img-* | sort -V | tail -1)" "$out/initrd.img"
chroot "$root" dpkg-query -W > "$out/packages.list"

# Only what is installed: it is attached read-only and copied to the data disk.
rm -f "$out/rootfs.img" "$out/vm-droid-guest.zip"
used="$(du -sm --one-file-system "$root" | cut -f1)"
echo "the system uses $used MiB"
truncate -s "$((used * 115 / 100 + 300))M" "$out/rootfs.img"
mkfs.ext4 -q -m 1 -L glassvm -d "$root" "$out/rootfs.img"
(cd "$out" && zip -6 vm-droid-guest.zip vmlinuz initrd.img rootfs.img)
ls -lh "$out"
