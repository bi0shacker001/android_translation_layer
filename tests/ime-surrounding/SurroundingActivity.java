package org.atltest.surrounding;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.text.InputType;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;

public final class SurroundingActivity extends Activity {
	@Override
	protected void onCreate(Bundle state) {
		super.onCreate(state);
		Button editor = new Button(this) {
			@Override
			public InputConnection onCreateInputConnection(EditorInfo info) {
				info.inputType = InputType.TYPE_CLASS_TEXT;
				return new BaseInputConnection(this, true) {
					@Override
					public CharSequence getTextBeforeCursor(int length, int flags) {
						return "A\uD83D\uDE42";
					}

					@Override
					public CharSequence getTextAfterCursor(int length, int flags) {
						return "\u00E9Z";
					}
				};
			}
		};
		editor.setText("Activate fixture input connection");
		editor.setOnClickListener(view -> {
			InputMethodManager manager =
					(InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
			manager.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT);
		});
		setContentView(editor);
	}
}
