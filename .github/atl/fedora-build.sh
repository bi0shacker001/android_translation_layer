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
  gcc gcc-c++ make meson ninja-build autoconf automake libtool dbus-daemon \
  git curl tar unzip zip python3 findutils pkgconf-pkg-config \
  'pkgconfig(alsa)' 'pkgconfig(egl)' 'pkgconfig(gl)' 'pkgconfig(fontconfig)' \
  'pkgconfig(glib-2.0)' 'pkgconfig(gtk4)' 'pkgconfig(gudev-1.0)' 'pkgconfig(libportal)' \
  'pkgconfig(libdrm)' 'pkgconfig(libbsd)' 'pkgconfig(libelf)' 'pkgconfig(libunwind)' \
  'pkgconfig(libcap)' 'pkgconfig(libpng)' 'pkgconfig(sqlite3)' 'pkgconfig(libwebp)' \
  'pkgconfig(liblz4)' 'pkgconfig(openxr)' 'pkgconfig(vulkan)' 'pkgconfig(wayland-client)' \
  'pkgconfig(wayland-protocols)' wayland-devel 'pkgconfig(webkitgtk-6.0)' \
  'pkgconfig(manette-0.2)' 'pkgconfig(libpipewire-0.3)' 'pkgconfig(libsecret-1)' 'pkgconfig(speech-dispatcher)' 'pkgconfig(libselinux)' 'pkgconfig(openssl)' \
  'pkgconfig(expat)' 'pkgconfig(icu-uc)' 'pkgconfig(liblzma)' 'pkgconfig(zlib)' \
  ffmpeg-free-devel valgrind-devel \
  qt6-qtbase-devel qt6-qtdeclarative-devel cmake extra-cmake-modules \
  "cmake(KF6KCMUtils)" "cmake(KF6CoreAddons)" "cmake(KF6I18n)" kf6-kirigami

python3 .github/atl/tests/test-fedora-wrapper.py

test -x "$JAVA_HOME/bin/javac"
"$JAVA_HOME/bin/javac" -version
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
    --enable-scrypt --disable-examples --enable-crl --enable-jni --enable-sessioncerts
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

. "$root/.github/atl/tool-deps.sh" "$work"
meson setup "$work/atl-build" "$root" --prefix="$prefix" --libdir=lib -Ddownload_tool_deps=false
meson compile -C "$work/atl-build" -j3
meson test -C "$work/atl-build" --print-errorlogs
# The review history contains source-level regressions; qualify against the actual native build's hax.jar.
cc -Wall -Wextra -Werror tests/ime-surrounding/surrounding-text.c \
  -o "$work/ime-surrounding-text" $(pkg-config --cflags --libs glib-2.0)
"$work/ime-surrounding-text"
"$JAVA_HOME/bin/java" --class-path "$work/atl-build/src/api-impl/hax.jar" ci/fedora/NotificationChannelBubblesTest.java
"$JAVA_HOME/bin/java" --class-path "$work/atl-build/src/api-impl/hax.jar" ci/fedora/ShortcutCapacityTest.java
"$JAVA_HOME/bin/java" --class-path "$work/atl-build/src/api-impl/hax.jar" ci/fedora/NetworkCallbackApiTest.java
meson install -C "$work/atl-build" --no-rebuild
test -x "$prefix/bin/android-translation-layer"
readelf -h "$prefix/bin/android-translation-layer"
test -s "$prefix/lib/java/dex/android_translation_layer/api-impl.jar"
test -s "$prefix/lib/java/dex/android_translation_layer/framework-res.apk"
# The Android apps window (tracker #1011), into the same prefix; the spec links it into /usr/bin.
meson setup "$work/apps-build" "$root/onii/android-apps" --prefix="$prefix" --libdir=lib
meson compile -C "$work/apps-build" -j3
meson test -C "$work/apps-build" --print-errorlogs
meson install -C "$work/apps-build" --no-rebuild
test -x "$prefix/bin/rainbow-android-apps"
test -s "$prefix/share/applications/com.oniimediaworks.rainbow.AndroidApps.desktop"
# The same views and backend, embedded as Lavender's private native Settings KCM.
cmake -S "$root/onii/android-apps/kcm" -B "$work/apps-kcm-build" -G Ninja \
  -DCMAKE_INSTALL_PREFIX="$prefix" -DKDE_INSTALL_LIBDIR=lib -DBUILD_TESTING=ON \
  -DATL_KCM_TEST_ROOT="$prefix/lib/lavender-settings/plugins"
cmake --build "$work/apps-kcm-build" -j3
cmake --install "$work/apps-kcm-build"
ctest --test-dir "$work/apps-kcm-build" --output-on-failure
test -s "$prefix/lib/lavender-settings/plugins/plasma/kcms/systemsettings/kcm_rainbow_android_apps.so"
# The ATL runtime service (tracker #1019 P2), into the same prefix; the spec puts its D-Bus
# activation file and user unit where the session finds them. dbus-daemon is already installed for the apps test.
dnf -y install --setopt=install_weak_deps=False cargo rust
meson setup "$work/service-build" "$root/onii/service" --prefix="$prefix" --libdir=lib
meson compile -C "$work/service-build"
meson test -C "$work/service-build" --print-errorlogs
meson install -C "$work/service-build" --no-rebuild
test -x "$prefix/libexec/rainbow-android-service"
test -x "$prefix/bin/rainbow-android-ctl"
# Receipts and a Fedora-native install tree are build outputs. Do not publish
# a DNF package or claim app compatibility from a successful compile.
git -c safe.directory="$GITHUB_WORKSPACE" rev-parse HEAD > out/source-revision.txt
cp "$work/inputs.txt" out/source-inputs.txt
rpm -qa | LC_ALL=C sort > out/fedora-build-packages.txt
find "$prefix" -type f -printf '%P\n' | LC_ALL=C sort > out/staged-files.txt

# Preserve upstream terms and provenance. Build-only Maven inputs are not packaged.
notice="$prefix/atl-licenses"
mkdir -p "$notice/atl"
install -m 0644 LICENSE.txt "$notice/atl/LICENSE.txt"
install -Dm 0644 res/framework-res/NOTICE "$notice/atl/res/framework-res/NOTICE"
for component in art bionic wolfssl; do
  (
    cd "$work/sources/$component"
    find . -type f \( -iname 'license*' -o -iname 'copying*' -o -iname 'notice*' \
      -o -iname 'copyright*' -o -iname 'third*party*' -o -name MODULE_LICENSE_APACHE2 \) -print0 |
    while IFS= read -r -d '' file; do
      install -Dm 0644 "$file" "$notice/$component/$file"
    done
  )
  test -d "$notice/$component"
done
cp out/source-revision.txt out/source-inputs.txt "$notice/"
cat > "$notice/LicenseRef-ATL-Bundled-Components.txt" <<'LICENSES'
This test package bundles independently licensed dependencies; this identifier
refers to their respective upstream licenses and notices in this directory,
not a new license or a Fedora distribution license review. The source receipts
identify the corresponding pinned source archives and ATL source commit.
LICENSES
rm -rf "$prefix/include" "$prefix/lib/pkgconfig"
find "$prefix" -type f \( -name '*.a' -o -name '*.la' \) -delete
dnf -y install --setopt=install_weak_deps=False rpm-build chrpath
# Fedora's RPATH check accepts $ORIGIN, but not the equivalent braced
# spelling in the built ART libraries. chrpath changes only the path
# string, preserving the existing dynamic tag and search order.
while IFS= read -r -d '' elf; do
  if ! record=$(LC_ALL=C chrpath -l "$elf" 2>/dev/null); then continue; fi
  case "$record" in
    *' RPATH='*) tag=RPATH ;;
    *' RUNPATH='*) tag=RUNPATH ;;
    *) continue ;;
  esac
  old=${record#*" $tag="}
  case "$old" in
    *'${ORIGIN}'*)
      new=${old//\$\{ORIGIN\}/\$ORIGIN}
      [[ "$new" != "$old" ]]
      chrpath -r "$new" "$elf"
      [[ "$(LC_ALL=C chrpath -l "$elf")" == "$elf: $tag=$new" ]]
      ;;
  esac
done < <(find -P "$prefix" -type f -print0)
# Independently inspect the ELF dynamic tags, including any chrpath
# cannot read. Only regular files beneath the prefix are inspected.
while IFS= read -r -d '' elf; do
  if ! dynamic=$(LC_ALL=C readelf -d "$elf" 2>/dev/null); then continue; fi
  if grep -E '\((RPATH|RUNPATH)\)' <<<"$dynamic" | grep -F '${ORIGIN}'; then
    printf 'Braced ORIGIN remains in %s\n' "$elf" >&2
    exit 1
  fi
done < <(find -P "$prefix" -type f -print0)
rpm_top="$work/rpm"
install -d "$rpm_top/SOURCES"
tar -C "$prefix" -cf "$rpm_top/SOURCES/runtime.tar.gz" .
revision=$(cut -c1-12 out/source-revision.txt)
rpmbuild -bb --define "_topdir $rpm_top" --define "atl_revision $revision" .github/atl/onii-atl.spec
rpm_file=("$rpm_top"/RPMS/x86_64/onii-atl-*.rpm)
test "${#rpm_file[@]}" = 1
test -f "${rpm_file[0]}"
install_root="$work/smoke-root"
mkdir -p "$install_root"
# An empty DNF5 installroot has no repo configuration. Resolve against
# the enclosing Fedora 45 runner's repos while installing to the empty
# root and its own RPM database; no build-host packages are inherited.
dnf -y --use-host-config --installroot "$install_root" --releasever=45 --setopt=install_weak_deps=False \
  install "${rpm_file[0]}" coreutils glibc
(
  cd /
  unset LD_LIBRARY_PATH
  # Stock KDE uses the desktop entry. Check its target inside the clean RPM root.
  desktop="$install_root/usr/share/applications/com.oniimediaworks.rainbow.AndroidApps.desktop"
  grep -Fxq 'Exec=rainbow-android-apps %f' "$desktop"
  grep -Fxq 'MimeType=application/vnd.android.package-archive;' "$desktop"
  QT_QPA_PLATFORM=offscreen chroot "$install_root" /usr/bin/rainbow-android-apps --help > "$work/installed-apps-help.txt"
  grep -q -- '--profile' "$work/installed-apps-help.txt"
  chroot "$install_root" /usr/bin/android-translation-layer --help
  test -s "$install_root/usr/lib64/lavender-settings/plugins/plasma/kcms/systemsettings/kcm_rainbow_android_apps.so"
  test ! -e "$install_root/usr/lib64/qt6/plugins/plasma/kcms/systemsettings/kcm_rainbow_android_apps.so"
) | tee out/installed-cli-help.txt
grep -qi 'usage' out/installed-cli-help.txt
cp "${rpm_file[0]}" out/
(cd out && sha256sum ./*.rpm > sha256sums.txt)
# In the log too, so a repository pin can be written without downloading the artifact.
cat out/sha256sums.txt
