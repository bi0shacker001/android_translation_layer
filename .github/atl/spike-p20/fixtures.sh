#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Tracker #1019 P20 spike, stock ubuntu-24.04 runner (Android SDK, a JVM in CI only).
# Builds the raw-binder client and fetches microG's GmsCore and Companion from their
# latest GitHub release, recording what each APK declares.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out=${1:?output directory}
mkdir -p "$out/meta"
work=$(mktemp -d)
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Android SDK not found}}
bt=$(ls -d "$sdk"/build-tools/* | sort -V | tail -1)
platform=$(ls -d "$sdk"/platforms/android-* | grep -E '/android-[0-9]+$' | sort -V | tail -1)/android.jar

c="$here/client"
"$bt/aapt2" compile --dir "$c/res" -o "$work/res.zip"
"$bt/aapt2" link -I "$platform" --manifest "$c/AndroidManifest.xml" "$work/res.zip" -o "$work/base.apk"
mkdir -p "$work/classes" "$work/dex"
find "$c/src" -name '*.java' > "$work/sources.txt"
javac -source 8 -target 8 -bootclasspath "$platform" -Xlint:-options -encoding UTF-8 -d "$work/classes" @"$work/sources.txt"
find "$work/classes" -name '*.class' > "$work/classes.txt"
"$bt/d8" --min-api 23 --lib "$platform" --output "$work/dex" @"$work/classes.txt"
cp "$work/base.apk" "$work/unsigned.apk"
(cd "$work/dex" && zip -q -j "$work/unsigned.apk" classes.dex)
"$bt/zipalign" -p -f 4 "$work/unsigned.apk" "$work/aligned.apk"
keytool -genkeypair -keystore "$work/k.jks" -storepass spikeks -keypass spikeks -alias k -keyalg RSA \
  -keysize 2048 -validity 3650 -dname CN=gms-spike >/dev/null 2>&1
"$bt/apksigner" sign --ks "$work/k.jks" --ks-pass pass:spikeks --key-pass pass:spikeks --min-sdk-version 23 \
  --out "$out/gms-spike.apk" "$work/aligned.apk"

# Client built with Google's own play-services libraries (Gradle, CI only).
gv=8.10.2
curl -fsSL -o "$work/gradle.zip" "https://services.gradle.org/distributions/gradle-$gv-bin.zip"
unzip -q "$work/gradle.zip" -d "$work"
cp -r "$here/libclient" "$work/libclient"
(cd "$work/libclient" && "$work/gradle-$gv/bin/gradle" --no-daemon -q assembleDebug)
cp "$work/libclient/build/outputs/apk/debug/"*.apk "$out/gms-lib.apk"

# microG release assets (Apache-2.0). Print every asset so the report can name what exists.
auth=()
[ -n "${GITHUB_TOKEN:-}" ] && auth=(-H "Authorization: Bearer $GITHUB_TOKEN")
curl -fsSL "${auth[@]}" https://api.github.com/repos/microg/GmsCore/releases/latest > "$work/rel.json"
python3 - "$work/rel.json" "$out" <<'PY'
import json, sys, urllib.request, hashlib
rel = json.load(open(sys.argv[1])); out = sys.argv[2]
names = [a['name'] for a in rel['assets']]
print('release', rel['tag_name'], 'assets:', names)
want = {}
for a in rel['assets']:
    n = a['name']
    if not n.endswith('.apk') or '-hw' in n or 'huawei' in n.lower():
        continue
    if n.startswith('com.google.android.gms') and 'gms' not in want:
        want['gms'] = a
    elif n.startswith('com.android.vending') and 'vending' not in want:
        want['vending'] = a
info = {'tag': rel['tag_name'], 'assets': names}
for k, a in want.items():
    p = f"{out}/microg-{k}.apk"
    urllib.request.urlretrieve(a['browser_download_url'], p)
    info[k] = {'name': a['name'], 'url': a['browser_download_url'],
               'sha256': hashlib.sha256(open(p, 'rb').read()).hexdigest()}
json.dump(info, open(f"{out}/meta/release.json", 'w'), indent=1)
print(json.dumps(info, indent=1))
if 'gms' not in want:
    sys.exit('no GmsCore APK in the latest release')
PY

for f in "$out"/*.apk; do
  b=$(basename "$f" .apk)
  "$bt/aapt2" dump badging "$f" > "$out/meta/$b.badging.txt" 2>&1 || true
  "$bt/aapt2" dump xmltree --file AndroidManifest.xml "$f" > "$out/meta/$b.manifest.txt" 2>&1 || true
  unzip -l "$f" | awk '{print $4}' | grep -E '^lib/' > "$out/meta/$b.libs.txt" || true
  unzip -l "$f" | awk '{print $4}' | grep -cE '^classes[0-9]*\.dex$' > "$out/meta/$b.dexcount.txt" || true
done
python3 - "$out/meta" <<'PY'
import re, sys, glob, os
meta = sys.argv[1]
for m in sorted(glob.glob(f'{meta}/microg-*.manifest.txt')):
    t = open(m, errors='replace').read()
    b = os.path.basename(m).replace('.manifest.txt', '')
    count = lambda tag: len(re.findall(rf'E: {tag} \(line', t))
    procs = sorted(set(re.findall(r'android:process\(0x[0-9a-f]+\)="([^"]+)"', t)))
    shared = re.findall(r'android:sharedUserId\(0x[0-9a-f]+\)="([^"]+)"', t)
    perms = len(re.findall(r'E: uses-permission', t))
    s = (f"{b}: activities={count('activity')} services={count('service')} receivers={count('receiver')} "
         f"providers={count('provider')} uses-permission={perms} processes={procs} sharedUserId={shared}")
    print(s)
    open(f'{meta}/{b}.summary.txt', 'w').write(s + '\n')
PY
ls -la "$out" "$out/meta"
