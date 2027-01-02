#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Run exclusively on a disposable hosted Linux Actions runner.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test -c /dev/kvm
test -r /dev/kvm && test -w /dev/kvm
fixtures=${1:?pinned fixture directory}
out=${2:?evidence directory}
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Android SDK required}}
here=$(cd "$(dirname "$0")" && pwd)
export ANDROID_AVD_HOME="$RUNNER_TEMP/atl-reference-avd"
mkdir -p "$ANDROID_AVD_HOME" "$out"
image='system-images;android-35;google_apis;x86_64'
sdkmanager "emulator" "platform-tools" "$image"
printf 'no\n' | avdmanager create avd -n atl_reference -k "$image" --device pixel_6 --force
serial=emulator-5554
emulator -avd atl_reference -port 5554 -no-window -no-audio -no-snapshot -no-boot-anim \
  -gpu swiftshader_indirect -accel on -memory 2048 -cores 2 > "$RUNNER_TEMP/atl-emulator.log" 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true' EXIT
timeout 120 adb -s "$serial" wait-for-device
timeout 240 bash -c 'until [ "$(adb -s "$1" shell getprop sys.boot_completed | tr -d "\r")" = 1 ]; do sleep 2; done' _ "$serial"
adb -s "$serial" shell wm size 800x1280
adb -s "$serial" shell wm density 160
adb -s "$serial" shell settings put system accelerometer_rotation 0
adb -s "$serial" shell settings put system user_rotation 1
adb -s "$serial" shell cmd uimode night no
adb -s "$serial" shell input keyevent 82
python3 "$here/compat/differential.py" --mode android --serial "$serial" --fixtures "$fixtures" --out "$out"
