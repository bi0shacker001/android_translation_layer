# SPDX-License-Identifier: GPL-3.0-only
import unittest
from proprietary_smoke import classify, phrase_point

HEADER = 'page_num\tblock_num\tpar_num\tline_num\tleft\ttop\twidth\theight\tconf\ttext\n'


class ProprietarySmokeTest(unittest.TestCase):
    def test_exact_local_phrase(self):
        row = ('1\t1\t1\t1\t10\t20\t20\t15\t95\tCreate\n'
               '1\t1\t1\t1\t32\t20\t15\t15\t95\tnew\n'
               '1\t1\t1\t1\t50\t20\t25\t15\t95\tvault\n')
        self.assertEqual(phrase_point(HEADER + row, 'Create new vault'), (42, 27))
        self.assertIsNone(phrase_point(HEADER + row, 'Sync account'))
        self.assertIsNone(phrase_point(HEADER + row.replace('95\tvault', '20\tvault'), 'Create new vault'))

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
