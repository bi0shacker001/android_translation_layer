#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
set -euo pipefail

source "$(dirname "$0")/sources.sh"
build_root=${1:?Provide an absolute CI build directory}
logs=${2:?Provide an absolute CI logs directory}
atl_source=$(pwd)
prefix=$build_root/prefix
mkdir -p "$build_root" "$logs" "$prefix"
exec > >(tee "$logs/build.log") 2>&1

export PATH="$prefix/bin:$PATH"
export PKG_CONFIG_PATH="$prefix/lib/pkgconfig"
export LD_LIBRARY_PATH="$prefix/lib:$prefix/lib/art"
export CPATH="$prefix/include"
export LIBRARY_PATH="$prefix/lib"
# Use a conservative parallelism limit for ART on the standard hosted runner.
jobs=2

cd "$build_root"
fetch_checked \
    https://github.com/adoptium/temurin8-binaries/releases/download/jdk8u472-b08/OpenJDK8U-jdk_x64_linux_hotspot_8u472b08.tar.gz \
    5becaa4ac660e844c5a39e2ebc39ff5ac824c37ff1b625af8c8b111dc13c3592 jdk8.tar.gz
mkdir -p jdk8 bin
tar -xzf jdk8.tar.gz --strip-components=1 -C jdk8
ln -s /usr/bin/python3 bin/python

(
    export JAVA_HOME="$build_root/jdk8"
    export PATH="$JAVA_HOME/bin:$build_root/bin:$PATH"
    checkout_pinned https://github.com/wolfSSL/wolfssl.git "$wolfssl_commit" wolfssl
    cd wolfssl
    autoreconf -i
    ./configure --prefix="$prefix" --libdir="$prefix/lib" \
        --enable-shared --disable-opensslall --disable-opensslextra \
        --enable-aescbc-length-checks --enable-curve25519 --enable-ed25519 \
        --enable-ed25519-stream --enable-oldtls --enable-base64encode \
        --enable-tlsx --enable-scrypt --disable-examples --enable-crl \
        --enable-jni --enable-sessioncerts
    make -j"$jobs"
    make install
)

checkout_pinned https://gitlab.com/android_translation_layer/bionic_translation.git "$bionic_commit" bionic
meson setup bionic-build bionic --prefix="$prefix" --libdir=lib
meson compile -C bionic-build -j "$jobs"
meson install -C bionic-build --no-rebuild

(
    export JAVA_HOME="$build_root/jdk8"
    export PATH="$JAVA_HOME/bin:$build_root/bin:$PATH"
    checkout_pinned https://gitlab.com/android_translation_layer/art_standalone.git "$art_commit" art
    make -C art -j"$jobs" ____PREFIX="$prefix" ____LIBDIR=lib
    make -C art ____PREFIX="$prefix" ____LIBDIR=lib install
)

maven=https://repo.maven.apache.org/maven2
fetch_checked "$maven/org/ow2/asm/asm/9.8/asm-9.8.jar" \
    876eab6a83daecad5ca67eb9fcabb063c97b5aeb8cf1fca7a989ecde17522051 asm.jar
fetch_checked "$maven/org/ow2/asm/asm-tree/9.8/asm-tree-9.8.jar" \
    14b7880cb7c85eed101e2710432fc3ffb83275532a6a894dc4c4095d49ad59f1 asm-tree.jar
fetch_checked "$maven/gnu/getopt/java-getopt/1.0.13/java-getopt-1.0.13.jar" \
    f09dc6369ffc4fe4362cbd49b6ac6c4a7471375ac5d884c71b0a625a889c38c4 getopt.jar

export JAVA_HOME=/usr/lib/jvm/java-17-openjdk
export PATH="$JAVA_HOME/bin:$PATH"
meson setup atl-build "$atl_source" --prefix="$prefix" --libdir=lib \
    -Ddownload_tool_deps=false -Dasm_jar_path="$build_root/asm.jar" \
    -Dasm_tree_jar_path="$build_root/asm-tree.jar" -Dgetopt_jar_path="$build_root/getopt.jar"
meson compile -C atl-build -j "$jobs"
meson compile -C atl-build test_runner.jar
meson install -C atl-build --no-rebuild
