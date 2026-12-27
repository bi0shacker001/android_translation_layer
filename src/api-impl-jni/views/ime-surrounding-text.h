/* SPDX-License-Identifier: GPL-3.0-only */
#ifndef ATL_IME_SURROUNDING_TEXT_H
#define ATL_IME_SURROUNDING_TEXT_H

#include <glib.h>

static inline gchar *ime_surrounding_to_utf8(const gunichar2 *text, glong length)
{
	return g_utf16_to_utf8(text, length, NULL, NULL, NULL);
}

static inline gchar *ime_surrounding_join(const gchar *before, const gchar *after,
                                          gint *cursor_index)
{
	*cursor_index = strlen(before);
	return g_strconcat(before, after, NULL);
}

#endif
