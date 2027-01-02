#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Disposable fedora:45 CI container only: install the RPM this run built and run
# the headless compatibility check against it.
set -euo pipefail
test -f /.dockerenv
rpm_dir=${1:?directory with the built RPM}
fixtures=${2:?directory with fixtures.json}
out=${3:?output directory}
here=$(cd "$(dirname "$0")" && pwd)
dnf -y install --setopt=install_weak_deps=False \
  "$rpm_dir"/onii-atl-*.x86_64.rpm \
  sway grim python3 python3-pillow dbus-daemon dbus-tools procps-ng binutils \
  mesa-dri-drivers mesa-libEGL mesa-libGL mesa-vulkan-drivers \
  google-noto-sans-fonts adwaita-icon-theme
if [ "${ATL_DIFFERENTIAL:-}" = true ]; then
  dnf -y install --setopt=install_weak_deps=False tesseract tesseract-langpack-eng gcc wayland-devel pkgconf-pkg-config
  export ATL_TEST_POINTER_DIR="$(mktemp -d)"
  bash "$here/build-test-pointer.sh" "$ATL_TEST_POINTER_DIR"
  export ATL_TEST_POINTER="$ATL_TEST_POINTER_DIR/virtual-pointer"
fi
rpm -q onii-atl
# Fedora gives sway a file capability (CAP_SYS_NICE) that a container cannot
# honour, so exec fails; a plain copy runs without it.
install -m 0755 "$(command -v sway)" /usr/local/bin/sway
mkdir -p "$out"
rpm -q onii-atl > "$out/package.txt"
# Build a test-only service on a separate bus. Never place it in the RPM.
dnf -y install --setopt=install_weak_deps=False cargo rust gcc
export ATL_TEST_SERVICE_DIR="$(mktemp -d)"
cargo build --locked --features testing --manifest-path "$here/../../../onii/service/Cargo.toml" \
  --bin rainbow-android-service --target-dir "$ATL_TEST_SERVICE_DIR"
cd /tmp
# Bus-activated Android1 must see the same synthetic package root as the headless app manager.
# This command runs only in the disposable CI container above.
HOME=/tmp/home XDG_DATA_HOME=/tmp/home/.local/share ANDROID_APP_DATA_DIR=/tmp/atl-data/ \
  dbus-run-session -- python3 -I "$here/compat/atl_compat.py" \
  --fixtures "$fixtures" --out "$out" --target fedora45-x86_64 \
  --expected "$here/compat/expected-fedora45-x86_64.json"
