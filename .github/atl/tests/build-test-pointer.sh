#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Compile a test-only persistent pointer; source protocol is vendored MIT.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
dir=${1:?temporary build directory}
here=$(cd "$(dirname "$0")" && pwd)/compat
mkdir -p "$dir"
protocol="$here/protocol/wlr-virtual-pointer-unstable-v1.xml"
wayland-scanner client-header "$protocol" "$dir/wlr-virtual-pointer-client.h"
wayland-scanner private-code "$protocol" "$dir/wlr-virtual-pointer-protocol.c"
cc -std=c99 -Wall -Wextra -Werror -I"$dir" "$here/virtual-pointer.c" \
    "$dir/wlr-virtual-pointer-protocol.c" $(pkg-config --cflags --libs wayland-client) \
    -o "$dir/virtual-pointer"
