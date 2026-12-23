#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Disposable Alpine CI container only (3.23 or edge). Builds ATL's dependencies from the
# vendored aports APKBUILDs (Alpine ships them only in edge/testing) and onii-atl
# from the checked-out commit, into a local repository signed with a throwaway key.
# Output: out/<arch>/*.apk, APKINDEX.tar.gz and the throwaway public key.
set -euo pipefail
test -f /.dockerenv
root=$PWD
arch=$(uname -m)
apk add --no-cache alpine-sdk bash curl git sudo
adduser -D builder 2>/dev/null || true
addgroup builder abuild
echo 'builder ALL=(ALL) NOPASSWD: ALL' > /etc/sudoers.d/builder
work=/home/builder/work
repo=/home/builder/packages
mkdir -p "$work" "$repo"
cp -r "$root/.github/atl/apk/deps/." "$work/"
cp -r "$root/.github/atl/apk/onii-atl" "$work/"
revision=$(git -c safe.directory="$root" -C "$root" rev-parse HEAD)
# Commit time to the second (UTC), so two builds from one day still get rising versions
# and apk upgrade picks up the newer one.
date=$(TZ=UTC0 git -c safe.directory="$root" -C "$root" show -s --format=%cd --date=format-local:%Y%m%d%H%M%S HEAD)
export ATL_PKGVER="0_git$date" ATL_REVISION="${revision:0:12}"
git -c safe.directory="$root" -C "$root" archive --format=tar.gz --prefix="onii-atl-$ATL_PKGVER/" \
  -o "$work/onii-atl/onii-atl-$ATL_PKGVER.tar.gz" HEAD
chown -R builder:builder /home/builder
# HOME is set explicitly so the signing key lands in the builder user's home on every Alpine release (edge did not find it).
su builder -c "HOME=/home/builder abuild-keygen -a -n -q"
# Newer abuild keeps its keys under ~/.config/abuild instead of ~/.abuild, so look for the key.
pub=$(find /home/builder -name '*.rsa.pub' | head -1)
test -n "$pub" || { echo "no signing key was generated" >&2; find /home/builder -maxdepth 3 >&2; exit 1; }
keydir=$(dirname "$pub")
cp "$keydir"/*.rsa.pub /etc/apk/keys/
echo "$repo/work" >> /etc/apk/repositories
mkdir -p "$repo/work/$arch"
chown -R builder:builder "$repo"
apk update -q || true   # abuild installs build deps from the cached index

build_one() {
  local dir=$1
  echo "::group::abuild $dir"
  su builder -c "export HOME=/home/builder && cd $work/$dir && ATL_PKGVER=$ATL_PKGVER ATL_REVISION=$ATL_REVISION abuild checksum && ATL_PKGVER=$ATL_PKGVER ATL_REVISION=$ATL_REVISION abuild -r -P $repo"
  echo "::endgroup::"
  apk update -q
}

# wolfssl-jni comes from Alpine's own community repository.
apk add wolfssl-jni-dev
case "$arch" in aarch64) build_one vixl ;; esac
build_one bionic_translation
build_one art_standalone
build_one libopensles-standalone
build_one onii-atl

mkdir -p "$root/out"
cp -r "$repo/work/$arch" "$root/out/"
cp "$keydir"/*.rsa.pub "$root/out/$arch/"
printf '%s\n' "$revision" > "$root/out/source-revision.txt"
ls -la "$root/out/$arch"
