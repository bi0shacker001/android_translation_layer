#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Tracker #1019 P20 spike: how far does real microG GmsCore get under ATL?

Runs in a disposable fedora:45 CI container with the develop RPM installed. Reuses the
headless sway and launch helpers of tests/compat/atl_compat.py. Never fails the job:
the output is evidence for the spike report, not a gate.
"""
import collections, json, os, re, sys

here = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(here, '..', 'tests', 'compat'))
import atl_compat  # noqa: E402
from atl_compat import Run  # noqa: E402

fx, out = sys.argv[1], sys.argv[2]
r = Run(out, fx, 'fedora45-x86_64', None)
r.start_sway()
installed = f'{r.data}/_installed_apks_'
results = collections.OrderedDict()
ERR = re.compile(r'(\b[\w.$]+(?:Exception|Error)\b[^\n]{0,220})')


def note(key, value):
    results[key] = value
    print(f'SPIKE {key}: {json.dumps(value)[:600]}', flush=True)


def errors(name, text):
    seen = collections.Counter(m.group(1).strip() for m in ERR.finditer(text))
    with open(f'{out}/logs/{name}.errors.txt', 'w') as f:
        for line, n in seen.most_common(80):
            f.write(f'{n:4d}  {line}\n')
    return [l for l, _ in seen.most_common(8)]


def spike_lines(text):
    lines = collections.OrderedDict()
    for m in re.finditer(r'GMSSPIKE (\S+) (PASS|FAIL|SKIP|INFO) ?([^\n]*)', text):
        lines[m.group(1)] = f'{m.group(2)} {m.group(3).strip()}'[:400]
    return lines


def client(name):
    seen = r.launch(name, f'{installed}/org.oniirainbow.gmsspike.apk',
                    'org/oniirainbow/gmsspike/SpikeActivity', 120, until='GMSSPIKE DONE')
    loaded = re.findall(r'(loadGStub|loadApplication)\("com\.google\.android\.gms"\)', seen['log'])
    note(name, {'done': seen['reached'], 'alive': seen['alive'], 'exit': seen['code'],
                'gms_loaded_via': sorted(set(loaded)), 'checks': spike_lines(seen['log']),
                'top_errors': errors(name, seen['log'])})


def libclient(name):
    apk = f'{installed}/org.oniirainbow.gmslib.apk'
    if not os.path.exists(apk):
        note(name, 'not installed')
        return
    seen = r.launch(name, apk, 'org/oniirainbow/gmslib/LibActivity', 120, until='GMSLIB DONE')
    lines = collections.OrderedDict()
    for m in re.finditer(r'GMSLIB (\S+) (PASS|FAIL|SKIP|INFO) ?([^\n]*)', seen['log']):
        lines[m.group(1)] = f'{m.group(2)} {m.group(3).strip()}'[:900]
    note(name, {'done': seen['reached'], 'alive': seen['alive'], 'exit': seen['code'], 'checks': lines,
                'top_errors': errors(name, seen['log'])})


def launchable(badging_file):
    try:
        m = re.search(r"launchable-activity: name='([^']+)'", open(badging_file).read())
        return m.group(1) if m else None
    except OSError:
        return None


# 0. what the release contains
try:
    note('release', json.load(open(f'{fx}/meta/release.json')))
except Exception as e:
    note('release', f'missing: {e}')
for s in ('microg-gms', 'microg-vending'):
    p = f'{fx}/meta/{s}.summary.txt'
    if os.path.exists(p):
        note(f'{s}.manifest', open(p).read().strip())
        note(f'{s}.native_libs', sorted({l.split('/')[1] for l in open(f'{fx}/meta/{s}.libs.txt').read().split() if l.count('/') >= 2}))

# 1. client with nothing installed: ATL's gstub answers
code, o, e = r.cli(['--install-internal', f'{fx}/gms-spike.apk'])
note('install_client', {'exit': code, 'present': os.path.isfile(f'{installed}/org.oniirainbow.gmsspike.apk')})
client('client_stub')
code, o, e = r.cli(['--install-internal', f'{fx}/gms-lib.apk'])
note('install_libclient', {'exit': code, 'tail': r.tail(o + e, 3)})
libclient('libclient_stub')

# 2. inspect and install GmsCore and Companion
for key, pkg in (('gms', 'com.google.android.gms'), ('vending', 'com.android.vending')):
    apk = f'{fx}/microg-{key}.apk'
    if not os.path.exists(apk):
        note(f'{key}.skipped', 'no apk')
        continue
    code, o, e = r.cli(['--inspect', apk])
    with open(f'{out}/logs/inspect-{key}.json', 'w') as f:
        f.write(o + e)
    try:
        note(f'{key}.inspect', json.loads(o))
    except Exception:
        note(f'{key}.inspect', {'exit': code, 'tail': r.tail(o + e, 6)})
    code, o, e = r.cli(['--install-internal', apk], timeout=300)
    with open(f'{out}/logs/install-{key}.log', 'w') as f:
        f.write(o + e)
    note(f'{key}.install', {'exit': code, 'present': os.path.isfile(f'{installed}/{pkg}.apk'), 'tail': r.tail(o + e, 4)})

# 3. GmsCore's own settings UI as the primary app
gms_apk = f'{installed}/com.google.android.gms.apk'
if os.path.exists(gms_apk):
    acts = [a for a in [launchable(f'{fx}/meta/microg-gms.badging.txt'),
                        'org.microg.gms.ui.MainSettingsActivity', 'org.microg.gms.ui.SettingsActivity'] if a]
    tried = []
    for act in dict.fromkeys(acts):
        seen = r.launch('gms-ui-' + act.split('.')[-1], gms_apk, act.replace('.', '/'), 60)
        tried.append({'activity': act, 'alive': seen['alive'], 'exit': seen['code'], 'windows': seen['windows'],
                      'screen': seen['screen'], 'problem': seen['problem'],
                      'top_errors': errors('gms-ui-' + act.split('.')[-1], seen['log']),
                      'tail': r.tail(seen['log'], 4)})
        if seen['alive'] and seen['windows']:
            break
    note('gms_ui', tried)
    # Same UI with the reported API level raised to GmsCore's targetSdk (29): ATL reports the
    # primary app's minSdk (19) by default, which okhttp inside GmsCore rejects.
    wrapper = '/tmp/atl-sdk29'
    with open(wrapper, 'w') as f:
        f.write('#!/bin/sh\nexec android-translation-layer "$@" --sdk-int 29\n')
    os.chmod(wrapper, 0o755)
    atl_compat.ATL = wrapper
    seen = r.launch('gms-ui-sdk29', gms_apk, 'org/microg/gms/ui/MainSettingsActivity', 60)
    atl_compat.ATL = 'android-translation-layer'
    note('gms_ui_sdk29', {'alive': seen['alive'], 'exit': seen['code'], 'windows': seen['windows'],
                          'problem': seen['problem'], 'top_errors': errors('gms-ui-sdk29', seen['log']),
                          'tail': r.tail(seen['log'], 4)})

# 4. client again, now with GmsCore installed
client('client_microg')
libclient('libclient_microg')

r.sway.terminate()
json.dump(results, open(f'{out}/spike-results.json', 'w'), indent=1)
with open(os.environ.get('GITHUB_STEP_SUMMARY', f'{out}/summary.md'), 'a') as f:
    f.write('## P20 microG spike\n\n```\n' + json.dumps(results, indent=1)[:60000] + '\n```\n')
print('::group::SPIKE FULL RESULTS')
print(json.dumps(results, indent=1))
print('::endgroup::')
import glob
for f in sorted(glob.glob(f'{out}/logs/*.errors.txt')):
    print(f'::group::ERRORS {os.path.basename(f)}')
    print(''.join(open(f).readlines()[:40]))
    print('::endgroup::')
for name in ('libclient_stub', 'libclient_microg', 'gms-ui-sdk29'):
    for f in glob.glob(f'{out}/logs/{name}*.log'):
        lines = open(f, errors='replace').read().replace('\x00', '').splitlines()
        keep = [l for l in lines if re.search(r'Exception|Error|GMSSPIKE|FATAL|Caused by|at org\.microg|at com\.google|ATLLoadedApp|not implemented|FIXME', l)]
        print(f'::group::LOG {os.path.basename(f)} ({len(lines)} lines, {len(keep)} kept)')
        print('\n'.join(keep[:250]))
        print('::endgroup::')
print('spike finished')
