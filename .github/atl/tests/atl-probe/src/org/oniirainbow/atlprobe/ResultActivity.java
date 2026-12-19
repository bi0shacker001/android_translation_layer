// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.app.Activity;
import android.os.Bundle;

/** Returns RESULT_OK at once, for the activity_for_result check. */
public class ResultActivity extends Activity {
	@Override
	protected void onCreate(Bundle state) {
		super.onCreate(state);
		setResult(RESULT_OK);
		finish();
	}
}
