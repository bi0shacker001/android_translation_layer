#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
set -euo pipefail

source "$(dirname "$0")/sources.sh"
build_root=${1:?Provide an absolute CI build directory}
logs=${2:?Provide an absolute CI logs directory}
prefix=$build_root/prefix
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT

apk=$scratch/AdaptiveIconDemo.apk
fetch_checked \
    "https://gitlab.com/android_translation_layer/atl_test_apks/-/raw/$fixture_commit/AdaptiveIconDemo.apk" \
    "$fixture_sha256" "$apk"
export XDG_CACHE_HOME="$scratch/cache"
export XDG_DATA_HOME="$scratch/data"
export XDG_CONFIG_HOME="$scratch/config"
export XDG_RUNTIME_DIR="$scratch/runtime"
export ANDROID_APP_DATA_DIR="$scratch/app-data"
install -d -m 700 "$XDG_CACHE_HOME" "$XDG_DATA_HOME" "$XDG_CONFIG_HOME" "$XDG_RUNTIME_DIR" "$ANDROID_APP_DATA_DIR"

export LD_LIBRARY_PATH="$prefix/lib:$prefix/lib/art"
export GDK_BACKEND=x11 GDK_DEBUG=gl-egl GSK_RENDERER=cairo LIBGL_ALWAYS_SOFTWARE=1
export NO_AT_BRIDGE=1 GTK_A11Y=none

timeout -k 5s 60s dbus-run-session -- bash -euo pipefail -s -- "$prefix" "$logs" "$apk" <<'INNER'
prefix=$1
logs=$2
apk=$3
Xvfb :99 -screen 0 1280x720x24 -nolisten tcp > "$logs/xvfb.log" 2>&1 &
display_pid=$!
trap 'kill "${atl_pid:-}" "$display_pid" 2>/dev/null || true' EXIT
export DISPLAY=:99
for ((attempt = 0; attempt < 50; attempt++)); do
    if xdotool getdisplaygeometry >/dev/null 2>&1; then
        break
    fi
    sleep 0.1
done
xdotool getdisplaygeometry

"$prefix/bin/android-translation-layer" "$apk" \
    -l com/example/adaptiveicondemo/MainActivity > "$logs/atl-smoke.log" 2>&1 &
atl_pid=$!
if ! timeout 40s xdotool search --sync --onlyvisible --pid "$atl_pid"; then
    cat "$logs/atl-smoke.log"
    echo 'AdaptiveIconDemo did not map a visible window within 40 seconds.' >&2
    exit 1
fi
sleep 2
kill -0 "$atl_pid"
xdotool search --onlyvisible --pid "$atl_pid"
echo 'AdaptiveIconDemo mapped a visible window and ATL remained running.'
INNER
