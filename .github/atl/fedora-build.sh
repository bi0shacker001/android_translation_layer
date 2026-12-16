#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
set -euo pipefail

# This script is only run in the disposable Fedora CI container.
test "$(rpm -E '%fedora')" = 45
test "$(uname -m)" = x86_64
test -f /.dockerenv
prefix=/usr/lib64/onii-atl
work="$RUNNER_TEMP/atl-native"
mkdir -p "$work/sources" "$work/build-jars" "$work/tools" out
root="$PWD"
dnf -y install --setopt=install_weak_deps=False \
  gcc gcc-c++ make meson ninja-build autoconf automake libtool \
  git curl tar unzip zip python3 findutils java-17-openjdk-devel pkgconf-pkg-config \
  'pkgconfig(alsa)' 'pkgconfig(egl)' 'pkgconfig(gl)' 'pkgconfig(fontconfig)' \
  'pkgconfig(glib-2.0)' 'pkgconfig(gtk4)' 'pkgconfig(gudev-1.0)' 'pkgconfig(libportal)' \
  'pkgconfig(libdrm)' 'pkgconfig(libbsd)' 'pkgconfig(libelf)' 'pkgconfig(libunwind)' \
  'pkgconfig(libcap)' 'pkgconfig(libpng)' 'pkgconfig(sqlite3)' 'pkgconfig(libwebp)' \
  'pkgconfig(liblz4)' 'pkgconfig(openxr)' 'pkgconfig(vulkan)' 'pkgconfig(wayland-client)' \
  'pkgconfig(wayland-protocols)' wayland-devel 'pkgconfig(webkitgtk-6.0)' \
  'pkgconfig(libsecret-1)' 'pkgconfig(libselinux)' 'pkgconfig(openssl)' \
  'pkgconfig(expat)' 'pkgconfig(icu-uc)' 'pkgconfig(liblzma)' 'pkgconfig(zlib)' \
  ffmpeg-free-devel valgrind-devel

export JAVA_HOME=/usr/lib/jvm/java-17-openjdk
test -x "$JAVA_HOME/bin/javac"
export PATH="$work/tools:$JAVA_HOME/bin:$prefix/bin:$PATH"
export PKG_CONFIG_PATH="$prefix/lib/pkgconfig"
export LD_LIBRARY_PATH="$prefix/lib:$prefix/lib/art"
export CPATH="$prefix/include"
export LIBRARY_PATH="$prefix/lib:$prefix/lib/art"

archive(){
  local name=$1 url=$2 algorithm=$3 digest=$4
  mkdir -p "$work/sources/$name"
  curl -fsSL --retry 3 --retry-delay 2 "$url" -o "$work/$name.tgz"
  printf '%s  %s\n' "$digest" "$work/$name.tgz" | "sha$algorithm"sum -c
  tar -xf "$work/$name.tgz" -C "$work/sources/$name" --strip-components=1
  printf '%s %s %s\n' "$name" "$digest" "$url" >> "$work/inputs.txt"
}
archive wolfssl \
  https://github.com/wolfSSL/wolfssl/archive/decea12e223869c8f8f3ab5a53dc90b69f436eb2.tar.gz \
  256 7a5ca6f13a58a93fb2eb361ff3f556867ee9da1c0f395098c4b7b0af292366d4
archive bionic \
  https://gitlab.com/android_translation_layer/bionic_translation/-/archive/6253dec7f24a57a94039a088cb436d880e92e3be/bionic_translation-6253dec7f24a57a94039a088cb436d880e92e3be.tar.gz \
  256 f1d599b7295ac1f0f261ef75319018bf1668aace53a67e4d8e8f0169e99c9c83
archive art \
  https://gitlab.com/android_translation_layer/art_standalone/-/archive/a1edfc40e8cea3644d80e4e776d3fa7fc397a1c2/art_standalone-a1edfc40e8cea3644d80e4e776d3fa7fc397a1c2.tar.gz \
  512 ea16e95d3c1f5282757a5110691c0ce759561938709f2e8c081bdbaf72a634a494813775765de801ac72178f2ee6accef10071d380fb2966cfff4c709b2c9488
(
  cd "$work/sources/wolfssl"
  autoreconf -i
  ./configure --prefix="$prefix" --libdir="$prefix/lib" --enable-shared \
    --disable-static --disable-opensslall --disable-opensslextra \
    --enable-aescbc-length-checks --enable-curve25519 --enable-ed25519 \
    --enable-ed25519-stream --enable-oldtls --enable-base64encode --enable-tlsx \
    --enable-scrypt --disable-examples --enable-crl --with-rsa --enable-certs \
    --enable-session-certs --enable-encrypted-keys --enable-cert-gen \
    --enable-cert-ext --enable-clr-monitor --enable-jni
  make -j3
  make install
)
meson setup "$work/bionic-build" "$work/sources/bionic" --prefix="$prefix" --libdir=lib
meson compile -C "$work/bionic-build" -j3
meson install -C "$work/bionic-build" --no-rebuild
make -C "$work/sources/art" -j3 ____PREFIX="$prefix" ____LIBDIR=lib
make -C "$work/sources/art" ____PREFIX="$prefix" ____LIBDIR=lib install
test -x "$prefix/bin/dx"
pkg-config --exists art-standalone

while read -r digest file; do
  [[ -n "$digest" && "$digest" != \#* ]] || continue
  [[ "$digest" =~ ^[0-9a-f]{64}$ && "$file" =~ ^[[:alnum:]_./-]+\.jar$ ]]
  target="$work/build-jars/$(basename "$file")"
  if ! curl -fsSL --retry 3 --retry-delay 2 "https://repo.maven.apache.org/maven2/$file" -o "$target"; then
    curl -fsSL --retry 3 --retry-delay 2 "https://repo1.maven.org/maven2/$file" -o "$target"
  fi
  printf '%s  %s\n' "$digest" "$target" | sha256sum -c
done < "$root/.github/atl/maven-build-deps.txt"
# Provide the existing generator's XMvn lookup interface using exact,
# checksum-pinned build-only jars instead of Maven's floating LATEST.
cat > "$work/tools/xmvn5-resolve" <<'RESOLVER'
#!/usr/bin/env bash
set -euo pipefail
if [[ "${1:-}" == -rc ]]; then shift; fi
classpath=
for dep in "$@"; do
    case "$dep" in
        org.ow2.asm:asm) jar=asm-9.9.jar ;;
        org.ow2.asm:asm-tree) jar=asm-tree-9.9.jar ;;
        gnu.getopt:java-getopt) jar=java-getopt-1.0.13.jar ;;
        *) echo "Unknown ATL build dependency: $dep" >&2; exit 1 ;;
    esac
    test -f "$ATL_BUILD_JARS/$jar"
    classpath="${classpath:+$classpath:}$ATL_BUILD_JARS/$jar"
done
test -n "$classpath"
printf '%s\n' "$classpath"
RESOLVER
chmod +x "$work/tools/xmvn5-resolve"
export ATL_BUILD_JARS="$work/build-jars"
meson setup "$work/atl-build" "$root" --prefix="$prefix" --libdir=lib -Ddownload_tool_deps=false
meson compile -C "$work/atl-build" -j3
meson test -C "$work/atl-build" --print-errorlogs
meson install -C "$work/atl-build" --no-rebuild
test -x "$prefix/bin/android-translation-layer"
readelf -h "$prefix/bin/android-translation-layer"
test -s "$prefix/lib/java/dex/android_translation_layer/api-impl.jar"
test -s "$prefix/lib/java/dex/android_translation_layer/framework-res.apk"
# Receipts and a Fedora-native install tree are build outputs. Do not publish
# a DNF package or claim app compatibility from a successful compile.
git -c safe.directory="$GITHUB_WORKSPACE" rev-parse HEAD > out/source-revision.txt
cp "$work/inputs.txt" out/source-inputs.txt
rpm -qa | LC_ALL=C sort > out/fedora-build-packages.txt
find "$prefix" -type f -printf '%P\n' | LC_ALL=C sort > out/staged-files.txt
