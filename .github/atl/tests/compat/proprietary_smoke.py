#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Opt-in local-use smoke for one first-party proprietary APK in ephemeral CI.
Only the generic metrics JSON is retained. No app binaries, screenshots,
accessibility text, app logs, or proprietary source/bytecode are published.
"""
import argparse
from collections import Counter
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
import urllib.request

from differential import API, android_pid, android_ui, atl_click, atl_window, capture, parse_android_label, run, text, start_atl_pointer

PACKAGE = 'md.obsidian'
APK_URL = 'https://github.com/obsidianmd/obsidian-releases/releases/download/v1.16.2/Obsidian-1.16.2.apk'
APK_SHA256 = 'aaf65feb8b1b2dc0f7766c24b9e8490a8e45acb654be3b4943b34f83314b534c'
APK_MAX_BYTES = 32 * 1024 * 1024
LOCAL_ACTIONS = ('Create new vault', 'Create a vault', 'Create vault')


def download(path):
    digest = hashlib.sha256()
    total = 0
    with urllib.request.urlopen(APK_URL, timeout=30) as src, path.open('wb') as out:
        while True:
            chunk = src.read(128 * 1024)
            if not chunk:
                break
            total += len(chunk)
            if total > APK_MAX_BYTES:
                raise RuntimeError('download-size')
            digest.update(chunk)
            out.write(chunk)
    if digest.hexdigest() != APK_SHA256:
        raise RuntimeError('download-digest')


def classify(raw):
    """Retain only generic failure category counts, never original log lines."""
    groups = {
        'missing_class': r'NoClassDefFoundError|ClassNotFoundException',
        'missing_method': r'NoSuchMethodError|NoSuchMethodException',
        'link_error': r'UnsatisfiedLinkError|dlopen.*failed',
        'unsupported_operation': r'UnsupportedOperationException|not implemented',
        'webview_error': r'WebView.*(?:exception|failed|error)|WebViewFactory',
        'native_crash': r'Fatal signal|backtrace:',
        'java_exception': r'FATAL EXCEPTION|ExceptionInInitializerError',
    }
    return dict(Counter({key: sum(bool(re.search(pattern, row, re.I)) for row in raw.splitlines())
                         for key, pattern in groups.items()}))


def platform_symbols(raw):
    """Extract bounded platform class/method identifiers, not app symbols or signatures."""
    result = set()
    for pattern in (
        r"No (?:static|virtual|direct|interface) method ([\w$<>]+)\([^\n]*? in class L((?:android|java|javax)/[\w/$]+);",
        r"No (?:static |instance )?field ([\w$]+) of type [^\n]*? in class L((?:android|java|javax)/[\w/$]+);",
        r"Failed resolution of: L((?:android|java|javax)/[\w/$]+);",
    ):
        for match in re.finditer(pattern, raw):
            groups = match.groups()
            if len(groups) == 2:
                method, owner = groups
                result.add(owner.replace('/', '.') + '#' + method)
            else:
                result.add(groups[0].replace('/', '.'))
    return sorted(result)[:30]



def platform_crash(raw):
    """Keep only bounded ATL-owned frame names and platform exception classes.

    Never persist paths, addresses, exception messages, application frames,
    proprietary library names, or raw trace lines.
    """
    signals = sorted(set(re.findall(r'Fatal signal (\d{1,2}) \(SIG[A-Z]+\)', raw)))
    # Restrict the exception namespace and shape; no message or object data.
    pending = set()
    for operation, exception in re.findall(
            r'JNI ([A-Za-z][A-Za-z0-9]{0,40}) called with pending exception '
            r'((?:android|java|javax)\.[\w.$]+(?:Exception|Error))\b', raw):
        pending.add(operation + ':' + exception)
    frames = []
    module_pattern = (
        r'^\s*native:\s+#\d+\s+pc\s+[0-9a-fA-F]+\s+'
        r'/usr/lib(?:64)?/onii-atl/'
        r'(?:lib/java/dex/android_translation_layer/natives/(libtranslation_layer_main\.so)'
        r'|lib/art/(libart\.so|libbase\.so)'
        r'|bin/(android-translation-layer))'
        r'(?:\s+\(offset [0-9a-f]+\))?\s+'
        r'\(([A-Za-z_][A-Za-z0-9_]{0,150})(?:\+\d+)?\)\s*$'
    )
    for match in re.finditer(module_pattern, raw, re.M):
        translation, runtime, executable, symbol = match.groups()
        entry = (translation or runtime or executable) + ':' + symbol
        if entry not in frames:
            frames.append(entry)
        if len(frames) == 20:
            break
    return {'signals': signals, 'pending_platform_exceptions': sorted(pending)[:10],
            'owned_native_frames': frames}

def launch_component(raw):
    """Accept only one matching package component from package-manager output."""
    matches = set(re.findall(r'^(' + re.escape(PACKAGE) + r'/[A-Za-z0-9_.$]+)$', raw, re.M))
    return next(iter(matches)) if len(matches) == 1 else None


def launch_status(raw):
    match = re.search(r'^Status:\s*(ok|timeout|error)\s*$', raw, re.M | re.I)
    if match:
        return match.group(1).lower()
    return 'error' if re.search(r'^Error', raw, re.M) else 'unreported'


def phrase_point(tsv, phrase):
    """Locate a unique recognized consecutive phrase, not arbitrary coordinates."""
    lines = {}
    for row in csv.DictReader(io.StringIO(tsv), delimiter='\t'):
        if not row.get('text', '').strip():
            continue
        try:
            x, y, w, h = (int(row[k]) for k in ('left', 'top', 'width', 'height'))
            confidence = float(row['conf'])
        except (KeyError, TypeError, ValueError):
            continue
        if confidence < 55 or x < 0 or y < 0 or w <= 0 or h <= 0:
            continue
        key = tuple(row.get(k) for k in ('page_num', 'block_num', 'par_num', 'line_num'))
        lines.setdefault(key, []).append((row['text'].casefold(), x, y, w, h))
    matches = set()
    wanted = phrase.casefold().split()
    for words in lines.values():
        for i in range(len(words) - len(wanted) + 1):
            selected = words[i:i + len(wanted)]
            if [word[0] for word in selected] != wanted:
                continue
            left = min(w[1] for w in selected)
            top = min(w[2] for w in selected)
            right = max(w[1] + w[3] for w in selected)
            bottom = max(w[2] + w[4] for w in selected)
            matches.add(((left + right) // 2, (top + bottom) // 2))
    return next(iter(matches)) if len(matches) == 1 else None


def local_action(ocr, adb, mode):
    xml = None
    if mode == 'android':
        try:
            xml = android_ui(adb)
        except (OSError, subprocess.SubprocessError):
            pass
    matches = set()
    for phrase in LOCAL_ACTIONS:
        point = parse_android_label(xml, phrase, {PACKAGE}) if xml else None
        if point is None:
            point = phrase_point(ocr, phrase)
        if point is not None:
            matches.add(point)
    return next(iter(matches)) if len(matches) == 1 else None


def signed_android_apk(apk):
    sdk = Path(os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or '/nonexistent')
    tools = sorted(sdk.glob('build-tools/*/apksigner'), key=lambda p: p.parent.name)
    if not tools:
        return False
    tool = tools[-1]
    result = run([str(tool), 'verify', str(apk)], check=False, timeout=60)
    if result.returncode != 0:
        return False
    # Only public package manifest metadata; do not analyze APK bytecode.
    badging = text([str(tool.with_name('aapt2')), 'dump', 'badging', str(apk)], timeout=60)
    manifest = re.search(r"^package: name='([^']+)'", badging, re.M)
    return manifest is not None and manifest.group(1) == PACKAGE


def smoke(mode, serial):
    metrics = dict(app=PACKAGE, version='1.16.2', sha256=APK_SHA256, mode=mode, api=API,
                   abi='x86_64', binary_verified=False, local_control_recognized=False, input_sent=False)
    adb = ['adb', '-s', serial] if serial else []
    stage = 'download'
    raw = ''
    with tempfile.TemporaryDirectory(prefix='atl-proprietary-') as directory:
        temp = Path(directory)
        apk = temp / 'app.apk'
        log = temp / 'atl.log'
        p = None
        pid = []
        installed = False
        env = dict(os.environ, ANDROID_APP_DATA_DIR=str(temp / 'data') + '/', ATL_VALIDATE_CERTS='1')
        (temp / 'data').mkdir()
        try:
            download(apk)
            metrics['binary_verified'] = True
            if mode == 'android':
                stage = 'signature'
                metrics['signature_verified'] = signed_android_apk(apk)
                if not metrics['signature_verified']:
                    raise RuntimeError('signature validation')
                stage = 'install'
                run(adb + ['install', str(apk)], timeout=120)
                installed = True
                run(adb + ['shell', 'pm', 'clear', PACKAGE])
                run(adb + ['logcat', '-c'])
                # Local launcher only; no service navigation or account action.
                stage = 'resolve_launcher'
                resolved = text(adb + ['shell', 'cmd', 'package', 'resolve-activity',
                                       '--brief', '-a', 'android.intent.action.MAIN',
                                       '-c', 'android.intent.category.LAUNCHER', '-p', PACKAGE],
                                check=False)
                component = launch_component(resolved)
                metrics['launcher_resolved'] = component is not None
                if component is None:
                    raise RuntimeError('launcher not resolved')
                stage = 'launch'
                try:
                    launched = text(adb + ['shell', 'am', 'start', '-W', '-n', component],
                                    check=False, timeout=90)
                    metrics['launch_status'] = launch_status(launched)
                except subprocess.TimeoutExpired:
                    metrics['launch_status'] = 'timeout'
                pid = android_pid(adb, PACKAGE)
            else:
                metrics['signature_validation_requested'] = True
                stage = 'launch'
                with log.open('wb') as stream:
                    p = subprocess.Popen(['android-translation-layer', str(apk), '--sdk-int', str(API)],
                                         env=env, stdout=stream, stderr=subprocess.STDOUT,
                                         start_new_session=True)
            time.sleep(25)
            if mode == 'android':
                metrics['alive'] = bool(android_pid(adb, PACKAGE))
                state = text(adb + ['shell', 'dumpsys', 'window'], check=False)
                focused = metrics['alive'] and any(PACKAGE in line for line in state.splitlines()
                    if 'mCurrentFocus=' in line or 'mFocusedApp=' in line)
            else:
                metrics['alive'] = p.poll() is None
                focused = metrics['alive'] and atl_window(p.pid, env)
            metrics['window_observed'] = focused
            if not focused:
                raise RuntimeError('app not visible')
            stage = 'capture'
            before = temp / 'before.png'
            dimensions, ocr = capture(before, mode, adb, env)
            metrics['nonblank'] = True
            metrics['dimensions'] = dimensions
            point = local_action(ocr, adb, mode)
            metrics['local_control_recognized'] = point is not None
            if point is not None:
                stage = 'local_input'
                if mode == 'android':
                    run(adb + ['shell', 'input', 'tap', str(point[0]), str(point[1])])
                else:
                    atl_click(point, env)
                metrics['input_sent'] = True
                time.sleep(5)
                after = temp / 'after.png'
                capture(after, mode, adb, env)
                from PIL import Image, ImageChops
                with Image.open(before) as a, Image.open(after) as b:
                    metrics['changed_pixels'] = a.size != b.size or ImageChops.difference(
                        a.convert('RGB'), b.convert('RGB')).getbbox() is not None
            metrics['alive_after_input'] = bool(android_pid(adb, PACKAGE)) if mode == 'android' else p.poll() is None
            stage = 'done'
        except (RuntimeError, OSError, ValueError, subprocess.SubprocessError):
            # Deliberately do not include exception messages, which can expose app data.
            metrics['failed_stage'] = stage
        finally:
            if mode == 'android':
                if pid and pid[0].isdigit():
                    raw = text(adb + ['logcat', '-d', '--pid=' + pid[0]], check=False, timeout=30)
                elif installed:
                    raw = text(adb + ['logcat', '-d', '-b', 'crash'], check=False, timeout=30)
                if installed:
                    run(adb + ['uninstall', PACKAGE], check=False)
            else:
                if p is not None and p.poll() is None:
                    os.killpg(p.pid, signal.SIGTERM)
                    try:
                        p.wait(5)
                    except subprocess.TimeoutExpired:
                        os.killpg(p.pid, signal.SIGKILL)
                        p.wait(5)
                if log.exists():
                    raw = log.read_text(errors='replace')
            metrics['failure_categories'] = classify(raw)
            metrics['missing_platform_symbols'] = platform_symbols(raw)
            if mode == 'atl':
                metrics['platform_crash'] = platform_crash(raw)
    return metrics


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--mode', choices=('android', 'atl'), required=True)
    ap.add_argument('--serial')
    ap.add_argument('--out', type=Path, required=True)
    args = ap.parse_args()
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        ap.error('proprietary smoke is limited to ephemeral hosted CI')
    if args.mode == 'android':
        if not re.fullmatch(r'emulator-\d+', args.serial or ''):
            ap.error('expected explicitly selected disposable emulator')
        adb = ['adb', '-s', args.serial]
        if text(adb + ['shell', 'getprop', 'ro.build.version.sdk']).strip() != str(API):
            ap.error('unexpected API')
        if text(adb + ['shell', 'getprop', 'ro.product.cpu.abi']).strip() != 'x86_64':
            ap.error('unexpected ABI')
    elif not os.environ.get('SWAYSOCK'):
        ap.error('expected isolated native compositor')
    if args.mode == 'atl':
        start_atl_pointer(os.environ)
    metrics = smoke(args.mode, args.serial)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(metrics, indent=2) + '\n')
    print(json.dumps(metrics, indent=2))
    # An app failure is useful differential evidence, not a qualification pass.
    return int(not metrics['binary_verified'])


if __name__ == '__main__':
    raise SystemExit(main())
