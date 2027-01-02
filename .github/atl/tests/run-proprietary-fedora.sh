#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Dedicated disposable native run. Only generic metrics escape the test container.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test -f /.dockerenv
rpm_dir=${1:?qualified RPM artifact directory}
rpm_source=${2:?exact RPM source commit}
out=${3:?metrics directory}
fixtures=${4:-}
here=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$out"
test "$(cat "$rpm_dir/source-revision.txt")" = "$rpm_source"
(cd "$rpm_dir" && sha256sum -c sha256sums.txt)
printf 'runtime_source=%s\n' "$rpm_source" > "$out/runtime-provenance.txt"
dnf -y install --setopt=install_weak_deps=False \
  "$rpm_dir"/onii-atl-*.x86_64.rpm \
  sway grim python3 python3-pillow dbus-daemon dbus-tools procps-ng binutils \
  mesa-dri-drivers mesa-libEGL mesa-libGL mesa-vulkan-drivers \
  google-noto-sans-fonts adwaita-icon-theme tesseract tesseract-langpack-eng gcc wayland-devel pkgconf-pkg-config
export ATL_TEST_POINTER_DIR="$(mktemp -d)"
bash "$here/build-test-pointer.sh" "$ATL_TEST_POINTER_DIR"
export ATL_TEST_POINTER="$ATL_TEST_POINTER_DIR/virtual-pointer"
install -m 0755 "$(command -v sway)" /usr/local/bin/sway
# All runtime/profile/screens/logs go to a private disposable directory. Only
# the specific JSON output and source receipt are uploaded.
dbus-run-session -- python3 - "$here/compat" "$out" "$fixtures" <<'PY'
import sys
import subprocess
import tempfile
from pathlib import Path

sys.path.insert(0, sys.argv[1])
from atl_compat import Run

with tempfile.TemporaryDirectory(prefix='atl-proprietary-native-') as workspace:
    test = Run(workspace, workspace, 'fedora45-x86_64', '')
    test.start_sway()
    try:
        if sys.argv[3]:
            args = ['differential.py', '--mode', 'atl', '--fixtures', sys.argv[3], '--out', sys.argv[2]]
            timeout = 300
        else:
            args = ['proprietary_smoke.py', '--mode', 'atl', '--out',
                    str(Path(sys.argv[2]) / 'proprietary-metrics.json')]
            timeout = 180
        result = subprocess.run([sys.executable, str(Path(sys.argv[1]) / args[0]), *args[1:]],
                                env=test.env, timeout=timeout)
    finally:
        test.sway.terminate()
        test.sway.wait(10)
    sys.exit(result.returncode)
PY
