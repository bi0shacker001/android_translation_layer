/* SPDX-License-Identifier: GPL-3.0-only */
#include "../../src/api-impl-jni/views/ime-surrounding-text.h"

static void check_surrounding(const gunichar2 *before, glong before_length,
                              const gunichar2 *after, glong after_length,
                              const gchar *expected, gint expected_cursor)
{
	g_autofree gchar *before_utf8 = ime_surrounding_to_utf8(before, before_length);
	g_autofree gchar *after_utf8 = ime_surrounding_to_utf8(after, after_length);
	g_assert_nonnull(before_utf8);
	g_assert_nonnull(after_utf8);

	gint cursor;
	g_autofree gchar *text = ime_surrounding_join(before_utf8, after_utf8, &cursor);
	g_assert_true(g_utf8_validate(text, -1, NULL));
	g_assert_cmpstr(text, ==, expected);
	g_assert_cmpint(cursor, ==, expected_cursor);
}

int main(void)
{
	const gunichar2 before[] = { 'A', 0xd83d, 0xde42 };
	const gunichar2 after[] = { 0x00e9, 'Z' };
	check_surrounding(before, G_N_ELEMENTS(before), after, G_N_ELEMENTS(after),
	                  "A\xf0\x9f\x99\x82\xc3\xa9Z", 5);

	const gunichar2 ascii_before[] = { 'A', 'B' };
	const gunichar2 ascii_after[] = { 'C', 'D' };
	check_surrounding(ascii_before, G_N_ELEMENTS(ascii_before),
	                  ascii_after, G_N_ELEMENTS(ascii_after), "ABCD", 2);
	g_print("IME surrounding-text UTF-8 and cursor offsets passed\n");
	return 0;
}
