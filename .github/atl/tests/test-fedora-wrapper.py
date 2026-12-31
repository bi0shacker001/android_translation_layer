#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Run the actual RPM wrapper with an argument-recording private executable."""
import json
from pathlib import Path
import subprocess
import tempfile
import unittest


SPEC = Path(__file__).resolve().parents[1] / 'onii-atl.spec'
PRIVATE_BINARY = '/usr/lib64/onii-atl/bin/android-translation-layer'
JVM_FLAGS = ['-X', '-Xcompiler:/usr/lib64/onii-atl/bin/dex2oat',
             '-X', '-Djavax.net.ssl.trustStore=/etc/pki/java/cacerts']


class FedoraWrapperTest(unittest.TestCase):
    def test_native_dispatch_and_original_arguments(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            fake = root / 'native'
            fake.write_text('#!/usr/bin/python3\nimport json, sys\nprint(json.dumps(sys.argv[1:]))\n')
            fake.chmod(0o755)
            wrapper = root / 'wrapper'
            body = SPEC.read_text().split("<<'WRAPPER'\n", 1)[1].split('\nWRAPPER\n', 1)[0]
            wrapper.write_text(body.replace(PRIVATE_BINARY, str(fake)) + '\n')
            native = [
                ['--list'], ['--inspect', 'a path.apk'], ['--uninstall', 'org.example.app'],
                ['--unpack-bundle', 'app.apks', 'destination'],
                ['--confirm-uninstall', 'org.example.app'],
                ['--keep-data', '--uninstall', 'org.example.app'],
                ['--uninstall=org.example.app'],
                ['--profile', 'work', '--list'], ['--profile=work', '--list'],
                ['--profile', 'work', '--uninstall', 'org.example.app'],
                ['--profile=work', '--uninstall=org.example.app'],
                ['--profile', 'held', '--list'], ['--profile=Bad!', '--list'],
                ['--list', '--profile', 'work'],
                ['--profile', 'work', '--profile=personal', '--list'],
            ]
            launches = [
                [], ['app.apk'], ['--profile', 'work', 'app.apk'],
                ['--profile=work', '--install', 'app.apk'],
                ['app.apk', '--', '--list'], ['--profile', 'work', '--', '--uninstall'],
                ['app.apk', '--profile=work', '--list'], ['--profile'],
            ]
            for args, expected_prefix in [(a, []) for a in native] + [(a, JVM_FLAGS) for a in launches]:
                with self.subTest(args=args):
                    output = subprocess.check_output(['/bin/sh', str(wrapper), *args], text=True)
                    self.assertEqual(json.loads(output), expected_prefix + args)


if __name__ == '__main__':
    unittest.main()
