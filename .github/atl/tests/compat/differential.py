#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Collect comparable store startup and one non-account interaction in disposable CI."""
import argparse
import csv
import hashlib
import io
import json
import os
from pathlib import Path
import re
import signal
import subprocess
import tempfile
import time

API = 35
CASES = {
    'com.aurora.store_76.apk': ('com.aurora.store', 'Next',
        'fd9c75d90d0f4a7c132b9b4a5a2cf1992a45e03b8d8ff988b7dcfbc0db2c4d11'),
    'com.looker.droidify_790.apk': ('com.looker.droidify', 'Updates',
        'fb9a3df69ec91ca05890778c5b9dadf0f35198d781732416e37cd9a4308030a7'),
}


def run(args, *, timeout=30, check=True, env=None):
    return subprocess.run(args, capture_output=True, check=check, timeout=timeout, env=env)


def text(args, **kwargs):
    return run(args, **kwargs).stdout.decode('utf-8', errors='replace')


def parse_ocr(tsv, label):
    """Do not click an ambiguous or low-confidence OCR match."""
    matches = []
    for row in csv.DictReader(io.StringIO(tsv), delimiter='\t'):
        if row.get('text', '').strip().casefold() != label.casefold():
            continue
        try:
            x, y, w, h = (int(row[k]) for k in ('left', 'top', 'width', 'height'))
            confidence = float(row['conf'])
        except (KeyError, TypeError, ValueError):
            continue
        if confidence >= 55 and x >= 0 and y >= 0 and w > 0 and h > 0:
            matches.append((x + w // 2, y + h // 2))
    return matches[0] if len(matches) == 1 else None


def redact_trace(raw):
    """Retain bounded failure/stack evidence, strip URLs, identity and token-like values."""
    lines = []
    for line in raw.splitlines():
        if not re.search(r'Exception|Caused by:|FATAL|Fatal signal|NoSuchMethod|NoClassDef|UnsatisfiedLink|not implemented|\bat\s+[\w.$]+\(|backtrace:|\#\d\d\s+pc\s+', line, re.I):
            continue
        line = re.sub(r'https?://\S+|[\w.+-]+@[\w.-]+\.[A-Za-z]{2,}', '<redacted>', line)
        line = re.sub(r'(?i)(authorization|cookie|bearer|password|access[_ -]?token|refresh[_ -]?token|api[_ -]?key)\s*[:=]?\s*\S+', r'\1=<redacted>', line)
        line = re.sub(r'(?<![\w.])[A-Za-z0-9_-]{32,}(?![\w.])', '<redacted>', line)
        lines.append(line[:500])
        if len(lines) >= 250:
            break
    return '\n'.join(lines) + ('\n' if lines else '')


def capture(path, mode, adb, env):
    if mode == 'android':
        path.write_bytes(run(adb + ['exec-out', 'screencap', '-p']).stdout)
    else:
        run(['grim', str(path)], env=env)
    from PIL import Image
    with Image.open(path) as img:
        img.load()
        size = img.size
        colours = img.convert('RGB').getcolors(maxcolors=2)
        if colours is not None and len(colours) <= 1:
            raise RuntimeError('blank capture')
    tsv = text(['tesseract', str(path), 'stdout', '--psm', '11', 'tsv'])
    return size, tsv


def atl_click(point, env):
    for command in (f'seat - cursor set {point[0]} {point[1]}',
                    'seat - cursor press button1', 'seat - cursor release button1'):
        response = json.loads(text(['swaymsg', '-r', command], env=env))
        if not response or any(not item.get('success') for item in response):
            raise RuntimeError('compositor rejected pointer command')


def atl_window(pid, env):
    tree = json.loads(text(['swaymsg', '-t', 'get_tree', '-r'], env=env))
    def visit(node):
        return (node.get('pid') == pid and node.get('focused', False)) or any(
            visit(child) for child in node.get('nodes', []) + node.get('floating_nodes', []))
    return visit(tree)


def android_pid(adb, package):
    return text(adb + ['shell', 'pidof', package], check=False).strip().split()


def capture_case(mode, adb, env, fixtures, out, fixture):
    name = fixture['file']
    package, action, digest = CASES[name]
    apk = fixtures / name
    if hashlib.sha256(apk.read_bytes()).hexdigest() != digest or fixture.get('package') != package:
        raise RuntimeError('fixture digest or manifest package mismatch')
    if fixture.get('abis') and 'x86_64' not in fixture['abis']:
        raise RuntimeError('fixture does not support x86_64')
    activity = fixture.get('activity')
    if not activity or not re.fullmatch(r'[\w.$]+', activity):
        raise RuntimeError('invalid manifest activity')
    result = dict(file=name, package=package, sha256=digest, abi='x86_64', api=API,
                  mode=mode, activity=activity, action=action, input='not attempted')
    p = None
    with tempfile.TemporaryDirectory(prefix='atl-differential-') as temp:
        temp = Path(temp)
        local_env = dict(env, ANDROID_APP_DATA_DIR=str(temp / 'data') + '/')
        (temp / 'data').mkdir()
        trace = temp / 'trace.log'
        pids = []
        try:
            if mode == 'android':
                run(adb + ['install', str(apk)], timeout=120)
                run(adb + ['shell', 'pm', 'clear', package])
                run(adb + ['logcat', '-c'])
                started = text(adb + ['shell', 'am', 'start', '-W', '-n', package + '/' + activity])
                if 'Error' in started or 'Status: ok' not in started:
                    raise RuntimeError('Android activity launch failed')
                pids = android_pid(adb, package)
            else:
                with trace.open('wb') as log:
                    p = subprocess.Popen(['android-translation-layer', str(apk), '-l',
                                          activity.replace('.', '/'), '--sdk-int', str(API)],
                                         env=local_env, stdout=log, stderr=subprocess.STDOUT,
                                         start_new_session=True)
            time.sleep(25)
            if mode == 'android':
                pids = pids or android_pid(adb, package)
                if not android_pid(adb, package):
                    raise RuntimeError('Android process exited before initial capture')
            elif p.poll() is not None:
                raise RuntimeError('ATL process exited before initial capture')
            elif not atl_window(p.pid, local_env):
                raise RuntimeError('ATL app does not own the focused window')

            before = out / (package + '-before.png')
            result['before_size'], ocr = capture(before, mode, adb, local_env)
            point = parse_ocr(ocr, action)
            if point is None:
                result['input'] = 'label absent or ambiguous; not clicked'
            else:
                if mode == 'android':
                    run(adb + ['shell', 'input', 'tap', str(point[0]), str(point[1])])
                else:
                    atl_click(point, local_env)
                result['input'] = 'input sent (not proof of successful navigation)'
                result['input_point'] = point
                time.sleep(8)
                after = out / (package + '-after.png')
                result['after_size'], after_ocr = capture(after, mode, adb, local_env)
                result['action_label_after'] = parse_ocr(after_ocr, action) is not None
                from PIL import Image, ImageChops
                with Image.open(before) as a, Image.open(after) as b:
                    result['changed_pixels'] = (a.size != b.size or
                        ImageChops.difference(a.convert('RGB'), b.convert('RGB')).getbbox() is not None)
            result['alive'] = bool(android_pid(adb, package)) if mode == 'android' else p.poll() is None
        except (RuntimeError, OSError, ValueError, subprocess.SubprocessError) as exc:
            result['error'] = type(exc).__name__ + ': ' + str(exc)[:250]
        finally:
            if mode == 'android':
                if pids and pids[0].isdigit():
                    raw = text(adb + ['logcat', '-d', '--pid=' + pids[0]], check=False, timeout=30)
                else:
                    raw = text(adb + ['logcat', '-d', '-b', 'crash'], check=False, timeout=30)
                run(adb + ['uninstall', package], check=False)
            else:
                if p is not None and p.poll() is None:
                    os.killpg(p.pid, signal.SIGTERM)
                    try:
                        p.wait(5)
                    except subprocess.TimeoutExpired:
                        os.killpg(p.pid, signal.SIGKILL)
                        p.wait(5)
                raw = trace.read_bytes().decode('utf-8', errors='replace') if trace.exists() else ''
            (out / (package + '-trace.txt')).write_text(redact_trace(raw))
    return result


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--mode', choices=('android', 'atl'), required=True)
    ap.add_argument('--fixtures', type=Path, required=True)
    ap.add_argument('--out', type=Path, required=True)
    ap.add_argument('--serial')
    args = ap.parse_args()
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        ap.error('intended only for isolated GitHub Actions CI')
    if args.mode == 'android' and not re.fullmatch(r'emulator-\d+', args.serial or ''):
        ap.error('Android capture requires an explicit disposable emulator serial')
    if args.mode == 'atl' and not os.environ.get('SWAYSOCK'):
        ap.error('ATL capture requires the compatibility test headless compositor')
    adb = ['adb', '-s', args.serial] if args.serial else []
    if args.mode == 'android':
        if text(adb + ['shell', 'getprop', 'ro.build.version.sdk']).strip() != str(API):
            ap.error('unexpected emulator API level')
        if text(adb + ['shell', 'getprop', 'ro.product.cpu.abi']).strip() != 'x86_64':
            ap.error('unexpected emulator ABI')
    args.out.mkdir(parents=True, exist_ok=True)
    fixtures = {f['file']: f for f in json.loads((args.fixtures / 'fixtures.json').read_text())}
    results = []
    for name in CASES:
        try:
            results.append(capture_case(args.mode, adb, os.environ, args.fixtures, args.out, fixtures[name]))
        except (KeyError, RuntimeError, OSError, ValueError, subprocess.SubprocessError) as exc:
            results.append(dict(file=name, error=type(exc).__name__ + ': ' + str(exc)[:250]))
    (args.out / 'results.json').write_text(json.dumps(results, indent=2))
    print(json.dumps(results, indent=2))
    # Capture failure is actionable; a successful capture is still not a visual acceptance result.
    return int(any('error' in item or not item.get('alive') for item in results))


if __name__ == '__main__':
    raise SystemExit(main())
