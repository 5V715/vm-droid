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

for tool in gcc make; do
    command -v $tool >/dev/null || { echo "spike: installing build tools"; sudo apt-get update -qq && sudo apt-get install -y -qq gcc make libvulkan-dev; break; }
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
    env "$@" GLASSVM_VK_STATS=1 timeout 12 es2gears_wayland 2>&1 | grep -E "vkstats|FPS|rror"
}
run "as it is"
run "no cleaning after waits" GLASSVM_VK_SKIP=waits
run "no cleaning at all" GLASSVM_VK_SKIP=all
run "as it is, without frame pacing" vblank_mode=0
run "no cleaning at all, without frame pacing" GLASSVM_VK_SKIP=all vblank_mode=0
