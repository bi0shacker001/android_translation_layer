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

# --- upstream test apps, pinned ---
commit=$(sed -n 's/^commit //p' "$here/compat/fixtures.txt")
python3 - "$here/compat/fixtures.txt" "$out" "$bt/aapt2" "$commit" <<'PY'
import hashlib, json, re, subprocess, sys, urllib.request, zipfile
spec, out, aapt2, commit = sys.argv[1:]
fixtures = []
for line in open(spec):
    line = line.strip()
    if not line or line.startswith('#') or line.startswith('commit '):
        continue
    parts = line.split()
    name, digest, env = parts[0], parts[1], parts[2:]
    path = f"{out}/{name}"
    if digest == '-':
        pass  # built above
    else:
        url = f"https://gitlab.com/android_translation_layer/atl_test_apks/-/raw/{commit}/{name}"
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
        'abis': abis, 'env': dict(e.split('=', 1) for e in env),
    })
json.dump(fixtures, open(f"{out}/fixtures.json", 'w'), indent=1)
print(json.dumps(fixtures, indent=1))
PY
