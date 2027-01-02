#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Keep public/private framework color IDs and the checked-in APK in sync.

Regenerate with the official SDK 35 aapt (v0.2-11948202) and the source
public-final.xml. All names/IDs come from resources, never app-specific maps.
"""
import argparse
from pathlib import Path
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "res/framework-res"
PUBLIC = ROOT / "src/api-impl/android/R.java"
PRIVATE = ROOT / "src/api-impl/com/android/internal/R.java"
APK = RES / "framework-res.apk"
FIELD = re.compile(r"(\bpublic static final int (\w+)\s*=\s*)(0x[0-9a-f]+)(;)")


def color_block(path):
    text = path.read_text()
    start = text.index("public static final class color {")
    end = text.index("\n\t}", start)
    return text, start, end


def color_fields(path):
    text, start, end = color_block(path)
    return {m[2]: int(m[3], 16) for m in FIELD.finditer(text[start:end])}


def public_colors():
    root = ET.parse(RES / "res/values/public-final.xml")
    return {p.get("name"): int(p.get("id"), 16)
            for p in root.iter("public") if p.get("type") == "color"}


def table(aapt, apk):
    output = subprocess.check_output([aapt, "dump", "resources", str(apk)], text=True)
    return {name: (int(identifier, 16), int(flags, 16))
            for identifier, name, flags in re.findall(
                r"spec resource (0x[0-9a-f]+) ([^:]+:[^: ]+): flags=(0x[0-9a-f]+)", output)}


def color_table(all_resources):
    return {name.split("/", 1)[1]: value[0] for name, value in all_resources.items()
            if name.startswith("android:color/")}


def verify(aapt):
    resources = table(aapt, APK)
    colors = color_table(resources)
    public = public_colors()
    assert colors, "failed to read framework resource table"
    assert all(colors.get(n) == i for n, i in public.items()), "public ID mismatch"
    assert all(resources["android:color/" + n][1] & 0x40000000 for n in public), "non-public flags"
    assert color_fields(PUBLIC) == public, "public R.color differs from XML"
    assert color_fields(PRIVATE) == colors, "internal R.color differs from compiled table"
    print("Framework color contracts: %d public, %d total, all IDs synchronized"
          % (len(public), len(colors)))


def regenerate(aapt):
    old = table(aapt, APK)
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        candidate = tmp / "framework-res.apk"
        subprocess.run([aapt, "package", "-x", "-f", "--custom-package", "com.android.internal",
                        "-S", str(RES / "res"), "-A", str(RES / "assets"),
                        "-M", str(RES / "AndroidManifest.xml"), "-F", str(candidate)], check=True)
        new = table(aapt, candidate)
        assert old.keys() == new.keys(), "resource names added/removed; review separately"
        assert all(old[n][0] == new[n][0] for n in old if not n.startswith("android:color/")), \
            "non-color ID changed"
        assert all(old[n][0] == new[n][0] for n in old if old[n][1] & 0x40000000), \
            "previously-public resource ID changed"
        assert all(new["android:color/" + n][0] == i for n, i in public_colors().items())
        colors = color_table(new)
        text, start, end = color_block(PRIVATE)
        assert color_fields(PRIVATE).keys() == colors.keys()
        block = FIELD.sub(lambda m: m[1] + "0x%08x" % colors[m[2]] + m[4], text[start:end])
        PRIVATE.write_text(text[:start] + block + text[end:])
        text, start, end = color_block(PUBLIC)
        fields = color_fields(PUBLIC)
        public = public_colors()
        assert all(public.get(n) == i for n, i in fields.items()), "old public R field changed"
        addition = "".join("\n\t\tpublic static final int %s = 0x%08x;" % (n, i)
                           for n, i in sorted(public.items(), key=lambda item: item[1])
                           if n not in fields)
        PUBLIC.write_text(text[:end] + addition + text[end:])
        APK.write_bytes(candidate.read_bytes())
    changed = sum(old[n][0] != new[n][0] for n in old)
    print("Resource ID changes: %d, all previously-private colors" % changed)
    verify(aapt)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--aapt", default="aapt")
    parser.add_argument("--regenerate", action="store_true")
    args = parser.parse_args()
    (regenerate if args.regenerate else verify)(args.aapt)
