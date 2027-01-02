#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Run exclusively on a disposable hosted Linux Actions runner.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
fixtures=${1:?pinned fixture directory}
out=${2:?evidence directory}
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Android SDK required}}
here=$(cd "$(dirname "$0")" && pwd)
export ANDROID_AVD_HOME="$RUNNER_TEMP/atl-reference-avd"
mkdir -p "$ANDROID_AVD_HOME" "$out"
stage=setup
pid=
on_exit() {
  rc=$?
  if [ -n "$pid" ]; then
    kill "$pid" 2>/dev/null || true
  fi
  printf 'stage=%s\nexit=%s\n' "$stage" "$rc" > "$out/setup-status.txt"
  if [ "$rc" != 0 ] && [ -f "$RUNNER_TEMP/atl-emulator.log" ]; then
    # Only bounded diagnostic lines from this disposable emulator, never a host/app account log.
    grep -Ei 'error|warning|failed|fatal|KVM|accel' "$RUNNER_TEMP/atl-emulator.log" |
      tail -50 > "$out/emulator-diagnostics.txt" || true
  fi
}
trap on_exit EXIT
test -c /dev/kvm
test -r /dev/kvm && test -w /dev/kvm
cmdline="$sdk/cmdline-tools/latest/bin"
if [ ! -x "$cmdline/sdkmanager" ]; then
  manager=$(find "$sdk/cmdline-tools" -maxdepth 3 -type f -name sdkmanager | sort -V | tail -1)
  test -n "$manager"
  cmdline=$(dirname "$manager")
fi
test -x "$cmdline/sdkmanager"
test -x "$cmdline/avdmanager"
export PATH="$cmdline:$sdk/platform-tools:$sdk/emulator:$PATH"
image='system-images;android-35;default;x86_64'
printf '%s\n' "$image" > "$out/reference-image.txt"
stage=sdk_install
sdkmanager --sdk_root="$sdk" "emulator" "platform-tools" "$image"
stage=avd_create
printf 'no\n' | avdmanager create avd -n atl_reference -k "$image" --device pixel_6 --force
# Configure the physical display before boot; changing wm size after boot
# caused a Pixel Launcher ANR in the first landscape reference captures.
config="$ANDROID_AVD_HOME/atl_reference.avd/config.ini"
test -f "$config"
sed -i -E '/^(hw.lcd.width|hw.lcd.height|hw.lcd.density|hw.initialOrientation)=/d' "$config"
printf 'hw.lcd.width=1280\nhw.lcd.height=800\nhw.lcd.density=160\nhw.initialOrientation=landscape\n' >> "$config"
serial=emulator-5554
stage=avd_boot
emulator -avd atl_reference -port 5554 -no-window -no-audio -no-snapshot -no-boot-anim \
  -gpu swiftshader_indirect -accel on -memory 3072 -cores 2 > "$RUNNER_TEMP/atl-emulator.log" 2>&1 &
pid=$!
timeout 120 adb -s "$serial" wait-for-device
timeout 240 bash -c 'until [ "$(adb -s "$1" shell getprop sys.boot_completed | tr -d "\r")" = 1 ]; do sleep 2; done' _ "$serial"
stage=booted
adb -s "$serial" shell getprop ro.build.version.sdk > "$out/reference-api.txt"
adb -s "$serial" shell getprop ro.product.cpu.abi > "$out/reference-abi.txt"
adb -s "$serial" shell wm size > "$out/reference-display.txt"
adb -s "$serial" shell wm density >> "$out/reference-display.txt"
adb -s "$serial" shell settings put system accelerometer_rotation 0
adb -s "$serial" shell cmd uimode night no
adb -s "$serial" shell input keyevent 82
sleep 20
stage=app_capture
capture_rc=0
python3 "$here/compat/differential.py" --mode android --serial "$serial" --fixtures "$fixtures" --out "$out" || capture_rc=$?
if [ "${ATL_PROPRIETARY_SMOKE:-}" = true ]; then
  stage=proprietary_capture
  python3 "$here/compat/proprietary_smoke.py" --mode android --serial "$serial" --out "$out/proprietary-metrics.json" || capture_rc=1
fi
if [ "$capture_rc" != 0 ]; then
  stage=app_capture_failed
  exit "$capture_rc"
fi
stage=done
