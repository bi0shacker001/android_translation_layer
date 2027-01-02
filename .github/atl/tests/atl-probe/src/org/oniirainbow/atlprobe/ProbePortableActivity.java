// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Parcel;
import android.util.Log;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/** A public-API fixture shared by an isolated Android reference and ATL. */
public class ProbePortableActivity extends Activity {
	private LinearLayout root;
	private TextView first;
	private TextView second;
	private Button input;
	private boolean layoutReported;

	private interface Check {
		boolean run() throws Exception;
	}

	private void report(String id, String result, String detail) {
		Log.i("ATLPORTABLE", id + " " + result + " " + detail.replace('\n', ' '));
	}

	private void check(String id, Check callback) {
		try {
			report(id, callback.run() ? "PASS" : "FAIL", "observed API result");
		} catch (Throwable t) {
			report(id, "FAIL", t.getClass().getName() + ": " + t.getMessage());
		}
	}

	@Override
	protected void onCreate(Bundle state) {
		super.onCreate(state);
		root = new LinearLayout(this);
		root.setOrientation(LinearLayout.VERTICAL);
		root.setPadding(24, 24, 24, 24);
		first = new TextView(this);
		first.setText("Portable Android API probe");
		first.setTextSize(24);
		second = new TextView(this);
		second.setText("Layout row two");
		second.setTextSize(20);
		input = new Button(this);
		input.setText("Check");
		input.setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View view) {
				testInput();
			}
		});
		root.addView(first);
		root.addView(second);
		root.addView(input);
		setContentView(root);

		report("environment", "INFO", "SDK_INT=" + Build.VERSION.SDK_INT
				+ " ABI=" + Build.SUPPORTED_ABIS[0]);
		check("parcel", new Check() {
			@Override
			public boolean run() throws Exception {
				Parcel p = Parcel.obtain();
				try {
					Bundle b = new Bundle();
					b.putString("text", "portable");
					b.putInt("number", 42);
					p.writeBundle(b);
					p.setDataPosition(0);
					Bundle result = p.readBundle(getClassLoader());
					return result != null && "portable".equals(result.getString("text"))
							&& result.getInt("number") == 42;
				} finally {
					p.recycle();
				}
			}
		});
		if (Build.VERSION.SDK_INT >= 34)
			check("job_namespaces", new Check() {
				@Override
				public boolean run() {
					return ProbeModernServices.jobNamespaces(ProbePortableActivity.this);
				}
			});
		if (Build.VERSION.SDK_INT >= 33)
			check("package_info_flags", new Check() {
				@Override
				public boolean run() throws Exception {
					return ProbeModernServices.packageFlags(ProbePortableActivity.this);
				}
			});
		if (Build.VERSION.SDK_INT >= 33)
			check("typed_parcelable", new Check() {
				@Override
				public boolean run() {
					return ProbeTypedParcelable.check();
				}
			});
		else
			report("typed_parcelable", "SKIP", "API 33 required");
		check("private_file", new Check() {
			@Override
			public boolean run() throws Exception {
				File file = new File(getFilesDir(), "portable-probe.txt");
				try {
					try (FileOutputStream out = new FileOutputStream(file)) {
						out.write(new byte[]{12, 34, 56});
					}
					try (FileInputStream in = new FileInputStream(file)) {
						return in.read() == 12 && in.read() == 34 && in.read() == 56 && in.read() == -1;
					}
				} finally {
					file.delete();
				}
			}
		});
		if (Build.VERSION.SDK_INT >= 29)
			check("render_node_public", new Check() {
				@Override
				public boolean run() {
					return RenderNodeTest.run();
				}
			});
		else
			report("render_node_public", "SKIP", "API 29 required");

		root.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
			@Override
			public void onGlobalLayout() {
				if (first.getHeight() <= 0 || second.getHeight() <= 0)
					return;
				root.getViewTreeObserver().removeOnGlobalLayoutListener(this);
				reportLayout();
			}
		});
		new Handler().postDelayed(new Runnable() {
			@Override
			public void run() {
				reportLayout();
			}
		}, 5000);
	}

	@Override
	protected void onResume() {
		super.onResume();
		report("resume", "PASS", "onResume ran");
		// Clipboard reads must be made while the app owns focus. The button checks
		// the clipboard alongside a real input event; no host clipboard is retained.
	}

	private void reportLayout() {
		if (layoutReported)
			return;
		layoutReported = true;
		check("layout", new Check() {
			@Override
			public boolean run() throws Exception {
				int[] a = new int[2];
				int[] b = new int[2];
				first.getLocationOnScreen(a);
				second.getLocationOnScreen(b);
				return first.getHeight() > 0 && second.getHeight() > 0
						&& b[1] >= a[1] + first.getHeight();
			}
		});
	}

	private void testInput() {
		input.setText("Input received");
		report("input", "PASS", "button click listener reached");
		check("clipboard", new Check() {
			@Override
			public boolean run() throws Exception {
				ClipboardManager manager = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
				ClipData expected = ClipData.newPlainText("portable", "synthetic clipboard content");
				manager.setPrimaryClip(expected);
				ClipData actual = manager.getPrimaryClip();
				return actual != null && actual.getItemCount() == 1
						&& "synthetic clipboard content".contentEquals(actual.getItemAt(0).getText());
			}
		});
	}

	/** Keep API-29-specific references in a separate class so a missing class is
	 * reported as a failed check instead of preventing the rest of the fixture. */
	private static final class RenderNodeTest {
		static boolean run() {
			android.graphics.RenderNode node = new android.graphics.RenderNode("portable");
			node.setPosition(30, 70, 130, 120);
			node.setTranslationX(3f);
			node.setTranslationY(-8f);
			node.offsetLeftAndRight(5);
			node.offsetTopAndBottom(10);
			if (node.getLeft() != 35 || node.getTop() != 80 || node.getRight() != 135
					|| node.getBottom() != 130 || node.getTranslationX() != 3f
					|| node.getTranslationY() != -8f)
				return false;
			android.graphics.RecordingCanvas canvas = node.beginRecording(100, 50);
			canvas.drawColor(0xff224466);
			node.endRecording();
			return node.hasDisplayList();
		}
	}
}
