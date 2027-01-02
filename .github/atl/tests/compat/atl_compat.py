#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Headless ATL compatibility check (tracker #1007, layer A of #1003).

Runs inside a disposable CI container with the package CI just built installed.
Starts a headless sway, then:
  T1  package lifecycle through the CLI (install, list, uninstall, keep data)
  T2  the atl-probe app, twice (API checks; the second run proves persistence)
  T3  each pinned test app for a fixed time (window mapped, alive, not blank)
  T4  the Android apps window: list, install confirm and app page open and draw
Writes results.json, summary.md, screenshots and logs to the output directory and
exits 1 only when a result is worse than tests/compat/expected-<target>.json.
"""
import argparse
import zipfile
import hashlib
import tempfile
import glob
from pathlib import Path
import json
import os
import platform
import re
import shutil
import signal
import subprocess
import sys
import time

ATL = 'android-translation-layer'
PROBE_PKG = 'org.oniirainbow.atlprobe'
PROBE_ACTIVITY = 'org/oniirainbow/atlprobe/ProbeActivity'
HOST_ABI = {'x86_64': 'x86_64', 'aarch64': 'arm64-v8a'}[platform.machine()]
RANK = {'pass': 0}  # anything else counts as not passing


class Run:
    def __init__(self, out, fixtures_dir, target, expected_path):
        self.out = out
        self.fixtures_dir = fixtures_dir
        self.target = target
        self.expected_path = expected_path
        self.rows = []
        self.data = '/tmp/atl-data'
        self.env = dict(os.environ)
        os.makedirs(f'{out}/screens', exist_ok=True)
        os.makedirs(f'{out}/logs', exist_ok=True)

    def row(self, rid, status, detail='', screen=None):
        self.rows.append({'id': rid, 'status': status, 'detail': detail, 'screen': screen})
        print(f'RESULT {rid} {status} {detail}', flush=True)

    # --- display ---
    def start_sway(self):
        xdg = '/tmp/xdg'
        shutil.rmtree(xdg, ignore_errors=True)
        os.makedirs(xdg, mode=0o700)
        cfg = '/tmp/sway.cfg'
        with open(cfg, 'w') as f:
            f.write('output HEADLESS-1 resolution 1280x800\n'
                    'default_border none\n'
                    'focus_on_window_activation focus\n')
        env = dict(os.environ, XDG_RUNTIME_DIR=xdg, WLR_BACKENDS='headless',
                   WLR_RENDERER='pixman', WLR_LIBINPUT_NO_DEVICES='1')
        self.sway_log = open(f'{self.out}/logs/sway.log', 'w')
        self.sway = subprocess.Popen(['sway', '--unsupported-gpu', '-c', cfg], env=env,
                                     stdout=self.sway_log, stderr=subprocess.STDOUT)
        for _ in range(100):
            sockets = glob.glob(f'{xdg}/wayland-*')
            ipc = glob.glob(f'{xdg}/sway-ipc.*.sock')
            if [s for s in sockets if not s.endswith('.lock')] and ipc:
                break
            if self.sway.poll() is not None:
                raise SystemExit('sway exited; see logs/sway.log')
            time.sleep(0.1)
        else:
            raise SystemExit('sway did not create its sockets')
        wayland = os.path.basename([s for s in sockets if not s.endswith('.lock')][0])
        home = '/tmp/home'
        os.makedirs(home, exist_ok=True)
        os.makedirs(self.data, exist_ok=True)
        self.env.update(XDG_RUNTIME_DIR=xdg, WAYLAND_DISPLAY=wayland, SWAYSOCK=ipc[0],
                        GDK_BACKEND='wayland', LIBGL_ALWAYS_SOFTWARE='1', HOME=home,
                        XDG_DATA_HOME=f'{home}/.local/share', ANDROID_APP_DATA_DIR=self.data + '/')
        self.env.pop('DISPLAY', None)

    def windows(self):
        try:
            tree = json.loads(subprocess.run(['swaymsg', '-t', 'get_tree', '-r'], env=self.env,
                                             capture_output=True, text=True, timeout=10).stdout)
        except Exception:
            return []
        found = []

        def walk(node):
            if node.get('pid') and node.get('type') in ('con', 'floating_con'):
                found.append(node)
            for child in node.get('nodes', []) + node.get('floating_nodes', []):
                walk(child)
        walk(tree)
        return found

    def screenshot(self, name):
        path = f'{self.out}/screens/{name}.png'
        r = subprocess.run(['grim', path], env=self.env, capture_output=True, text=True, timeout=20)
        if r.returncode != 0:
            return None, 'grim failed: ' + r.stderr.strip()[:200]
        try:
            from PIL import Image
            img = Image.open(path).convert('RGB')
            colours = img.getcolors(maxcolors=4)
            if colours is not None and len(colours) <= 1:
                return path, 'single colour'
        except Exception as e:
            return path, f'could not inspect: {e}'
        return path, None

    # --- ATL ---
    def cli(self, args, timeout=120):
        r = subprocess.run([ATL] + args, env=self.env, capture_output=True, text=True, timeout=timeout)
        return r.returncode, r.stdout, r.stderr

    def launch(self, name, apk, activity, seconds, until=None, extra_env=None):
        """Start an app, wait, screenshot, stop it. Returns a dict of what was seen."""
        log_path = f'{self.out}/logs/{name}.log'
        env = dict(self.env, **(extra_env or {}))
        args = [ATL, apk]
        if activity:
            args += ['-l', activity]
        with open(log_path, 'w') as log:
            p = subprocess.Popen(args, env=env, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
            deadline = time.time() + seconds
            reached = False
            while time.time() < deadline and p.poll() is None:
                if until:
                    with open(log_path, errors='replace') as f:
                        if until in f.read():
                            reached = True
                            time.sleep(1.5)  # let the window repaint the last lines
                            break
                time.sleep(0.5)
            alive = p.poll() is None
            wins = [w for w in self.windows() if w.get('pid') == p.pid]
            screen, problem = (self.screenshot(name) if alive else (None, 'process exited'))
            if alive:
                os.killpg(p.pid, signal.SIGTERM)
                try:
                    p.wait(10)
                except subprocess.TimeoutExpired:
                    os.killpg(p.pid, signal.SIGKILL)
                    p.wait()
        with open(log_path, errors='replace') as f:
            text = f.read()
        return {'alive': alive, 'code': p.returncode, 'windows': len(wins), 'app_ids': [w.get('app_id') for w in wins], 'screen': screen,
                'problem': problem, 'reached': reached, 'log': text}

    @staticmethod
    def tail(text, n=3):
        lines = [l for l in text.strip().splitlines() if l.strip()]
        return ' | '.join(lines[-n:])[:300]

    # --- tests ---
    def t1_install(self, fixtures):
        probe = f'{self.fixtures_dir}/atl-probe.apk'
        peer = next(f for f in fixtures if f['file'] == 'AdaptiveIconDemo.apk')
        self.peer = peer['package']
        # Exercise first installs before either the profile base or XDG home exists.
        for mode in ('configured', 'xdg'):
            with tempfile.TemporaryDirectory() as root:
                xdg = f'{root}/session/data'
                env = dict(self.env, HOME=root, XDG_DATA_HOME=xdg)
                env.pop('ATL_DATA_ROOT', None)
                env.pop('ANDROID_APP_DATA_DIR', None)
                base = f'{root}/.local/share/android_translation_layer'
                if mode == 'configured':
                    base = f'{root}/custom/profile/data'
                    env['ANDROID_APP_DATA_DIR'] = base
                result = subprocess.run([ATL, '--install-internal', probe], env=env,
                                        capture_output=True, text=True, timeout=120)
                ok = result.returncode == 0 and os.path.isfile(f'{base}/_installed_apks_/{PROBE_PKG}.apk')
                ok = ok and not os.path.exists(f'{xdg}/android_translation_layer')
                ok = ok and os.path.isdir(f'{base}/{PROBE_PKG}_') and not os.path.exists(f'{base}/atl-probe.apk_')
                self.row(f't1.first_install_{mode}', 'pass' if ok else 'fail',
                         'created missing parents' if ok else self.tail(result.stdout + result.stderr))
        installed = f'{self.data}/_installed_apks_'
        for label, apk, pkg in (('probe', probe, PROBE_PKG), ('peer', f"{self.fixtures_dir}/{peer['file']}", self.peer),
                                ('v2_peer', f'{self.fixtures_dir}/atl-probe-peer.apk', PROBE_PKG + '.peer')):
            code, out, err = self.cli(['--install-internal', apk])
            ok = code == 0 and os.path.isfile(f'{installed}/{pkg}.apk')
            self.row(f't1.install_{label}', 'pass' if ok else 'fail',
                     f'{pkg}.apk present' if ok else f'exit {code}: {self.tail(out + err)}')
            data_ok = os.path.isdir(f'{self.data}/{pkg}_')
            self.row(f't1.data_dir_{label}', 'pass' if data_ok else 'fail',
                     f'{pkg}_/ present' if data_ok else f'no {pkg}_/ ; have: {sorted(os.listdir(self.data)) if os.path.isdir(self.data) else []}')
        code, out, err = self.cli(['--list'])
        try:
            listed = {p['packageName']: p for p in json.loads(out)}
            ok = code == 0 and PROBE_PKG in listed and self.peer in listed
            self.row('t1.list', 'pass' if ok else 'fail',
                     ', '.join(f"{k} ({v.get('label')}, {v.get('versionCode')})" for k, v in listed.items()))
        except Exception as e:
            self.row('t1.list', 'fail', f'exit {code}, not JSON: {e}: {self.tail(out + err)}')

    def seed_grants(self):
        # Format: doc/PackageState.md. RECORD_AUDIO allowed, CAMERA denied twice (no prompt).
        reg = f'{self.data}/_registry_'
        os.makedirs(reg, exist_ok=True)
        with open(f'{reg}/{PROBE_PKG}.grants.json', 'w') as f:
            json.dump({'version': 1, 'grants': {
                'android.permission.RECORD_AUDIO': {'state': 'granted'},
                'android.permission.CAMERA': {'state': 'denied', 'denials': 2},
            }}, f)
        # Per-app device settings (tracker #1019 P12): checked by ProbeSettings.java.
        with open(f'{reg}/{PROBE_PKG}.settings.json', 'w') as f:
            json.dump({'version': 1, 'device': {'type': 'tv', 'model': 'ATL Probe TV', 'manufacturer': 'Onii Rainbow'},
                       'su': True}, f)

    def t2_probe(self):
        apk = f'{self.data}/_installed_apks_/{PROBE_PKG}.apk'
        if not os.path.isfile(apk):
            apk = f'{self.fixtures_dir}/atl-probe.apk'
        self.seed_grants()
        results = {}
        for n in (1, 2):
            seen = self.launch(f'probe-run{n}', apk, PROBE_ACTIVITY, 120, until='ATLPROBE DONE')
            lines = {}
            # Native log output can land on the same line, so match anywhere in it.
            for m in re.finditer(r'ATLPROBE (\S+) (PASS|FAIL|SKIP|INFO) ?([^\n]*)', seen['log']):
                lines[m.group(1)] = (m.group(2), m.group(3).strip())
            print(f'::group::probe run {n}: {len(lines)} checks reported', flush=True)
            for cid, (st, detail) in sorted(lines.items()):
                print(f'  {cid} {st} {detail}'[:300], flush=True)
            if not seen['reached']:
                print(self.tail(seen['log'], 40).replace(' | ', '\n'), flush=True)
            print('::endgroup::', flush=True)
            results[n] = (seen, lines)
        seen1, run1 = results[1]
        seen2, run2 = results[2]
        self.row('t2.probe_finished', 'pass' if seen1['reached'] else 'fail',
                 'all checks ran' if seen1['reached'] else f"no DONE line; alive={seen1['alive']} exit={seen1['code']}: {self.tail(seen1['log'])}",
                 seen1['screen'])
        persist = {'prefs_persist', 'files_persist'}
        for cid in sorted(set(run1) | set(run2)):
            if cid == 'done':
                continue
            status, detail = (run2 if cid in persist else run1).get(cid, ('FAIL', 'missing from this run'))
            self.row(f'probe.{cid}', status.lower(), detail)
        answer = run1.get('permission_callback', ('', ''))[1]
        honoured = 'RECORD_AUDIO=granted' in answer and 'CAMERA=denied' in answer
        self.row('t2.grants_honoured', 'pass' if honoured else 'fail',
                 answer or 'no permission answer')

    def t2_permission_prompt(self):
        """With no saved answers the probe's request must show the prompt (U1 in #1007)."""
        reg = f'{self.data}/_registry_/{PROBE_PKG}.grants.json'
        if os.path.exists(reg):
            os.remove(reg)
        apk = f'{self.data}/_installed_apks_/{PROBE_PKG}.apk'
        log_path = f'{self.out}/logs/permission-prompt.log'
        with open(log_path, 'w') as log:
            p = subprocess.Popen([ATL, apk, '-l', PROBE_ACTIVITY], env=self.env, stdout=log,
                                 stderr=subprocess.STDOUT, start_new_session=True)
            asked = False
            deadline = time.time() + 60
            while time.time() < deadline and p.poll() is None:
                with open(log_path, errors='replace') as f:
                    if 'asking: ' in f.read():
                        asked = True
                        break
                time.sleep(0.5)
            time.sleep(3)
            wins = [w for w in self.windows() if w.get('pid') == p.pid]
            screen, problem = self.screenshot('permission-prompt') if p.poll() is None else (None, 'process exited')
            if p.poll() is None:
                os.killpg(p.pid, signal.SIGTERM)
                try:
                    p.wait(10)
                except subprocess.TimeoutExpired:
                    os.killpg(p.pid, signal.SIGKILL)
        with open(log_path, errors='replace') as f:
            text = f.read()
        titles = [w.get('name') or '' for w in wins]
        ok = asked and len(wins) >= 2 and not problem
        self.row('t2.permission_prompt', 'pass' if ok else 'fail',
                 f"prompt shown; windows: {titles}" if ok else f"asked={asked} windows={titles} problem={problem}: {self.tail(text)}",
                 screen)

    def t1_inspect(self, fixtures):
        """--inspect describes an APK without running it (tracker #1011, screen B)."""
        def inspect(path):
            code, out, err = self.cli(['--inspect', path])
            try:
                return code, json.loads(out), err
            except Exception as e:
                return code, None, f'not JSON: {e}: {self.tail(out + err)}'
        code, info, err = inspect(f'{self.fixtures_dir}/atl-probe.apk')
        ok = (code == 0 and info and info.get('packageName') == PROBE_PKG and info.get('signers')
              and info.get('verdict') == 'reinstall' and info.get('cannotRun') is None and info.get('nativeAbi') == HOST_ABI)
        self.row('t1.inspect', 'pass' if ok else 'fail',
                 f"{info.get('label')} {info.get('versionName')} target {info.get('targetSdk')}, verdict {info.get('verdict')}, "
                 f"{len(info.get('permissions') or [])} permissions" if info else f'exit {code}: {err}')
        foreign = next((f for f in fixtures if f['abis'] and HOST_ABI not in f['abis']), None)
        if foreign:
            code, info, err = inspect(f"{self.fixtures_dir}/{foreign['file']}")
            ok = code == 0 and info and info.get('verdict') == 'cannot-run' and info.get('cannotRun')
            self.row('t1.inspect_cannot_run', 'pass' if ok else 'fail',
                     f"{foreign['file']}: {info.get('cannotRun')}" if info else f'exit {code}: {err}')
        bogus = f'{self.out}/not-an-app.apk'
        with open(bogus, 'w') as f:
            f.write('this is not a zip file\n')
        code, out, err = self.cli(['--inspect', bogus])
        self.row('t1.inspect_rejects_non_apk', 'pass' if code != 0 and not out.strip() else 'fail',
                 f'exit {code}' + (f', stdout: {out[:80]}' if out.strip() else ''))

    def t1_bundle(self):
        """App bundles (tracker #1019, P15): an XAPK is inspected, installed with its split and OBB, run, removed."""
        xapk = f'{self.fixtures_dir}/atl-probe-bundle.xapk'
        pkg = PROBE_PKG + '.bundle'
        if not os.path.isfile(xapk):
            self.row('t1.bundle_fixture', 'fail', 'atl-probe-bundle.xapk not built')
            return
        code, out, err = self.cli(['--inspect', xapk])
        try:
            info = json.loads(out)
        except Exception:
            info = None
        b = (info or {}).get('bundle') or {}
        ok = (code == 0 and info and info.get('packageName') == pkg and b.get('kind') == 'xapk'
              and b.get('splits') == ['config.en.apk'] and b.get('dropped') == ['config.mips64.apk']
              and b.get('obb') == [f'main.1.{pkg}.obb'] and info.get('cannotRun') is None)
        self.row('t1.bundle_inspect', 'pass' if ok else 'fail',
                 f"splits {b.get('splits')}, dropped {b.get('dropped')}, obb {b.get('obb')}" if info
                 else f'exit {code}: {self.tail(out + err)}')
        installed = f'{self.data}/_installed_apks_'
        obb = f'{self.data}/{pkg}_/Android/obb/{pkg}/main.1.{pkg}.obb'
        code, out, err = self.cli(['--install-internal', xapk])
        splits = sorted(os.listdir(f'{installed}/{pkg}.splits')) if os.path.isdir(f'{installed}/{pkg}.splits') else []
        ok = code == 0 and os.path.isfile(f'{installed}/{pkg}.apk') and splits == ['config.en.apk'] and os.path.isfile(obb)
        self.row('t1.bundle_install', 'pass' if ok else 'fail',
                 f'{pkg}.apk, splits {splits}, OBB placed' if ok
                 else f'exit {code} splits={splits} obb={os.path.isfile(obb)}: {self.tail(out + err)}')
        if not ok:
            print('::group::t1.bundle_install output', flush=True)
            print((out + err)[-4000:], flush=True)
            print('::endgroup::', flush=True)
            return
        seen = self.launch('bundle-run', f'{installed}/{pkg}.apk', PROBE_ACTIVITY, 120, until='ATLPROBE DONE')
        lines = {m.group(1): (m.group(2), m.group(3).strip())
                 for m in re.finditer(r'ATLPROBE (\S+) (PASS|FAIL|SKIP|INFO) ?([^\n]*)', seen['log'])}
        for cid in ('bundle_split_asset', 'bundle_obb'):
            st, detail = lines.get(cid, ('FAIL', 'not reported; ' + self.tail(seen['log'])))
            self.row(f't1.{cid}', st.lower(), detail, seen['screen'])
        code, out, err = self.cli(['--uninstall', pkg])
        ok = code == 0 and not os.path.exists(f'{installed}/{pkg}.apk') and not os.path.exists(f'{installed}/{pkg}.splits')
        self.row('t1.bundle_uninstall', 'pass' if ok else 'fail',
                 'APK and splits removed' if ok else f'exit {code}: {self.tail(out + err)}')

    def t1_profiles(self):
        """Android profiles (tracker #1019 P1, doc/Profiles.md): the same app in personal and in a
        second profile, with separate data, its own window id and menu entry, and the refusals."""
        work = f'{self.data}/profiles/work'
        os.makedirs(work, exist_ok=True)
        os.makedirs(f'{self.data}/_profiles_', exist_ok=True)

        def record(pid, user, kind, state):
            with open(f'{self.data}/_profiles_/{pid}.json', 'w') as f:
                json.dump({'version': 1, 'id': pid, 'userId': user, 'name': pid.capitalize(), 'kind': kind,
                           'color': '#2e7d32', 'securityProfile': 'strict', 'state': state,
                           'created': '2026-12-23T23:00:00Z'}, f)
        record('work', 10, 'work', 'active')
        probe = f'{self.fixtures_dir}/atl-probe.apk'
        apk = f'{work}/_installed_apks_/{PROBE_PKG}.apk'
        code, out, err = self.cli(['--profile', 'work', '--install-internal', probe])
        ok = code == 0 and os.path.isfile(apk) and os.path.isdir(f'{work}/{PROBE_PKG}_')
        self.row('t1.profile_install', 'pass' if ok else 'fail',
                 'probe installed in profile work' if ok else f'exit {code}: {self.tail(out + err)}')

        def listed(args):
            code, out, err = self.cli(args + ['--list'])
            try:
                return code, [p['packageName'] for p in json.loads(out)]
            except Exception:
                return code, None
        code_w, in_work = listed(['--profile', 'work'])
        code_p, in_personal = listed([])
        ok = code_w == 0 and in_work == [PROBE_PKG] and in_personal is not None and PROBE_PKG in in_personal
        self.row('t1.profile_list', 'pass' if ok else 'fail',
                 f'work: {in_work}; personal: {in_personal}')

        # Same app, second profile: identity, window id and a data folder of its own.
        reg = f'{work}/_registry_'
        os.makedirs(reg, exist_ok=True)
        with open(f'{reg}/{PROBE_PKG}.grants.json', 'w') as f:
            json.dump({'version': 1, 'grants': {
                'android.permission.RECORD_AUDIO': {'state': 'granted'},
                'android.permission.CAMERA': {'state': 'denied', 'denials': 2},
            }}, f)
        seen = self.launch('probe-profile-work', apk if os.path.isfile(apk) else probe, PROBE_ACTIVITY, 120,
                           until='ATLPROBE DONE', extra_env={'ATL_PROFILE': 'work'})
        found = {m.group(1): (m.group(2), m.group(3).strip())
                 for m in re.finditer(r'ATLPROBE (profile_\S+) (PASS|FAIL|SKIP) ?([^\n]*)', seen['log'])}
        st, detail = found.get('profile_identity', ('FAIL', 'not reported'))
        ok = st == 'PASS' and 'profile=work user=10 ' in detail
        self.row('t1.profile_identity', 'pass' if ok else 'fail', detail or self.tail(seen['log']), seen['screen'])
        want = f'{PROBE_PKG}.p_work'
        ok = want in seen['app_ids']
        self.row('t1.profile_window_id', 'pass' if ok else 'fail', f"window app ids {seen['app_ids']}, want {want}")
        bad = [f'{k} {v[0]} {v[1]}' for k, v in found.items() if v[0] == 'FAIL']
        self.row('t1.profile_probe_checks', 'pass' if found and not bad else 'fail',
                 f'{len(found)} profile checks in profile work' if found and not bad else ('; '.join(bad) or 'none reported')[:300])

        def marker(base):
            path = f'{base}/{PROBE_PKG}_/files/profile_marker.txt'
            return open(path).read() if os.path.isfile(path) else None
        mw, mp = marker(work), marker(self.data)
        ok = mw == 'work' and mp == 'personal'
        self.row('t1.profile_data_separate', 'pass' if ok else 'fail', f'work folder marker={mw}, personal folder marker={mp}')

        # Menu entry in a profile: own file name, window class, label and profile key; removed alone.
        pkg = self.peer
        entry = f"{self.env['XDG_DATA_HOME']}/applications/{pkg}.p_work.desktop"
        code, out, err = self.cli(['--profile', 'work', '--install', '--no-portal', f'{self.fixtures_dir}/AdaptiveIconDemo.apk'])
        text = open(entry).read() if os.path.isfile(entry) else ''
        ok = (code == 0 and f'--gapplication-app-id {pkg}.p_work ' in text and ' ATL_PROFILE=work ' in text
              and f'StartupWMClass={pkg}.p_work\n' in text and 'X-Rainbow-Android-Profile=work\n' in text
              and re.search(r'^Name=.+ \(Work\)$', text, re.M) is not None
              and f'Exec=rainbow-android-apps --app {pkg} --profile work\n' in text
              and f'Exec=rainbow-android-apps --uninstall {pkg} --profile work\n' in text and 'Actions=app-info;uninstall;\n' in text)
        self.row('t1.profile_menu_entry', 'pass' if ok else 'fail',
                 f'{os.path.basename(entry)} written' if ok else f'exit {code} entry={bool(text)}: {self.tail(out + err)} {text[:200]!r}')
        if text:
            self.profile_entry_points(entry, pkg, record)
        code, out, err = self.cli(['--profile', 'work', '--uninstall', pkg])
        personal_apk = f'{self.data}/_installed_apks_/{pkg}.apk'
        ok = code == 0 and not os.path.exists(entry) and not os.path.exists(f'{work}/_installed_apks_/{pkg}.apk') and os.path.isfile(personal_apk)
        self.row('t1.profile_uninstall_separate', 'pass' if ok else 'fail',
                 'removed from work only' if ok else f'exit {code} entry={os.path.exists(entry)} personal_apk={os.path.isfile(personal_apk)}: {self.tail(out + err)}')

        # Refusals: an unknown or invalid id exits 2, a paused profile exits 3 (doc/Profiles.md).
        codes = [self.cli(['--profile', 'nosuch', '--list'])[0], self.cli(['--profile', 'Bad!', '--list'])[0]]
        self.row('t1.profile_unknown', 'pass' if codes == [2, 2] else 'fail', f'exit codes {codes}, want [2, 2]')
        os.makedirs(f'{self.data}/profiles/held', exist_ok=True)
        record('held', 11, 'work', 'paused')
        code = self.cli(['--profile', 'held', '--list'])[0]
        self.row('t1.profile_paused', 'pass' if code == 3 else 'fail', f'exit code {code}, want 3')

    @staticmethod
    def desktop_exec(entry_text, group='Desktop Entry'):
        """The argv a launcher runs for a group's Exec, with no file or URL (Desktop Entry spec)."""
        import configparser
        import shlex
        cp = configparser.RawConfigParser(strict=False, interpolation=None)
        cp.optionxform = str
        cp.read_string(entry_text)
        args = []
        for token in shlex.split(cp.get(group, 'Exec')):
            if token in ('%f', '%F', '%u', '%U', '%i', '%c', '%k'):
                continue
            args.append(token.replace('%%', '%'))
        return args

    def run_entry(self, name, argv, seconds, env=None):
        """Run a menu entry's command as a launcher would; returns (alive, exit code, windows, screen, log)."""
        log_path = f'{self.out}/logs/{name}.log'
        with open(log_path, 'w') as log:
            p = subprocess.Popen(argv, env=env or self.env, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
            wins = []
            deadline = time.time() + seconds
            while time.time() < deadline and p.poll() is None:
                wins = wins or [w for w in self.windows() if w.get('pid') == p.pid]
                time.sleep(0.5)
            alive = p.poll() is None
            screen = self.screenshot(name)[0] if alive else None
            if alive:
                os.killpg(p.pid, signal.SIGTERM)
                try:
                    p.wait(10)
                except subprocess.TimeoutExpired:
                    os.killpg(p.pid, signal.SIGKILL)
                    p.wait()
        return alive, p.returncode, wins, screen, open(log_path, errors='replace').read()

    def profile_entry_points(self, entry, pkg, record):
        """Tracker #1019 / owner's item 24: the work profile's actual menu entry and its App info and
        Uninstall actions, run as a launcher (KDE, Lavender) runs them; then the same entry with its
        profile paused, locked, missing and unreadable must refuse and say why."""
        text = open(entry).read()
        main = self.desktop_exec(text)
        alive, code, wins, screen, log = self.run_entry('entry-work-launch', main, 45)
        ids = [w.get('app_id') for w in wins]
        ok = alive and f'{pkg}.p_work' in ids
        self.row('t1.profile_entry_launch', 'pass' if ok else 'fail',
                 f'menu entry started window {ids}' if ok else f'alive={alive} exit={code} windows={ids}: {self.tail(log)}', screen)

        manager = shutil.which('rainbow-android-apps')
        qt = dict(self.env, QT_QPA_PLATFORM='wayland', QT_QUICK_BACKEND='software', QT_LOGGING_RULES='qt.qpa.*=false')
        for action in ('app-info', 'uninstall'):
            argv = self.desktop_exec(text, f'Desktop Action {action}')
            if not manager or argv[:1] != ['rainbow-android-apps']:
                self.row(f't1.profile_entry_{action}', 'fail', f'manager={manager} exec={argv}')
                continue
            alive, code, wins, screen, log = self.run_entry(f'entry-work-{action}', argv, 25, qt)
            qml = [l for l in log.splitlines() if 'qrc:/' in l and re.search(r'Error|is not defined|Cannot|undefined', l)]
            ok = alive and wins and not qml
            self.row(f't1.profile_entry_{action}', 'pass' if ok else 'fail',
                     f"{' '.join(argv)}: window drawn" if ok else f'alive={alive} exit={code} windows={len(wins)} qml={qml[:2]}: {self.tail(log)}', screen)

        # Refusals through the same menu entry: exit status and the desktop notification.
        monitor_log = f'{self.out}/logs/entry-notifications.log'
        monitor = None
        if shutil.which('dbus-monitor'):
            monitor = subprocess.Popen(['dbus-monitor', '--session', "interface='org.freedesktop.Notifications',member='Notify'"],
                                       env=self.env, stdout=open(monitor_log, 'w'), stderr=subprocess.STDOUT)
            time.sleep(1)
        results = {}
        record_path = f'{self.data}/_profiles_/work.json'
        try:
            for state in ('paused', 'locked'):
                record('work', 10, 'work', state)
                results[state] = subprocess.run(main, env=self.env, capture_output=True, text=True, timeout=60).returncode
            record('work', 10, 'work', 'active')
            os.rename(record_path, record_path + '.away')
            results['missing'] = subprocess.run(main, env=self.env, capture_output=True, text=True, timeout=60).returncode
        finally:
            if os.path.exists(record_path + '.away'):
                os.rename(record_path + '.away', record_path)
            record('work', 10, 'work', 'active')
        time.sleep(1)
        if monitor:
            monitor.terminate()
            monitor.wait(10)
        seen = open(monitor_log, errors='replace').read() if monitor else ''
        reasons = re.findall(r'string "x-rainbow-android-profile-failure"\s+variant\s+string "(\w+)"', seen)
        apps = set(re.findall(r'string "x-rainbow-android-app-id"\s+variant\s+string "([^"]+)"', seen))
        want = {'paused': 3, 'locked': 3, 'missing': 2}
        ok = results == want and reasons == ['paused', 'locked', 'missing'] and apps == {f'{pkg}.p_work'}
        self.row('t1.profile_entry_refused', 'pass' if ok else 'fail',
                 f'exit codes {results}, notifications {reasons} for {sorted(apps)}' if monitor else 'dbus-monitor not installed')

        # Permission denied: the profile is there but this process may not open it. Run as an
        # unprivileged user, since root opens anything; no notification (another user's bus).
        work = f'{self.data}/profiles/work'
        mode = os.stat(work).st_mode & 0o7777
        try:
            os.chmod(work, 0o700)
            r = subprocess.run(main, env=dict(self.env, HOME='/tmp'), capture_output=True, text=True, timeout=60,
                               user=65534, group=65534, extra_groups=[])
            ok = r.returncode == 3 and 'permission denied' in r.stderr
            self.row('t1.profile_entry_denied', 'pass' if ok else 'fail', f'exit {r.returncode}: {self.tail(r.stderr)}')
        except Exception as e:
            self.row('t1.profile_entry_denied', 'fail', f'{type(e).__name__}: {e}')
        finally:
            os.chmod(work, mode)

    def t1_service_splits(self):
        """Use the packaged CLI and D-Bus service with the actual signed split fixture."""
        pkg = PROBE_PKG + '.bundle'
        installed = f'{self.data}/_installed_apks_/{pkg}'
        ctl = ['rainbow-android-ctl']
        with tempfile.TemporaryDirectory() as root:
            archive = f'{root}/session.apks'
            base = f'{root}/renamed-download.apk'
            with zipfile.ZipFile(f'{self.fixtures_dir}/atl-probe-bundle.xapk') as src:
                apk = src.read(pkg + '.apk')
                split = src.read('config.en.apk')
            with open(base, 'wb') as out:
                out.write(apk)
            with zipfile.ZipFile(archive, 'w') as out:
                out.writestr('base.apk', apk)
                out.writestr('part1.apk', split)
            with open(archive, 'rb') as stream:
                approved = hashlib.sha256(stream.read()).hexdigest()
            def call(*args):
                return subprocess.run(ctl + list(args), env=self.env, capture_output=True, text=True, timeout=180)
            first = call('install', 'personal', archive, '--expect-sha256', approved)
            ok = first.returncode == 0
            if ok:
                with open(f'{self.data}/_registry_/{pkg}.json') as stream:
                    record = json.load(stream)
                ok = (record.get('bundleSha256') == approved and
                      record.get('apkSha256') == hashlib.sha256(apk).hexdigest())
                with open(installed + '.splits/part1.apk', 'rb') as stream:
                    ok = ok and stream.read() == split
                second = call('install', 'personal', base)
                ok = ok and second.returncode == 0 and not os.path.exists(installed + '.splits')
                removed = call('uninstall', 'personal', pkg)
                ok = ok and removed.returncode == 0
            self.row('t1.service_splits', 'pass' if ok else 'fail',
                     'split set installed and replaced' if ok else self.tail(first.stdout + first.stderr))

    def t1_menu_entry(self):
        """--install --no-portal writes the menu entry and icon itself; --uninstall removes them."""
        pkg = self.peer
        entry = f"{self.env['XDG_DATA_HOME']}/applications/{pkg}.desktop"
        code, out, err = self.cli(['--install', '--no-portal', f'{self.fixtures_dir}/AdaptiveIconDemo.apk'])
        text = open(entry).read() if os.path.isfile(entry) else ''
        icon = re.search(r'^Icon=(.+)$', text, re.M)
        ok = (code == 0 and 'X-Rainbow-Android-App=true' in text and f'--gapplication-app-id {pkg} ' in text
              and 'DBusActivatable' not in text and 'Exec=' in text
              and f'Exec=rainbow-android-apps --app {pkg}\n' in text and f'Exec=rainbow-android-apps --uninstall {pkg}\n' in text
              and icon and os.path.isfile(icon.group(1)) and os.path.getsize(icon.group(1)) > 0)
        self.row('t1.menu_entry', 'pass' if ok else 'fail',
                 f"{os.path.basename(entry)} with icon {os.path.basename(icon.group(1))}" if ok
                 else f"exit {code} entry={bool(text)} icon={icon.group(1) if icon else None}: {self.tail(out + err)}")
        if not ok:
            lines = (out + err).strip().splitlines()
            key = [l for l in lines if re.search(r'Exception|Caused by|FATAL|Fatal signal|Abort message|error|#\d+ pc|\tat ', l)]
            print('::group::t1.menu_entry: first errors, then output tail', flush=True)
            print('\n'.join(key[:60] + ['----'] + lines[-40:]), flush=True)
            print('::endgroup::', flush=True)
            if not text:
                return
        code, out, err = self.cli(['--uninstall', pkg])
        icons = glob.glob(f'{self.data}/_registry_/{pkg}.icon.*')
        ok = code == 0 and not os.path.exists(entry) and not icons
        self.row('t1.menu_entry_removed', 'pass' if ok else 'fail',
                 'menu entry and icon removed' if ok else f'exit {code} entry={os.path.exists(entry)} icons={icons}: {self.tail(out + err)}')

    def t4_manager(self):
        """The Android apps window (tracker #1011): each screen opens, draws and logs no QML errors."""
        manager = shutil.which('rainbow-android-apps')
        if not manager:
            self.row('t4.manager_installed', 'fail', 'rainbow-android-apps not in PATH')
            return
        self.row('t4.manager_installed', 'pass', manager)
        # A drawn error/list screen does not qualify the install/app deep links. The
        # real Android1 service must have the same synthetic personal inventory.
        ctl = shutil.which('rainbow-android-ctl')
        try:
            if not ctl:
                raise RuntimeError("rainbow-android-ctl is not installed")
            result = subprocess.run([ctl, 'packages', 'personal'], env=self.env,
                                    capture_output=True, text=True, timeout=120)
            records = json.loads(result.stdout) if result.returncode == 0 else []
            if not any(row.get('packageName') == PROBE_PKG for row in records):
                raise RuntimeError("Android1 did not report the installed probe in Personal")
        except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired) as error:
            self.row('t4.manager_list', 'fail', str(error))
            return
        env = dict(self.env, QT_QPA_PLATFORM='wayland', QT_QUICK_BACKEND='software', QT_LOGGING_RULES='qt.qpa.*=false')
        screens = (('list', []), ('install', [f'{self.fixtures_dir}/atl-probe.apk']), ('app', ['--app', PROBE_PKG]))
        for name, args in screens:
            log_path = f'{self.out}/logs/manager-{name}.log'
            with open(log_path, 'w') as log:
                p = subprocess.Popen([manager] + args, env=env, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
                wins = []
                deadline = time.time() + 40
                while time.time() < deadline and p.poll() is None and not wins:
                    wins = [w for w in self.windows() if w.get('pid') == p.pid]
                    time.sleep(0.5)
                time.sleep(12)  # Android1 inventory and the personal --inspect may each read the APKs
                alive = p.poll() is None
                screen, problem = self.screenshot(f'manager-{name}') if alive else (None, 'process exited')
                if alive:
                    os.killpg(p.pid, signal.SIGTERM)
                    try:
                        p.wait(10)
                    except subprocess.TimeoutExpired:
                        os.killpg(p.pid, signal.SIGKILL)
            text = open(log_path, errors='replace').read()
            qml_errors = [l for l in text.splitlines()
                          if ('qrc:/qml/' in l and 'not placed in the graphics scene' not in l
                              and re.search(r'Error|is not a type|is not defined|Cannot|Unable|not installed|undefined', l))
                          or 'module "org.kde.kirigami"' in l]
            if qml_errors or not (alive and wins):
                print(f'::group::t4.manager_{name} log', flush=True)
                print(text[-6000:], flush=True)
                print('::endgroup::', flush=True)
            app_ids = sorted({w.get('app_id') or '' for w in wins})
            ok = alive and wins and not problem and not qml_errors
            self.row(f't4.manager_{name}', 'pass' if ok else 'fail',
                     f'window {app_ids} drawn' if ok else
                     f"alive={alive} windows={app_ids} problem={problem} qml: {' | '.join(qml_errors[:3])[:200]} {self.tail(text)}",
                     screen)

    def t4_package_installer(self):
        """Run the actual Android PackageInstaller API in ATL, outside any trusted app scope.
        The native service must refuse and the actual Java terminal status must arrive.
        The separate native service fixture exercises admitted, confirmed install/update.
        """
        apk = f'{self.fixtures_dir}/package-installer.apk'
        seen = self.launch('package-installer', apk, 'org.atl.fixtures.packageinstaller.InstallerFixture',
                           90, until='ATL_PKGINSTALLER_COMPLETE')
        markers = ('PROFILE_INVENTORY_OK', 'CAN_REQUEST_false', 'INSTALLER_null', 'INHERIT_REJECTED', 'SESSION_LISTED',
                   'OFFSET_WRITE_OK', 'SPLIT_STAGED', 'ABANDON_OK', 'STATUS_SESSION_MATCHES',
                   'STATUS_TERMINAL_2', 'COMPLETE')
        if self.target == 'fedora45-x86_64':
            markers += ('SYSTEM_CA_OK',)
        missing = [m for m in markers if 'ATL_PKGINSTALLER_' + m not in seen['log']]
        bad = ('UNEXPECTEDLY', 'STATUS_NOT_TERMINAL_', 'STATUS_NEVER_DELIVERED', 'ATL_PKGINSTALLER_FAILED')
        ok = not missing and not any(m in seen['log'] for m in bad)
        self.row('t4.package_installer', 'pass' if ok else 'fail',
                 'real APK session and refusal status callback passed' if ok else
                 f'missing markers {missing}: {self.tail(seen["log"])}', seen['screen'])

    def t4_store(self):
        """Signed APKs and the installed runtime, with test scope and user answer only."""
        if self.target != 'fedora45-x86_64':
            return
        config = Path(__file__).resolve().parents[4] / 'onii/android-apps/tests/private-session.conf'
        with tempfile.TemporaryDirectory() as directory, open(f'{self.out}/logs/store-service.log', 'w') as log:
            bus = subprocess.Popen(['dbus-daemon', '--nofork', '--print-address=1', '--config-file=' + str(config)],
                                   stdout=subprocess.PIPE, stderr=log, text=True)
            try:
                self.store_sessions(Path(directory), bus.stdout.readline().strip(), log)
            finally:
                bus.terminate()
                bus.wait(timeout=10)
        self.row('t4.store_update', 'pass', 'Work session installed v7 and updated to v8. Profile files retained.')

    def store_sessions(self, root, address, log):
        if not address:
            raise RuntimeError('Private bus unavailable')
        store = 'org.atl.fixtures.packageinstaller'
        service = Path(os.environ['ATL_TEST_SERVICE_DIR']) / 'debug/rainbow-android-service'
        caller = root / 'caller'
        caller.write_text('work ' + store)
        helper = root / 'confirm'
        helper.write_text("""#!/usr/bin/python3
import json, os, sys
review = json.load(sys.stdin)
answers = __file__ + '.answers'
if os.path.exists(answers):
    # APK-set runs: answer in the order given, and keep every review for the harness.
    with open(__file__ + '.reviews', 'a') as log:
        log.write(json.dumps(review) + '\\n')
    queue = open(answers).read().split()
    open(answers, 'w').write(' '.join(queue[1:]))
    if sys.argv[1:] != ['--confirm-install'] or review['profile']['id'] != 'work' or not queue:
        sys.exit(5)
    print(queue[0])
    sys.exit(0 if queue[0] == 'allow' else 10)
if (sys.argv[1:] != ['--confirm-install'] or review['profile']['id'] != 'work'
        or review['requester']['package'] != 'org.atl.fixtures.packageinstaller'
        or review['app']['package'] != 'org.oniirainbow.atlprobe'
        or review['app']['sha256'] != open(__file__ + '.digest').read()):
    sys.exit(5)
print('allow')
""")
        helper.chmod(0o700)
        base = root / 'data'
        home = root / 'home'
        home.mkdir()
        env = dict(DBUS_SESSION_BUS_ADDRESS=address, ANDROID_APP_DATA_DIR=str(base) + '/',
                   HOME=str(home), XDG_DATA_HOME=str(home / '.local/share'))
        service_env = dict(self.env, **env, RAINBOW_ANDROID_TEST_CALLER_FILE=str(caller),
                           RAINBOW_ANDROID_CONFIRM_HELPER=str(helper), RAINBOW_ANDROID_TEST_ANY_CALLER='1',
                           RAINBOW_ANDROID_NO_SCOPE='1')
        daemon = subprocess.Popen([service], env=service_env, stdout=log, stderr=subprocess.STDOUT)
        try:
            def ctl(*args):
                return subprocess.run(['rainbow-android-ctl', *args], env=dict(self.env, **env),
                                      stdout=subprocess.PIPE, stderr=log, text=True, timeout=90, check=True).stdout
            for attempt in range(50):
                try:
                    ctl('profiles')
                    break
                except subprocess.CalledProcessError:
                    if daemon.poll() is not None or attempt == 49:
                        raise
                    time.sleep(0.1)
            ctl('profile-create', 'Work', 'work')
            ctl('install', 'work', f'{self.fixtures_dir}/package-installer.apk')
            work = base / 'profiles/work'
            installed_store = work / '_installed_apks_' / (store + '.apk')
            personal = base / (PROBE_PKG + '_/files/state')
            personal.parent.mkdir(parents=True)
            personal.write_text('personal')
            state = work / (PROBE_PKG + '_/files/state')
            for version, filename in [(7, 'atl-probe.apk'), (8, 'atl-probe-update.apk')]:
                apk = Path(self.fixtures_dir) / filename
                digest = hashlib.sha256(apk.read_bytes()).hexdigest()
                (root / 'confirm.digest').write_text(digest)
                seen = self.launch(f'store-v{version}', str(installed_store), store + '.InstallerFixture',
                                   100, until='ATL_PKGINSTALLER_COMPLETE',
                                   extra_env=dict(env, ATL_PROFILE='work', ATL_FIXTURE_STORE_APK=str(apk)))
                if f'ATL_PKGINSTALLER_STORE_VERSION_{version}' not in seen['log']:
                    raise RuntimeError(f'PackageInstaller v{version} failed: ' + self.tail(seen['log']))
                record = json.loads((work / '_registry_' / (PROBE_PKG + '.json')).read_text())
                if record['apkSha256'] != digest or record['source'] != 'app:' + store:
                    raise RuntimeError('Registry does not match the approved APK')
                if any(row['packageName'] == PROBE_PKG for row in json.loads(ctl('packages', 'personal'))):
                    raise RuntimeError('Work install leaked to Personal')
                if version == 7:
                    state.parent.mkdir(parents=True, exist_ok=True)
                    state.write_text('work')
                if state.read_text() != 'work' or personal.read_text() != 'personal':
                    raise RuntimeError('Profile data changed')
            self.store_sets(root, env, installed_store, store, work, base, helper)
        finally:
            daemon.terminate()
            daemon.wait(timeout=10)

    def store_sets(self, root, env, installed_store, store, work, base, helper):
        """Owner's item 25: signed split APK sets through the store app's PackageInstaller sessions
        in the Work profile. A complete set installs as one; a declined set and every mixed or
        incomplete set change nothing, and each session's staged files are removed."""
        bpkg = PROBE_PKG + '.bundle'
        parts = root / 'set'
        parts.mkdir()
        with zipfile.ZipFile(f'{self.fixtures_dir}/atl-probe-bundle.xapk') as src:
            for name in (bpkg + '.apk', 'config.en.apk', 'config.mips64.apk'):
                (parts / name).write_bytes(src.read(name))
        fx = Path(self.fixtures_dir)
        b, en, mips = parts / (bpkg + '.apk'), parts / 'config.en.apk', parts / 'config.mips64.apk'
        required, other_key, plain = fx / 'atl-probe-bundle-required.apk', fx / 'atl-probe-bundle-config.en-otherkey.apk', fx / 'atl-probe.apk'
        cases = [('ok', [b, en], 0), ('declined', [required, en], 3), ('lone_split', [en], 4), ('only_splits', [en, mips], 4),
                 ('two_bases', [b, required], 4), ('other_key', [b, other_key], 4), ('mixed_package', [b, plain], 4),
                 ('required_alone', [required], 4)]
        Path(str(helper) + '.answers').write_text('allow cancelled')
        reviews = Path(str(helper) + '.reviews')
        spec = ';'.join(name + '|' + ','.join(str(p) for p in paths) for name, paths, _ in cases)
        seen = self.launch('store-sets', str(installed_store), store + '.InstallerFixture', 400,
                           until='ATL_PKGINSTALLER_COMPLETE', extra_env=dict(env, ATL_PROFILE='work', ATL_FIXTURE_STORE_SETS=spec))
        got = {name: (re.search(rf'ATL_PKGINSTALLER_STORE_CASE_{name}_STATUS_(-?\d+|NEVER_DELIVERED)', seen['log']),
                      f'ATL_PKGINSTALLER_STORE_CASE_{name}_CLEAN' in seen['log']) for name, _, _ in cases}
        status = {name: (m.group(1) if m else None, clean) for name, (m, clean) in got.items()}
        asked = [json.loads(line) for line in reviews.read_text().splitlines()] if reviews.exists() else []

        record_path = work / '_registry_' / (bpkg + '.json')
        splits = work / '_installed_apks_' / (bpkg + '.splits')
        record = json.loads(record_path.read_text()) if record_path.exists() else {}
        split_files = sorted(p.read_bytes() for p in splits.iterdir()) if splits.is_dir() else []
        personal = (base / '_registry_' / (bpkg + '.json')).exists()
        ok = (status['ok'] == ('0', True) and asked and record.get('bundleSha256') == asked[0]['app']['sha256']
              and record.get('apkSha256') == hashlib.sha256(b.read_bytes()).hexdigest() and split_files == [en.read_bytes()]
              and record.get('source') == 'app:' + store and not personal)
        self.row('t4.store_split_set', 'pass' if ok else 'fail',
                 'Work session installed base + language split as one approved set' if ok else
                 f"status={status['ok']} asked={len(asked)} record={ {k: record.get(k) for k in ('bundleSha256', 'apkSha256', 'source')} } splits={len(split_files)} personal={personal} {self.tail(seen['log'])}")
        ok = (status['declined'] == ('3', True) and len(asked) == 2 and asked[1]['app']['package'] == bpkg
              and json.loads(record_path.read_text()) == record if record_path.exists() else False)
        self.row('t4.store_split_declined', 'pass' if ok else 'fail',
                 'Declined set changed nothing' if ok else f"status={status['declined']} asked={len(asked)}")
        refused = [name for name, _, want in cases[2:] if status[name] != (str(want), True)]
        after = json.loads(record_path.read_text()) if record_path.exists() else {}
        after_splits = sorted(p.read_bytes() for p in splits.iterdir()) if splits.is_dir() else []
        ok = not refused and len(asked) == 2 and after == record and after_splits == split_files
        self.row('t4.store_split_refused', 'pass' if ok else 'fail',
                 'Lone split, splits only, two bases, other key, mixed package and required-alone refused before asking; installed set unchanged'
                 if ok else f"wrong: { {n: status[n] for n in refused} } asked={len(asked)} unchanged={after == record and after_splits == split_files}")

    def t1_uninstall(self):
        installed = f'{self.data}/_installed_apks_/{PROBE_PKG}.apk'
        data = f'{self.data}/{PROBE_PKG}_'
        code, out, err = self.cli(['--uninstall', PROBE_PKG, '--keep-data'])
        ok = code == 0 and not os.path.exists(installed) and os.path.isdir(data) and not os.path.exists(f'{data}/lib')
        self.row('t1.uninstall_keep_data', 'pass' if ok else 'fail',
                 'APK gone, data kept' if ok else f'exit {code} apk={os.path.exists(installed)} data={os.path.isdir(data)}: {self.tail(out + err)}')
        self.cli(['--install-internal', f'{self.fixtures_dir}/atl-probe.apk'])
        code, out, err = self.cli(['--uninstall', PROBE_PKG])
        ok = code == 0 and not os.path.exists(installed) and not os.path.exists(data)
        self.row('t1.uninstall', 'pass' if ok else 'fail',
                 'APK and data gone' if ok else f'exit {code} apk={os.path.exists(installed)} data={os.path.exists(data)}: {self.tail(out + err)}')
        code, out, err = self.cli(['--list'])
        try:
            gone = PROBE_PKG not in [p['packageName'] for p in json.loads(out)]
        except Exception:
            gone = False
        self.row('t1.list_after_uninstall', 'pass' if gone else 'fail', 'probe no longer listed' if gone else self.tail(out + err))

    def t3_apps(self, fixtures):
        for fx in fixtures:
            if fx['file'].startswith('atl-probe'):
                continue
            rid = 'app.' + fx['file'][:-4]
            if fx.get('only') and self.target not in fx['only']:
                continue  # pinned for another target only
            if fx['abis'] and HOST_ABI not in fx['abis']:
                self.row(rid, 'no-native-code', f"ships {', '.join(fx['abis'])}, not {HOST_ABI}")
                continue
            if not fx['activity']:
                self.row(rid, 'no-launcher', 'no launchable activity in the manifest')
                continue
            seen = self.launch(rid[4:], f"{self.fixtures_dir}/{fx['file']}", fx['activity'].replace('.', '/'), 25,
                               extra_env=fx.get('env'))
            if not seen['alive'] or not seen['windows'] or seen['problem']:
                lines = seen['log'].strip().splitlines()
                key = [l for l in lines if re.search(r'Exception|Caused by|FATAL|Fatal signal|Abort message|abort|not implemented|UnsatisfiedLink|NoSuchMethod|NoClassDef|\tat ', l)]
                print(f'::group::{rid} first errors, then log tail', flush=True)
                print('\n'.join(key[:60]), flush=True)
                print('----', flush=True)
                print('\n'.join(lines[-25:]), flush=True)
                print('::endgroup::', flush=True)
            if rid.startswith('app.com.looker.droidify_'):
                errors = seen['log'].count('SSLHandshakeException')
                self.row('store.droidify_tls', 'fail' if errors else 'pass',
                         f'{errors} TLS handshake errors during startup. Catalog contents require separate verification.')
            if not seen['alive']:
                self.row(rid, 'crashed', f"exit {seen['code']}: {self.tail(seen['log'])}")
            elif not seen['windows']:
                self.row(rid, 'no-window', self.tail(seen['log']), seen['screen'])
            elif seen['problem']:
                self.row(rid, 'blank', seen['problem'], seen['screen'])
            else:
                self.row(rid, 'pass', f"{fx['label']}: window shown, running after 25 s", seen['screen'])

    # --- report ---
    def finish(self):
        expected = {}
        if os.path.isfile(self.expected_path):
            expected = json.load(open(self.expected_path)).get('results', {})
        worse, better, new = [], [], []
        for r in self.rows:
            exp = expected.get(r['id'])
            if exp is None:
                new.append(r['id'])
            elif exp == 'pass' and r['status'] != 'pass':
                worse.append(r['id'])
            elif exp != 'pass' and r['status'] == 'pass':
                better.append(r['id'])
        for rid in expected:
            if expected[rid] == 'pass' and rid not in {r['id'] for r in self.rows}:
                worse.append(rid + ' (missing)')
        current = {r['id']: r['status'] for r in self.rows}
        json.dump({'target': self.target, 'rows': self.rows, 'worse': worse, 'better': better, 'new': new},
                  open(f'{self.out}/results.json', 'w'), indent=1)
        json.dump({'target': self.target, 'results': current},
                  open(f'{self.out}/expected-{self.target}.proposed.json', 'w'), indent=1, sort_keys=True)
        passed = sum(1 for r in self.rows if r['status'] == 'pass')
        lines = [f'## ATL headless check: {self.target}', '',
                 f'{passed} of {len(self.rows)} passed. Worse than expected: {len(worse)}. Better: {len(better)}. New: {len(new)}.', '']
        if worse:
            lines += ['**Worse than expected:** ' + ', '.join(worse), '']
        if better:
            lines += ['**Better than expected:** ' + ', '.join(better), '']
        lines += ['| Check | Result | Detail |', '|---|---|---|']
        for r in self.rows:
            detail = r['detail'].replace('|', '/')[:160]
            lines.append(f"| {r['id']} | {r['status']} | {detail} |")
        text = '\n'.join(lines) + '\n'
        open(f'{self.out}/summary.md', 'w').write(text)
        if os.environ.get('GITHUB_STEP_SUMMARY'):
            open(os.environ['GITHUB_STEP_SUMMARY'], 'a').write(text)
        print(text)
        return 1 if worse else 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--fixtures', required=True)
    ap.add_argument('--out', required=True)
    ap.add_argument('--target', required=True)
    ap.add_argument('--expected', required=True)
    a = ap.parse_args()
    run = Run(a.out, a.fixtures, a.target, a.expected)
    fixtures = json.load(open(f'{a.fixtures}/fixtures.json'))
    run.start_sway()
    try:
        for step in (lambda: run.t1_install(fixtures), lambda: run.t1_inspect(fixtures), run.t2_probe, run.t2_permission_prompt,
                     run.t1_bundle, run.t1_service_splits, run.t1_profiles, run.t1_menu_entry, run.t4_manager, run.t4_package_installer, run.t4_store, run.t1_uninstall, lambda: run.t3_apps(fixtures)):
            try:
                step()
            except Exception as e:
                run.row('harness_error', 'fail', f'{type(e).__name__}: {e}')
        if os.environ.get('ATL_DIFFERENTIAL') == 'true' and a.target == 'fedora45-x86_64':
            capture = subprocess.run([sys.executable, str(Path(__file__).with_name('differential.py')),
                                      '--mode', 'atl', '--fixtures', a.fixtures,
                                      '--out', str(Path(a.out) / 'differential')], env=run.env, timeout=240)
            run.row('differential.capture', 'pass' if capture.returncode == 0 else 'fail',
                    'Same-API paired evidence collected; manual visual acceptance still required')
            if os.environ.get('ATL_PROPRIETARY_SMOKE') == 'true':
                proprietary = subprocess.run([sys.executable, str(Path(__file__).with_name('proprietary_smoke.py')),
                                             '--mode', 'atl', '--out', str(Path(a.out) / 'differential' / 'proprietary-metrics.json')],
                                             env=run.env, timeout=150)
                run.row('differential.proprietary_metrics', 'pass' if proprietary.returncode == 0 else 'fail',
                        'Generic platform observations retained; this is not an app-compatibility pass')

    finally:
        run.sway.terminate()
    result = run.finish()
    if any(row['id'] in {'differential.capture', 'differential.proprietary_metrics'} and row['status'] != 'pass' for row in run.rows):
        result = 1
    sys.exit(result)


if __name__ == '__main__':
    main()
