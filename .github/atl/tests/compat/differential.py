#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Collect comparable store startup and one non-account interaction in disposable CI."""
import argparse
import atexit
import select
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
import xml.etree.ElementTree as ET

API = 35
CASES = {
    'com.aurora.store_76.apk': ('com.aurora.store', 'Next',
        'fd9c75d90d0f4a7c132b9b4a5a2cf1992a45e03b8d8ff988b7dcfbc0db2c4d11'),
    'com.looker.droidify_790.apk': ('com.looker.droidify', 'Updates',
        'fb9a3df69ec91ca05890778c5b9dadf0f35198d781732416e37cd9a4308030a7'),
    'atl-probe.apk': ('org.oniirainbow.atlprobe', 'Check', None),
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


def parse_portable(raw):
    checks = {}
    for line in raw.splitlines():
        match = re.search(r'ATLPORTABLE[^:]*:\s*([a-z_]+) (PASS|FAIL|SKIP|INFO) (.*)', line)
        if not match:
            continue
        key, status, detail = match.groups()
        if key not in {'environment', 'parcel', 'typed_parcelable', 'job_namespaces', 'package_info_flags', 'periodic_flex', 'menu_group_divider', 'system_color_ids', 'window_gravity', 'ui_context', 'accessibility_action', 'button_style', 'color_long', 'webview_loader', 'back_view_dispatcher', 'back_view_detail', 'back_registered', 'back_overlay', 'back_default', 'private_file', 'render_node_public', 'resume',
                       'layout', 'input', 'clipboard'}:
            continue
        checks[key] = {'status': status, 'detail': detail[:250]}
    return checks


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


def android_ui(adb):
    path = '/sdcard/atl-differential-ui.xml'
    try:
        run(adb + ['shell', 'uiautomator', 'dump', path], timeout=30)
        return text(adb + ['exec-out', 'cat', path])
    finally:
        run(adb + ['shell', 'rm', '-f', path], check=False)


def reference_anr(xml, ocr):
    """A system ANR modal is a reference-environment blocker, not app acceptance."""
    if xml:
        try:
            root = ET.fromstring(xml)
            for node in root.iter('node'):
                if node.get('package') in {'android', 'com.android.systemui'}:
                    value = node.get('text', '').replace('’', "'").casefold()
                    if "isn't responding" in value or "not responding" in value:
                        return True
        except ET.ParseError:
            pass
    words = ' '.join(row.get('text', '') for row in csv.DictReader(io.StringIO(ocr), delimiter='\t'))
    words = words.replace('’', "'").casefold()
    return ("isn't responding" in words or "not responding" in words) and "close app" in words and "wait" in words


def parse_android_label(xml, label, packages):
    """Find one enabled visible accessibility node in the intended package."""
    def normalize(value):
        return value.replace('’', "'").strip().casefold()
    matches = set()
    try:
        root = ET.fromstring(xml)
    except ET.ParseError:
        return None
    for node in root.iter('node'):
        if node.get('package') not in packages or node.get('enabled') != 'true':
            continue
        if normalize(node.get('text', '')) != normalize(label) and normalize(node.get('content-desc', '')) != normalize(label):
            continue
        bounds = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', node.get('bounds', ''))
        if bounds:
            x, y, r, b = map(int, bounds.groups())
            if r > x and b > y:
                matches.add(((x + r) // 2, (y + b) // 2))
    return next(iter(matches)) if len(matches) == 1 else None


def locate_next_crop(path, label, temp):
    """The pinned Aurora onboarding has a bottom-right Next control.
    The earlier 25 s captures demonstrated that full-screen OCR misses the
    small label; search its region enlarged, but click only the recognized word.
    """
    from PIL import Image
    with Image.open(path) as image:
        w, h = image.size
        bounds = (int(w * .79), int(h * .93), int(w * .94), int(h * .975))
        crop = image.convert('L').crop(bounds)
        scale = 5
        target = temp / 'next-crop.png'
        crop.resize((crop.width * scale, crop.height * scale)).save(target)
    point = parse_ocr(text(['tesseract', str(target), 'stdout', '--psm', '11', 'tsv']), label)
    if point is None:
        return None
    return (bounds[0] + point[0] // scale, bounds[1] + point[1] // scale)


_virtual_pointer = None


def stop_atl_pointer():
    global _virtual_pointer
    if _virtual_pointer is not None:
        _virtual_pointer.stdin.close()
        try:
            _virtual_pointer.wait(timeout=5)
        except subprocess.TimeoutExpired:
            _virtual_pointer.kill()
            _virtual_pointer.wait()
        _virtual_pointer = None


def pointer_response(process):
    if not select.select([process.stdout], [], [], 10)[0]:
        raise RuntimeError('virtual pointer response timed out')
    return process.stdout.readline().strip()


def start_atl_pointer(env):
    global _virtual_pointer
    executable = env.get('ATL_TEST_POINTER')
    if not executable or not env.get('SWAYSOCK') or env.get('GITHUB_ACTIONS') != 'true':
        raise RuntimeError('isolated test pointer is required')
    _virtual_pointer = subprocess.Popen([executable], env=dict(env, ATL_TEST_VIRTUAL_POINTER='1'),
                                        stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
    atexit.register(stop_atl_pointer)
    if pointer_response(_virtual_pointer) != 'READY':
        raise RuntimeError('headless virtual pointer did not initialize')


def atl_click(point, env):
    if _virtual_pointer is None:
        raise RuntimeError('test virtual pointer is not running')
    # The isolated compositor has exactly one fixed 1280x800 headless output.
    _virtual_pointer.stdin.write(f'{point[0]} {point[1]} 1280 800\n')
    _virtual_pointer.stdin.flush()
    if pointer_response(_virtual_pointer) != 'CLICK_SENT':
        raise RuntimeError('virtual pointer failed to send button events')


def atl_window(pid, env):
    tree = json.loads(text(['swaymsg', '-t', 'get_tree', '-r'], env=env))
    def visit(node):
        return (node.get('pid') == pid and node.get('focused', False)) or any(
            visit(child) for child in node.get('nodes', []) + node.get('floating_nodes', []))
    return visit(tree)


def android_foreground(raw, package):
    """The process may survive or restart in the background after a crash."""
    return any(re.search(r"(?<![\w.])" + re.escape(package) + r"/", row)
               for row in raw.splitlines() if "mCurrentFocus=" in row)


def android_window(adb, package):
    return android_foreground(text(adb + ['shell', 'dumpsys', 'window'], check=False), package)


def android_pid(adb, package):
    return text(adb + ['shell', 'pidof', package], check=False).strip().split()


def capture_case(mode, adb, env, fixtures, out, fixture):
    name = fixture['file']
    package, action, digest = CASES[name]
    apk = fixtures / name
    actual_digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    if (digest is not None and actual_digest != digest) or fixture.get('package') != package:
        raise RuntimeError('fixture digest or manifest package mismatch')
    portable = name == 'atl-probe.apk'
    if fixture.get('abis') and 'x86_64' not in fixture['abis']:
        raise RuntimeError('fixture does not support x86_64')
    activity = 'org.oniirainbow.atlprobe.ProbePortableActivity' if portable else fixture.get('activity')
    if not activity or not re.fullmatch(r'[\w.$]+', activity):
        raise RuntimeError('invalid manifest activity')
    result = dict(file=name, package=package, sha256=actual_digest, abi='x86_64', api=API,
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

            ui = None
            if mode == 'android':
                try:
                    ui = android_ui(adb)
                    permission = parse_android_label(ui, "Don't allow", {
                        'com.android.permissioncontroller', 'com.google.android.permissioncontroller'})
                    if permission is not None and "notification" in ui.casefold():
                        capture(out / (package + '-permission.png'), mode, adb, local_env)
                        # Denial is the chosen synthetic-profile policy, not consent to a real account.
                        run(adb + ['shell', 'input', 'tap', str(permission[0]), str(permission[1])])
                        result['notification_permission'] = 'declined in synthetic profile'
                        time.sleep(12)
                        ui = android_ui(adb)
                except (RuntimeError, OSError, subprocess.SubprocessError):
                    ui = None
            before = out / (package + '-before.png')
            result['before_size'], ocr = capture(before, mode, adb, local_env)
            if mode == 'android' and reference_anr(ui, ocr):
                result['reference_system_overlay'] = True
                raise RuntimeError('reference system ANR obscures app interaction')
            if mode == 'android':
                result['window_observed'] = android_window(adb, package)
                if not result['window_observed']:
                    raise RuntimeError('reference app does not own the focused window')
            else:
                result['window_observed'] = True
            point = parse_android_label(ui, action, {package}) if ui else None
            if point is not None:
                result['input_method'] = 'Android accessibility hierarchy'
            else:
                point = parse_ocr(ocr, action)
                if point is not None:
                    result['input_method'] = 'full image OCR'
                elif package == 'com.aurora.store':
                    point = locate_next_crop(before, action, temp)
                    if point is not None:
                        result['input_method'] = 'enlarged Next region OCR'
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
                if mode == 'android':
                    result['window_after_input'] = android_window(adb, package)
                else:
                    result['window_after_input'] = atl_window(p.pid, local_env)
                if not result['window_after_input']:
                    result['error'] = 'app no longer owns the focused window after input'
                from PIL import Image, ImageChops
                with Image.open(before) as a, Image.open(after) as b:
                    result['changed_pixels'] = (a.size != b.size or
                        ImageChops.difference(a.convert('RGB'), b.convert('RGB')).getbbox() is not None)
            if portable and (android_window(adb, package) if mode == 'android' else atl_window(p.pid, local_env)):
                # The probe registers known overlay/default callbacks. Exercise the actual
                # Android committed Back key or native ATL titlebar Back button, twice.
                # ATL's compositor resolution and titlebar location are fixed for this fixture.
                for _ in range(2):
                    if mode == 'android':
                        run(adb + ['shell', 'input', 'keyevent', 'KEYCODE_BACK'])
                    else:
                        atl_click((24, 23), local_env)
                    time.sleep(2)
                result['back_input_sent'] = True
                capture(out / (package + '-back.png'), mode, adb, local_env)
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
            if mode == 'android' and re.search(r'FATAL EXCEPTION|Fatal signal', raw):
                result['process_crash_observed'] = True
                result.setdefault('error', 'Android reference app process crash observed')
            if portable:
                checks = parse_portable(raw)
                result['portable_checks'] = checks
                environment = checks.get('environment', {}).get('detail', '')
                if not ('SDK_INT=35' in environment and 'ABI=x86_64' in environment):
                    result['error'] = 'portable probe did not report the requested API/ABI'
                if not {'parcel', 'typed_parcelable', 'job_namespaces', 'package_info_flags', 'periodic_flex', 'menu_group_divider', 'system_color_ids', 'window_gravity', 'ui_context', 'accessibility_action', 'button_style', 'color_long', 'webview_loader', 'back_view_dispatcher', 'back_registered', 'private_file', 'render_node_public', 'resume', 'layout'} <= checks.keys():
                    result['error'] = 'portable probe did not report all startup checks'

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
    if args.mode == 'atl':
        start_atl_pointer(os.environ)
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
