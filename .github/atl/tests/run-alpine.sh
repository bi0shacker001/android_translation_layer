#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Disposable Alpine CI container only (release in ATL_ALPINE_RELEASE, default 3.23): install onii-atl from the repository
# this run built and run the headless compatibility check against it.
set -euo pipefail
test -f /.dockerenv
repo=${1:?directory holding <arch>/APKINDEX.tar.gz}
fixtures=${2:?directory with fixtures.json}
out=${3:?output directory}
here=$(cd "$(dirname "$0")" && pwd)
release=${ATL_ALPINE_RELEASE:-3.23}
arch=$(uname -m)
cp "$repo/$arch"/*.rsa.pub /etc/apk/keys/
echo "$repo" >> /etc/apk/repositories
apk update
apk add --no-cache onii-atl sway grim python3 py3-pillow dbus procps binutils \
  mesa-dri-gallium mesa-egl mesa-gl font-noto adwaita-icon-theme
apk info -v onii-atl
# Fedora gives sway a file capability (CAP_SYS_NICE) that a container cannot
# honour, so exec fails; a plain copy runs without it.
install -m 0755 "$(command -v sway)" /usr/local/bin/sway
mkdir -p "$out"
apk info -v onii-atl > "$out/package.txt"
# Use the actual newly installed APK, not the build tree or a second application.
apk add --no-cache g++ pkgconf qt6-qtbase-dev
bash "$here/check-installed-standalone.sh" "$here/../../../onii/android-apps" "$(command -v rainbow-android-apps)" \
  | tee "$out/standalone-cli.txt"
cd /tmp
# Bus-activated Android1 must see the same synthetic package root as the headless app manager.
# This command runs only in the disposable CI container above.
HOME=/tmp/home XDG_DATA_HOME=/tmp/home/.local/share ANDROID_APP_DATA_DIR=/tmp/atl-data/ \
  dbus-run-session -- python3 -I "$here/compat/atl_compat.py" \
  --fixtures "$fixtures" --out "$out" --target "alpine$release-$arch" \
  --expected "$here/compat/expected-alpine$release-$arch.json"
