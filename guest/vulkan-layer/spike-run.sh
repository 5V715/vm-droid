#!/bin/bash
# Throwaway measurement for the Vulkan layer. Run inside the VM's Linux as the desktop user:
#   bash ~/spike/guest/vulkan-layer/spike-run.sh 2>&1 | tee ~/spike-result.txt
# It builds the counting layer, swaps it in, runs es2gears three times (about 12 s each), and puts
# the original layer back, also when it is interrupted. Paste everything it prints.
set -u
here=$(cd "$(dirname "$0")" && pwd)
installed=/usr/local/lib/glassvm/libglassvm_gpu_apps.so
backup=$HOME/layer.orig

# The desktop's environment, in case this shell was not started from the desktop.
desk=$(pgrep -u "$(id -u)" -x waybar | head -1)
if [ -n "$desk" ]; then
    while IFS= read -r -d '' pair; do
        case $pair in
            WAYLAND_DISPLAY=*|XDG_RUNTIME_DIR=*|GLASSVM_*|VK_*|MESA_*|LIBGL_*) export "$pair" ;;
        esac
    done < "/proc/$desk/environ"
fi
echo "spike: WAYLAND_DISPLAY=${WAYLAND_DISPLAY:-unset} GLASSVM_GPU_MODE=${GLASSVM_GPU_MODE:-unset} layer=${GLASSVM_VK_LAYER:-unset}"

for tool in gcc make strace; do
    command -v $tool >/dev/null || { echo "spike: installing build tools"; sudo apt-get update -qq && sudo apt-get install -y -qq gcc make libvulkan-dev strace >/dev/null; break; }
done
[ -e /usr/include/vulkan/vulkan.h ] || sudo apt-get install -y -qq libvulkan-dev
command -v es2gears_wayland >/dev/null || sudo apt-get install -y -qq mesa-utils

make -C "$here" clean >/dev/null
make -C "$here" CFLAGS=-O2 libglassvm_gpu_apps.so >/dev/null || { echo "spike: the build failed"; exit 1; }

[ -e "$backup" ] || sudo cp "$installed" "$backup"
restore() { sudo cp "$backup" "$installed" && echo "spike: the original layer is back"; }
trap restore EXIT
sudo cp "$here/libglassvm_gpu_apps.so" "$installed"

# Busy and stolen time per CPU between two readings of /proc/stat, in percent.
snap() { awk '/^cpu[0-9]/{print $1, $2+$3+$4+$7+$8, $9, $2+$3+$4+$5+$6+$7+$8+$9}' /proc/stat; }
usage() {
    paste <(echo "$1") <(echo "$2") | awk '{t=$8-$4; if (t<1) t=1; b=b sprintf(" %3d", 100*($6-$2)/t); s=s sprintf(" %3d", 100*($7-$3)/t)}
        END{print "   busy % per cpu 0-7:" b; print "   stolen % per cpu 0-7:" s}'
}
run() {
    echo "=== $1 ==="
    shift
    local pin=""
    if [ "${1:-}" = "-cpus" ]; then pin="taskset -c $2"; shift 2; fi
    local before after
    before=$(snap)
    env "$@" GLASSVM_VK_STATS=1 timeout 11 $pin stdbuf -oL es2gears_wayland 2>&1 | grep -E "vkstats|FPS|rror" | tail -n 3 \
        | sed -E 's/ \| flush=.*mapped=[0-9]+//; s/clean=[0-9.]+ms\/[0-9.]+MB skipped=[0-9]+//; s/ acquires=.*//'
    after=$(snap)
    usage "$before" "$after"
}
echo "spike: capacities: $(cat /sys/devices/system/cpu/cpu*/cpu_capacity 2>/dev/null | tr '\n' ' ')"
# Keeps every virtual CPU awake with work of the lowest class, which any real work pushes aside at once.
# If Android is slow to wake a sleeping virtual CPU, the gears get faster while these run.
spinners=""
awake() {
    for c in $1; do
        taskset -c "$c" chrt -i 0 sh -c 'while :; do :; done' &
        spinners="$spinners $!"
    done
}
asleep() { [ -z "$spinners" ] || kill $spinners 2>/dev/null; wait $spinners 2>/dev/null; spinners=""; }
trap 'asleep; restore' EXIT

run "all CPUs may sleep (as it is), without frame pacing" vblank_mode=0
awake "0 1 2 3 4 5 6 7"
run "all 8 CPUs kept awake, without frame pacing" vblank_mode=0
run "all 8 CPUs kept awake, with frame pacing"
asleep
awake "4 5 6 7"
run "only the 4 faster CPUs kept awake, without frame pacing" vblank_mode=0
asleep
run "all CPUs may sleep again, without frame pacing" vblank_mode=0
run "all CPUs may sleep again, with frame pacing"
