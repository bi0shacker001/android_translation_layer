# SPDX-License-Identifier: GPL-3.0-only
import unittest
from differential import android_foreground, parse_ocr, redact_trace, parse_portable, parse_android_label, reference_anr

HEADER = 'left\ttop\twidth\theight\tconf\ttext\n'


class DifferentialTest(unittest.TestCase):
    def test_foreground_not_residual_process(self):
        self.assertTrue(android_foreground('mCurrentFocus=Window{123 u0 com.example/.Main}', 'com.example'))
        self.assertFalse(android_foreground('mCurrentFocus=Window{123 u0 com.example.other/.Main}', 'com.example'))
        self.assertFalse(android_foreground('mCurrentFocus=Window{123 u0 com.android.launcher/.Home}\nmFocusedApp=com.example/.Main', 'com.example'))

    def test_label_is_unique_and_confident(self):
        self.assertEqual(parse_ocr(HEADER + '10\t20\t40\t12\t95\tNext\n', 'Next'), (30, 26))
        self.assertIsNone(parse_ocr(HEADER + '10\t20\t40\t12\t40\tNext\n', 'Next'))
        self.assertIsNone(parse_ocr(HEADER + '10\t20\t40\t12\t95\tNext\n' * 2, 'Next'))
        self.assertIsNone(parse_ocr(HEADER + '10\t20\t40\t12\t95\tNextPage\n', 'Next'))
        self.assertIsNone(parse_ocr(HEADER + '10\t20\t-40\t12\t95\tNext\n', 'Next'))

    def test_traces_only_and_redacted(self):
        raw = ('normal app record\nRuntimeException token at https://example.com/session?token=secret\n'
               'Caused by: NoSuchMethodError for a@b.example\n'
               'at android.example.Widget.render(Widget.java:10)\n'
               'FATAL authorization=privatevalue\n')
        output = redact_trace(raw)
        self.assertIn('RuntimeException', output)
        self.assertIn('Widget.render', output)
        for secret in ('normal app record', 'example.com', 'secret', 'a@b.example', 'privatevalue'):
            self.assertNotIn(secret, output)

    def test_accessibility_label_requires_intended_package_and_unique_bounds(self):
        xml = ('<hierarchy><node package="com.aurora.store" text="Next" enabled="true" '
               'bounds="[10,20][50,60]"/><node package="other" text="Next" enabled="true" '
               'bounds="[60,70][80,90]"/></hierarchy>')
        self.assertEqual(parse_android_label(xml, 'Next', {'com.aurora.store'}), (30, 40))
        self.assertIsNone(parse_android_label(xml, 'Next', {'com.aurora.store', 'other'}))
        self.assertIsNone(parse_android_label(xml, 'Next', {'wrong'}))
        self.assertIsNone(parse_android_label(xml, 'Next', {'com.android.permissioncontroller'}))

    def test_reference_system_anr_is_not_valid_app_evidence(self):
        xml = ('<hierarchy><node package="android" text="Pixel Launcher isn\'t responding"/>'
               '</hierarchy>')
        self.assertTrue(reference_anr(xml, HEADER))
        self.assertFalse(reference_anr(xml.replace('package="android"', 'package="test.app"'), HEADER))

    def test_portable_observations_limit_keys(self):
        raw = ('I/ATLPORTABLE(1): environment INFO SDK_INT=35 ABI=x86_64\n'
               'I ATLPORTABLE: render_node_public FAIL java.lang.NoClassDefFoundError\n'
               'I ATLPORTABLE: untrusted INFO arbitrary\n')
        checks = parse_portable(raw)
        self.assertEqual(checks['environment']['detail'], 'SDK_INT=35 ABI=x86_64')
        self.assertEqual(checks['render_node_public']['status'], 'FAIL')
        self.assertNotIn('untrusted', checks)

if __name__ == '__main__':
    unittest.main()
