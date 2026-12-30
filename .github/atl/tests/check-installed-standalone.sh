#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Compile only the private-bus native CLI fixture, then exercise the installed package executable.
set -euo pipefail
source=${1:?Android Apps source}
executable=${2:?Installed Android Apps executable}
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
moc=/usr/lib/qt6/libexec/moc
if [[ ! -x $moc ]]; then moc=/usr/lib64/qt6/libexec/moc; fi
test -x "$moc"
test -x "$executable"
"$moc" "$source/tests/standalone_cli_test.cpp" -o "$work/standalone_cli_test.moc"
g++ -std=c++17 -fPIC -I"$work" "$source/tests/standalone_cli_test.cpp" -o "$work/standalone-cli-test" $(pkg-config --cflags --libs Qt6Core Qt6DBus Qt6Test)
ATL_APPS_EXECUTABLE="$executable" QT_QPA_PLATFORM=offscreen QT_QUICK_BACKEND=software \
  dbus-run-session --config-file="$source/tests/private-session.conf" -- "$work/standalone-cli-test" -o -,txt
