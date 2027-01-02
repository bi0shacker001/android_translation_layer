// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcelable;

/** Regression for the public API 33 typed Parcelable lookup and Intent forwarding. */
final class ProbeTypedParcelable {
	private ProbeTypedParcelable() {}

	static boolean check() {
		Bundle value = new Bundle();
		value.putString("value", "typed parcelable");
		Bundle outer = new Bundle();
		outer.putParcelable("value", value);
		outer.putParcelable(null, value);
		outer.putParcelable("null", null);
		outer.putString("wrong", "text");
		if (outer.getParcelable("value", Bundle.class) != value
				|| outer.getParcelable("value", Parcelable.class) != value
				|| outer.getParcelable("value", Object.class) != value
				|| outer.getParcelable(null, Bundle.class) != value
				|| outer.getParcelable("missing", Bundle.class) != null
				|| outer.getParcelable("null", Bundle.class) != null
				|| outer.getParcelable("wrong", Bundle.class) != null
				|| outer.getParcelable("value", Uri.class) != null
				|| outer.getParcelable("value") != value)
			return false;
		try {
			outer.getParcelable("missing", null);
			return false;
		} catch (NullPointerException expected) {
			// A null class token is rejected even for a missing key.
		}
		Intent intent = new Intent();
		intent.putExtra("value", (Parcelable) value);
		return intent.getParcelableExtra("value", Bundle.class) == value
				&& intent.getParcelableExtra("value", Object.class) == value
				&& intent.getParcelableExtra("missing", Bundle.class) == null
				&& intent.getParcelableExtra("value", Uri.class) == null
				&& intent.getParcelableExtra("value") == value;
	}
}
