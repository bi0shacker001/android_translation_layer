#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-only
# Called by meson.build: builds the crate and copies both programs to meson's output folder.
set -eu
src=$1 target=$2 out=$3
cargo build --release --locked --manifest-path "$src/Cargo.toml" --target-dir "$target"
cp "$target/release/rainbow-android-service" "$target/release/rainbow-android-ctl" "$out/"
