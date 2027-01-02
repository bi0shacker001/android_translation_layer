# SPDX-License-Identifier: GPL-3.0-only
import unittest
from proprietary_smoke import classify, phrase_point, launch_component, launch_status, platform_symbols, platform_crash

HEADER = 'page_num\tblock_num\tpar_num\tline_num\tleft\ttop\twidth\theight\tconf\ttext\n'


class ProprietarySmokeTest(unittest.TestCase):
    def test_exact_local_phrase(self):
        row = ('1\t1\t1\t1\t10\t20\t20\t15\t95\tCreate\n'
               '1\t1\t1\t1\t32\t20\t15\t15\t95\tnew\n'
               '1\t1\t1\t1\t50\t20\t25\t15\t95\tvault\n')
        self.assertEqual(phrase_point(HEADER + row, 'Create new vault'), (42, 27))
        self.assertIsNone(phrase_point(HEADER + row, 'Sync account'))
        self.assertIsNone(phrase_point(HEADER + row.replace('95\tvault', '20\tvault'), 'Create new vault'))

    def test_launcher_resolution(self):
        self.assertEqual(launch_component('priority=0\nmd.obsidian/.Launcher\n'), 'md.obsidian/.Launcher')
        self.assertIsNone(launch_component('com.other/.Launcher\n'))
        self.assertIsNone(launch_component('md.obsidian/.One\nmd.obsidian/.Two\n'))
        self.assertEqual(launch_status('Starting...\nStatus: ok\n'), 'ok')
        self.assertEqual(launch_status('Error type 3\n'), 'error')

    def test_platform_symbols(self):
        raw = ('NoSuchMethodError: No virtual method measure(I)V in class Landroid/view/View;\n'
               'No static method foo()V in class Lsecret/private/App;\n'
               'No static field FLAG of type I in class Landroid/view/View; secret=ignored\n'
               'No instance field secret of type I in class Lprivate/App;\n'
               'Failed resolution of: Ljava/util/Example;\n'
               'Failed resolution of: Lsecret/private/App;\n')
        self.assertEqual(platform_symbols(raw), ['android.view.View#FLAG', 'android.view.View#measure', 'java.util.Example'])

    def test_platform_crash_only_owned_symbols(self):
        raw = (
            'JNI CallVoidMethod called with pending exception android.content.res.Resources$NotFoundException: SECRET\n'
            'JNI CallVoidMethod called with pending exception private.AppException: SECRET\n'
            '  native: #14 pc 0000055911  /usr/lib64/onii-atl/lib/java/dex/android_translation_layer/natives/libtranslation_layer_main.so (offset 48000) (root_changed_cb+368)\n'
            '  native: #15 pc 0000005555  /private/SECRET.so (offset 48000) (secret_method+1)\n'
            '  native: #16 pc 0000005555  /usr/lib64/onii-atl/lib/art/libart.so (offset 1e1000) (_ZN3art7Runtime5AbortEPKc+1715)\n'
            'Fatal signal 6 (SIGABRT), code -6\n')
        result = platform_crash(raw)
        self.assertEqual(result['signals'], ['6'])
        self.assertEqual(result['pending_platform_exceptions'],
                         ['CallVoidMethod:android.content.res.Resources$NotFoundException'])
        self.assertEqual(result['owned_native_frames'],
                         ['libtranslation_layer_main.so:root_changed_cb', 'libart.so:_ZN3art7Runtime5AbortEPKc'])
        self.assertNotIn('SECRET', str(result))
        self.assertNotIn('secret_method', str(result))
        self.assertNotIn('private.AppException', str(result))

    def test_classification_does_not_return_raw_app_fields(self):
        result = classify('NoSuchMethodError proprietary.class.name secret=https://example.com/token\n'
                          'UnsupportedOperationException private_data\n')
        self.assertEqual(result['missing_method'], 1)
        self.assertEqual(result['unsupported_operation'], 1)
        self.assertTrue(all(isinstance(value, int) for value in result.values()))
        self.assertNotIn('secret', str(result))
        self.assertNotIn('proprietary', str(result))


if __name__ == '__main__':
    unittest.main()
