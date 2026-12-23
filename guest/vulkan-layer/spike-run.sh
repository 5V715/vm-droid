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

run() {
    echo "=== $1 ==="
    shift
    local extra=""
    if [ "${1:-}" = "-fullscreen" ]; then extra=-fullscreen; shift; fi
    env "$@" GLASSVM_VK_STATS=1 timeout 9 stdbuf -oL es2gears_wayland $extra 2>&1 | grep -E "vkstats|FPS|rror" | tail -n 4 \
        | sed -E 's/ \| flush=.*mapped=[0-9]+//; s/clean=[0-9.]+ms\/[0-9.]+MB skipped=[0-9]+//'
}
mode() { wlr-randr | awk 'NR==1{name=$1} /current/{split($1,a,"x"); print name, a[1], a[2], int($3+0.5); found=1; exit} END{if(!found) print name, 0, 0, 0}'; }
read -r output width height hz < <(mode)
echo "spike: the desktop is $output ${width}x${height} at $hz Hz"
[ "$width" -gt 0 ] || { echo "spike: could not read the desktop's mode:"; wlr-randr | head -n 12; }

run "small window" 
run "full screen" -fullscreen
run "full screen, without frame pacing" -fullscreen vblank_mode=0

[ "$width" -gt 0 ] || exit 0
echo "spike: setting the desktop to 120 Hz for two runs"
wlr-randr --output "$output" --custom-mode "${width}x${height}@120" && sleep 1
back() { wlr-randr --output "$output" --custom-mode "${width}x${height}@${hz}"; echo "spike: the desktop is back at $hz Hz"; }
trap 'back; restore' EXIT
echo "spike: now $(mode)"
run "small window at 120 Hz"
run "full screen at 120 Hz" -fullscreen
