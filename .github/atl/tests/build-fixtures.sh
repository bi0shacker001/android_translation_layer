#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Runs on the stock ubuntu-24.04 runner, which ships the Android SDK. Builds the
# atl-probe app from source and fetches the pinned upstream test apps, then writes
# fixtures.json (package, launch activity, native ABIs) for the test job.
# A JVM is used here, in CI only; nothing on the device needs one.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out=${1:?output directory}
mkdir -p "$out"
work=$(mktemp -d)
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Android SDK not found on the runner}}
bt=$(ls -d "$sdk"/build-tools/* | sort -V | tail -1)
# Newest stable platform (android-NN), not a preview such as android-37.2-beta3.
platform=$(ls -d "$sdk"/platforms/android-* | grep -E '/android-[0-9]+$' | sort -V | tail -1)/android.jar
test -f "$platform"
echo "build-tools: $bt"; echo "platform: $platform"
python3 "$here/../../../tools/framework-color-ids.py" --aapt "$bt/aapt"

# --- atl-probe ---
probe="$here/atl-probe"
"$bt/aapt2" compile --dir "$probe/res" -o "$work/res.zip"
"$bt/aapt2" link -I "$platform" --manifest "$probe/AndroidManifest.xml" -R "$work/res.zip" \
  -o "$work/base.apk"
mkdir -p "$work/classes" "$work/dex"
find "$probe/src" -name '*.java' > "$work/sources.txt"
javac -source 8 -target 8 -bootclasspath "$platform" -Xlint:-options -encoding UTF-8 \
  -d "$work/classes" @"$work/sources.txt"
find "$work/classes" -name '*.class' > "$work/classes.txt"
"$bt/d8" --min-api 23 --lib "$platform" --output "$work/dex" @"$work/classes.txt"
cp "$work/base.apk" "$work/unsigned.apk"
(cd "$work/dex" && zip -q -j "$work/unsigned.apk" classes.dex)
"$bt/zipalign" -p -f 4 "$work/unsigned.apk" "$work/aligned.apk"
# A throwaway key: the probe is a test app, its signer means nothing.
keytool -genkeypair -keystore "$work/probe.jks" -storepass atlprobe -keypass atlprobe \
  -alias probe -keyalg RSA -keysize 2048 -validity 3650 -dname CN=atl-probe >/dev/null 2>&1
"$bt/apksigner" sign --ks "$work/probe.jks" --ks-pass pass:atlprobe --key-pass pass:atlprobe \
  --v1-signing-enabled true --v2-signing-enabled true --min-sdk-version 23 \
  --out "$out/atl-probe.apk" "$work/aligned.apk"
"$bt/apksigner" verify --verbose "$out/atl-probe.apk" | head -5
# A real update of the same package for the store session test.
mkdir "$work/update"
sed -e 's/versionCode="7"/versionCode="8"/' -e 's/versionName="1.0"/versionName="1.1"/' \
  "$probe/AndroidManifest.xml" > "$work/update/AndroidManifest.xml"
"$bt/aapt2" link -I "$platform" --manifest "$work/update/AndroidManifest.xml" -R "$work/res.zip" -o "$work/update/base.apk"
(cd "$work/dex" && zip -q -j "$work/update/base.apk" classes.dex)
"$bt/zipalign" -p -f 4 "$work/update/base.apk" "$work/update/aligned.apk"
"$bt/apksigner" sign --ks "$work/probe.jks" --ks-pass pass:atlprobe --key-pass pass:atlprobe \
  --out "$out/atl-probe-update.apk" "$work/update/aligned.apk"
"$bt/apksigner" verify "$out/atl-probe-update.apk"

# Same code and key under another package name, signed with v2 only (no JAR
# signature), so the probe can check that ATL reads v2 signers.
"$bt/aapt2" link -I "$platform" --manifest "$probe/AndroidManifest.xml" -R "$work/res.zip" \
  --rename-manifest-package org.oniirainbow.atlprobe.peer -o "$work/peer-base.apk"
cp "$work/peer-base.apk" "$work/peer-unsigned.apk"
(cd "$work/dex" && zip -q -j "$work/peer-unsigned.apk" classes.dex)
"$bt/zipalign" -p -f 4 "$work/peer-unsigned.apk" "$work/peer-aligned.apk"
"$bt/apksigner" sign --ks "$work/probe.jks" --ks-pass pass:atlprobe --key-pass pass:atlprobe \
  --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled false --min-sdk-version 24 \
  --out "$out/atl-probe-peer.apk" "$work/peer-aligned.apk"
# apksigner wants a JAR signature for API levels below 24, so check it as an API 24 app.
"$bt/apksigner" verify --verbose --min-sdk-version 24 "$out/atl-probe-peer.apk" | head -5

# --- app bundle (tracker #1019, P15) ---
# The probe again as org.oniirainbow.atlprobe.bundle, shipped as an XAPK: base APK (not named
# base.apk, so ATL must find it by its code), a configuration split with an asset, a split
# with native code for a CPU that never exists here (must be left out), and an OBB file.
bpkg=org.oniirainbow.atlprobe.bundle
b="$work/bundle"; mkdir -p "$b/assets" "$b/x/lib/mips64" "$b/xapk/Android/obb/$bpkg"
"$bt/aapt2" link -I "$platform" --manifest "$probe/AndroidManifest.xml" -R "$work/res.zip" \
  --rename-manifest-package "$bpkg" -o "$b/base-res.apk"
cp "$b/base-res.apk" "$b/base-unsigned.apk"
(cd "$work/dex" && zip -q -j "$b/base-unsigned.apk" classes.dex)
split_manifest() {
  cat > "$b/$1.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$bpkg" android:versionCode="7" split="$1">
  <application android:hasCode="false" />
</manifest>
XML
}
split_manifest config.en
echo split-ok > "$b/assets/atl_split_probe.txt"
"$bt/aapt2" link -I "$platform" --manifest "$b/config.en.xml" -A "$b/assets" -o "$b/config.en-unsigned.apk"
split_manifest config.mips64
"$bt/aapt2" link -I "$platform" --manifest "$b/config.mips64.xml" -o "$b/config.mips64-unsigned.apk"
printf 'not a real library\n' > "$b/x/lib/mips64/libatlprobe.so"
(cd "$b/x" && zip -q -0 "$b/config.mips64-unsigned.apk" lib/mips64/libatlprobe.so)
for n in base config.en config.mips64; do
  "$bt/zipalign" -p -f 4 "$b/$n-unsigned.apk" "$b/$n-aligned.apk"
  "$bt/apksigner" sign --ks "$work/probe.jks" --ks-pass pass:atlprobe --key-pass pass:atlprobe \
    --v1-signing-enabled true --v2-signing-enabled true --min-sdk-version 23 \
    --out "$b/$n.apk" "$b/$n-aligned.apk"
done
cp "$b/base.apk" "$b/xapk/$bpkg.apk"
cp "$b/config.en.apk" "$b/config.mips64.apk" "$b/xapk/"
echo obb-ok > "$b/xapk/Android/obb/$bpkg/main.1.$bpkg.obb"
printf '{"package_name":"%s","split_apks":[{"file":"%s.apk","id":"base"},{"file":"config.en.apk","id":"config.en"},{"file":"config.mips64.apk","id":"config.mips64"}]}\n' \
  "$bpkg" "$bpkg" > "$b/xapk/manifest.json"
xapk_out=$(cd "$out" && pwd)/atl-probe-bundle.xapk
rm -f "$xapk_out"
(cd "$b/xapk" && zip -q -r "$xapk_out" manifest.json *.apk Android)
unzip -l "$xapk_out"
# Incomplete and mixed APK sets for PackageInstaller sessions (owner's 2026-12-31 item 25):
# the bundle's base again, but requiring its splits, and the language split signed by a
# second throwaway key.
sed 's|<application android:label="ATL probe">|<application android:label="ATL probe" android:isSplitRequired="true">|' \
  "$probe/AndroidManifest.xml" > "$b/required.xml"
grep -q 'android:isSplitRequired="true"' "$b/required.xml"
"$bt/aapt2" link -I "$platform" --manifest "$b/required.xml" -R "$work/res.zip" \
  --rename-manifest-package "$bpkg" -o "$b/required-unsigned.apk"
(cd "$work/dex" && zip -q -j "$b/required-unsigned.apk" classes.dex)
"$bt/zipalign" -p -f 4 "$b/required-unsigned.apk" "$b/required-aligned.apk"
"$bt/apksigner" sign --ks "$work/probe.jks" --ks-pass pass:atlprobe --key-pass pass:atlprobe \
  --v1-signing-enabled true --v2-signing-enabled true --min-sdk-version 23 \
  --out "$out/atl-probe-bundle-required.apk" "$b/required-aligned.apk"
keytool -genkeypair -keystore "$work/other.jks" -storepass atlother -keypass atlother \
  -alias other -keyalg RSA -keysize 2048 -validity 3650 -dname CN=atl-other >/dev/null 2>&1
"$bt/apksigner" sign --ks "$work/other.jks" --ks-pass pass:atlother --key-pass pass:atlother \
  --v1-signing-enabled true --v2-signing-enabled true --min-sdk-version 23 \
  --out "$out/atl-probe-bundle-config.en-otherkey.apk" "$b/config.en-aligned.apk"

# --- PackageInstaller single-APK session fixture ---
# Original synthetic app; uses this run's throwaway test key and never installs real data.
pi="$here/../../../tools/fixtures/package-installer"
mkdir -p "$work/pi/classes" "$work/pi/dex"
"$bt/aapt2" link -I "$platform" --manifest "$pi/AndroidManifest.xml" -o "$work/pi/base.apk"
javac -source 8 -target 8 -bootclasspath "$platform" -Xlint:-options -encoding UTF-8 \
  -d "$work/pi/classes" "$pi/InstallerFixture.java"
find "$work/pi/classes" -name '*.class' > "$work/pi/classes.txt"
"$bt/d8" --min-api 23 --lib "$platform" --output "$work/pi/dex" @"$work/pi/classes.txt"
(cd "$work/pi/dex" && zip -q -j "$work/pi/base.apk" classes.dex)
"$bt/zipalign" -p -f 4 "$work/pi/base.apk" "$work/pi/aligned.apk"
"$bt/apksigner" sign --ks "$work/probe.jks" --ks-pass pass:atlprobe --key-pass pass:atlprobe \
  --v1-signing-enabled true --v2-signing-enabled true --min-sdk-version 23 \
  --out "$out/package-installer.apk" "$work/pi/aligned.apk"
"$bt/apksigner" verify "$out/package-installer.apk"

# --- upstream test apps, pinned ---
commit=$(sed -n 's/^commit //p' "$here/compat/fixtures.txt")
python3 - "$here/compat/fixtures.txt" "$out" "$bt/aapt2" "$commit" <<'PY'
import hashlib, json, re, subprocess, sys, urllib.request, zipfile
spec, out, aapt2, commit = sys.argv[1:]
fixtures = []
urls = {}
for line in open(spec):
    parts = line.split()
    if len(parts) == 3 and parts[0] == 'url':
        if not parts[2].startswith('https://'):
            sys.exit(f"{parts[1]}: download URL must be https")
        urls[parts[1]] = parts[2]
for line in open(spec):
    line = line.strip()
    if not line or line.startswith('#') or line.startswith('commit ') or line.startswith('url '):
        continue
    parts = line.split()
    name, digest, env = parts[0], parts[1], parts[2:]
    only = [t for e in env if e.startswith('only=') for t in e[5:].split(',')]
    env = [e for e in env if not e.startswith('only=')]
    path = f"{out}/{name}"
    if digest == '-':
        pass  # built above
    else:
        url = urls.get(name) or f"https://gitlab.com/android_translation_layer/atl_test_apks/-/raw/{commit}/{name}"
        for attempt in range(3):
            try:
                urllib.request.urlretrieve(url, path)
                break
            except Exception as e:
                if attempt == 2:
                    raise
        got = hashlib.sha256(open(path, 'rb').read()).hexdigest()
        if got != digest:
            sys.exit(f"{name}: sha256 {got} != pinned {digest}")
    badging = subprocess.run([aapt2, 'dump', 'badging', path], capture_output=True, text=True).stdout
    pkg = re.search(r"package: name='([^']+)'", badging).group(1)
    act = re.search(r"launchable-activity: name='([^']+)'", badging)
    label = re.search(r"application-label:'([^']*)'", badging)
    abis = sorted({m.split('/')[1] for m in zipfile.ZipFile(path).namelist() if m.startswith('lib/') and m.count('/') >= 2})
    fixtures.append({
        'file': name, 'package': pkg,
        'activity': act.group(1) if act else None,
        'label': label.group(1) if label else pkg,
        'abis': abis, 'env': dict(e.split('=', 1) for e in env), 'only': only,
    })
json.dump(fixtures, open(f"{out}/fixtures.json", 'w'), indent=1)
print(json.dumps(fixtures, indent=1))
PY
