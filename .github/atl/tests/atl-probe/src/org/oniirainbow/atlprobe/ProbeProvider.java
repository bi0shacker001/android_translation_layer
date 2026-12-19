// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

/** Answers one row, for the provider_query check. */
public class ProbeProvider extends ContentProvider {
	@Override
	public boolean onCreate() {
		return true;
	}

	@Override
	public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
		MatrixCursor c = new MatrixCursor(new String[] {"value"});
		c.addRow(new Object[] {"from provider"});
		return c;
	}

	@Override
	public String getType(Uri uri) {
		return "vnd.android.cursor.dir/vnd.atlprobe.item";
	}

	@Override
	public Uri insert(Uri uri, ContentValues values) {
		return null;
	}

	@Override
	public int delete(Uri uri, String selection, String[] args) {
		return 0;
	}

	@Override
	public int update(Uri uri, ContentValues values, String selection, String[] args) {
		return 0;
	}
}
