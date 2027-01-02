# SPDX-License-Identifier: GPL-3.0-only
import unittest
from differential import parse_ocr, redact_trace

HEADER = 'left\ttop\twidth\theight\tconf\ttext\n'


class DifferentialTest(unittest.TestCase):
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

if __name__ == '__main__':
    unittest.main()
