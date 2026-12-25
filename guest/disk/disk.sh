#!/bin/sh
# The work on the encrypted data disk, one step per call. vmdroid-disk calls it in the initramfs.
#
#   state          prints "blank" (no LUKS header) or "locked"
#   format         makes the LUKS container, key 3 opens it
#   add-recovery   adds key 4 as the recovery key, key 3 opens the disk
#   open           opens the disk with the disk key 3
#   open-recovery  opens the disk with the recovery key 3
#   install        makes the file system and copies the system disk into it
#   boot           checks the installed system and updates it from a newer system disk
#   drop-key       removes the disk key, key 3 is the recovery key
#   add-key        adds key 4 as the disk key, key 3 is the recovery key
#   close          closes what a failed step left open
#
# "Key 3" is what can be read from file descriptor 3, always a pipe. Keys are never in a variable,
# a file or an argument. What the phone is to know goes to standard output: "error: <reason>", and
# lines with a percentage as progress. Everything else goes to the console through standard error.
#
# Runs with the initramfs's small set of programs and what the hook adds: no cp, grep, sed or tr.
# shellcheck disable=SC2015  # "a && b || fail" is meant that way: fail also when b fails.
set -u

data="${VMDROID_DATA:-/dev/vdb}"
system="${VMDROID_SYSTEM:-/dev/vda}"
name=vmdroid
mapped="/dev/mapper/$name"
work="${VMDROID_WORK:-/run/vmdroid}"
# /run stays when Linux starts. The agent reads this there.
image_version="${VMDROID_RUN:-/run/glassvm}/image-version"
# Copied last, when everything else is safely on the disk. Without it an install did not finish.
version=/etc/glassvm/version
owned=/usr/share/glassvm/owned-files

fail() {
  echo "error: $1"
  exit 1
}

mount_system() {
  mkdir -p "$work/system" && mount -t ext4 -o ro "$system" "$work/system" || fail "the system disk cannot be read"
  tell_image_version
}

# Linux itself only sees its own version, not that of the system disk it was started with. Not worth
# a failure: without the file the app just cannot tell that the image is old.
tell_image_version() {
  image="$(read_version "$work/system$version")"
  [ "$image" = 0 ] || { mkdir -p "${image_version%/*}" && echo "$image" > "$image_version"; } || true
}

mount_data() {
  mkdir -p "$work/data" && mount -t ext4 -o noatime,discard "$mapped" "$work/data"
}

unmount_all() {
  # The end of umount means that everything is on the disk.
  umount "$work/system" && umount "$work/data" || fail "the data disk could not be written completely"
}

# Prints the version number in the file, 0 if there is none that makes sense.
read_version() {
  number=
  read -r number < "$1" || true
  case "$number" in
    ''|*[!0-9]*|??????????*) echo 0 ;;
    *) echo "$number" ;;
  esac
}

# The file appears complete or not at all, and only after everything before it.
finish() {
  sync
  rsync -aHAX --numeric-ids "$work/system$version" "$work/data$version.new" \
    && sync && mv "$work/data$version.new" "$work/data$version" && sync \
    || fail "the data disk could not be written completely"
}

# Sets `found` to blank or locked, or fails.
look_at_disk() {
  cryptsetup isLuks "$data"
  case $? in
    0) found=locked; return ;;
    1) ;;
    *) fail "the data disk cannot be read" ;;
  esac
  # No header that cryptsetup accepts is not enough to call a disk blank: a damaged one looks the
  # same, and formatting it would end every hope of a repair. A new disk is all zeros. 16 MiB is
  # what luksFormat reserves for both header copies and all key slots, so nothing of an earlier
  # container is missed there.
  cmp -s -n 16777216 "$data" /dev/zero
  case $? in
    0) found=blank ;;
    1) fail "the disk's header is damaged" ;;
    *) fail "the data disk cannot be read" ;;
  esac
}

has_file_system() {
  [ -n "$(blkid -p -o value -s TYPE "$mapped")" ]
}

has_slot() {
  # The status of the pipe is that of the loop.
  cryptsetup luksDump "$data" | while read -r word rest; do
    [ "$word $rest" = "$1: luks2" ] && exit 9
  done
  [ $? = 9 ]
}

open_slot() {
  # Only this slot is tried: a wrong disk key must not start the slow check of the recovery key.
  cryptsetup open --type luks2 --key-slot "$1" --key-file /proc/self/fd/3 --allow-discards "$data" "$name"
  code=$?
  [ $code = 0 ] && return
  [ $code = 2 ] && fail "wrong key"
  fail "the disk could not be opened (cryptsetup code $code)"
}

# Counts the paths in a list into `total`. All must be absolute, without "." and "..", and two levels deep.
check_list() {
  total=0
  while read -r path; do
    case "$path" in
      */../*|*/..|*/./*|*/.|*/|*//*) return 1 ;;
      /*/*) total=$((total + 1)) ;;
      *) return 1 ;;
    esac
  done < "$1"
}

# Deletes what the installed version owned and the new one does not. Only listed paths, so nothing
# that the person put next to them. A directory that still has something of the new version in it is
# left alone: it may have the person's files too.
remove_dropped() {
  while read -r old; do
    keep=
    while read -r path; do
      case "$path" in "$old"|"$old"/*) keep=1 ;; esac
    done < "$work/system$owned"
    [ -n "$keep" ] || rm -rf "$work/data$old" || fail "$old could not be removed"
  done < "$work/data$owned"
}

# The disk key is random, so there is nothing to gain from a slow derivation.
fast="--pbkdf pbkdf2 --pbkdf-force-iterations 1000"
# The recovery key gets a slow one. Its memory is limited: what a benchmark picks in a large VM could
# be more than a smaller one has later. On a slow CPU cryptsetup takes less, to keep to the time.
slow="--pbkdf argon2id --pbkdf-memory 262144 --pbkdf-parallel 2 --iter-time 2000"

case "${1:-}" in
state)
  tries=0
  while [ ! -b "$data" ]; do
    tries=$((tries + 1))
    [ $tries -gt 10 ] && fail "there is no data disk"
    sleep 1
  done
  look_at_disk
  echo "$found"
  ;;

format)
  look_at_disk
  [ "$found" = blank ] || fail "the disk is not blank"
  # shellcheck disable=SC2086
  cryptsetup luksFormat --batch-mode --type luks2 --cipher aes-xts-plain64 --key-size 512 --use-random \
    --label "$name" --key-slot 0 $fast --key-file /proc/self/fd/3 "$data" || fail "the data disk could not be encrypted"
  ;;

add-recovery)
  # shellcheck disable=SC2086
  cryptsetup luksAddKey --batch-mode --new-key-slot 1 $slow --key-file /proc/self/fd/3 "$data" /proc/self/fd/4 \
    || fail "the recovery key could not be added"
  ;;

open)
  if ! has_slot 0; then
    # Replacing the disk key was interrupted, or the very first format was.
    has_slot 1 && fail "the disk key was removed, the recovery key is needed"
    fail "the install did not finish"
  fi
  open_slot 0
  ;;

open-recovery)
  # It is added before anything is copied.
  has_slot 1 || fail "the install did not finish"
  open_slot 1
  ;;

install)
  mkfs.ext4 -q -F -m 1 -L "$name" "$mapped" || fail "the file system could not be made"
  mount_data || fail "the new file system cannot be used"
  mount_system
  # Without incremental recursion the percentage counts from the full size.
  rsync -aHAX --numeric-ids --no-inc-recursive --info=progress2 --outbuf=N --exclude="$version" --exclude=/lost+found \
    "$work/system/" "$work/data/" || fail "the system could not be copied, rsync code $?"
  finish
  unmount_all
  ;;

boot)
  # Repairs what can be repaired without questions. 1 and 2 mean that it did; 2 also asks for a
  # restart, but only because of a root file system in use, and this one is not mounted yet.
  e2fsck -p "$mapped" >&2 < /dev/null
  checked=$?
  if [ $checked = 8 ] && ! has_file_system; then
    # With -p it does not look for the superblock's copies by itself. These are where mkfs.ext4 puts
    # the first ones on a disk of this size, and e2fsck restores the original from them.
    for block in 32768 98304 163840; do
      echo "vmdroid: no superblock, trying its copy in block $block" >&2
      e2fsck -p -b $block -B 4096 "$mapped" >&2 < /dev/null
      checked=$?
      [ $checked = 8 ] || break
    done
  fi
  has_file_system || fail "the install did not finish"
  [ $checked -lt 4 ] || fail "the Linux file system is damaged"
  mount_data || fail "the Linux file system is damaged"
  [ -e "$work/data$version" ] || fail "the install did not finish"
  mount_system
  old="$(read_version "$work/data$version")"
  new="$(read_version "$work/system$version")"
  if [ "$new" -gt "$old" ]; then
    echo "vmdroid: updating from version $old to $new" >&2
    check_list "$work/system$owned" && [ $total -gt 0 ] || fail "the system disk's list is wrong"
    paths=$total
    # The person can change the installed list. A broken one must not keep them out of their Linux.
    if [ -e "$work/data$owned" ] && check_list "$work/data$owned"; then
      remove_dropped
    else
      echo "vmdroid: no usable list of the installed files, nothing is removed" >&2
    fi
    done=0
    while read -r path; do
      echo "$((done * 100 / paths))%"
      done=$((done + 1))
      from="$work/system$path" to="$work/data$path"
      mkdir -p "${to%/*}"
      if [ -d "$from" ] && [ ! -L "$from" ]; then
        rsync -aHAX --numeric-ids --delete --exclude="${version#"$path"}" "$from/" "$to/" < /dev/null
      else
        rsync -aHAX --numeric-ids "$from" "$to" < /dev/null
      fi || fail "$path could not be updated, rsync code $?"
    done < "$work/system$owned"
    finish
  fi
  unmount_all
  ;;

drop-key)
  if has_slot 0; then
    cryptsetup luksKillSlot --batch-mode --key-file /proc/self/fd/3 "$data" 0 || fail "the old disk key could not be removed"
  fi
  ;;

add-key)
  # shellcheck disable=SC2086
  cryptsetup luksAddKey --batch-mode --key-slot 1 --new-key-slot 0 $fast --key-file /proc/self/fd/3 "$data" /proc/self/fd/4 \
    || fail "the new disk key could not be added"
  ;;

close)
  umount "$work/system" 2>/dev/null
  umount "$work/data" 2>/dev/null
  [ ! -e "$mapped" ] || cryptsetup close "$name"
  ;;

*)
  fail "unknown step"
  ;;
esac
