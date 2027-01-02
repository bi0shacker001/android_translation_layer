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
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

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
		if (Build.VERSION.SDK_INT >= 29) {
			try {
				root.addView(ProbePublicRenderNode.visual(this), new LinearLayout.LayoutParams(-1, 100));
			} catch (LinkageError unavailable) {
				// The explicit API check below records a missing class without preventing
				// the rest of the portable activity from running on older ATL builds.
			}
		}
		int tintResource = getResources().getIdentifier("atl_probe_tinted_shape", "drawable", getPackageName());
		if (tintResource != 0) {
			View tinted = new View(this);
			tinted.setBackground(getDrawable(tintResource));
			root.addView(tinted, new LinearLayout.LayoutParams(80, 40));
		}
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
		check("color_long", new Check() {
			@Override
			public boolean run() {
				return ProbeModernServices.colorLong();
			}
		});
		check("webview_loader", new Check() {
			@Override
			public boolean run() throws Exception {
				return ProbeModernServices.webViewLoader();
			}
		});
		check("button_style", new Check() {
			@Override
			public boolean run() {
				// This is an uncustomized Button: the Android default theme must supply
				// both background and visible foreground text rather than mixing themes.
				return input.getBackground() != null && (input.getCurrentTextColor() >>> 24) != 0;
			}
		});
		if (Build.VERSION.SDK_INT >= 28)
			check("menu_group_divider", new Check() {
				@Override
				public boolean run() {
					android.view.Menu menu = new android.widget.PopupMenu(
							ProbePortableActivity.this, input).getMenu();
					android.view.MenuItem first = menu.add(1, 101, 0, "First");
					menu.setGroupDividerEnabled(true);
					android.view.MenuItem second = menu.add(2, 102, 1, "Second");
					menu.setGroupDividerEnabled(false);
					return menu.size() == 2 && menu.findItem(101) == first
							&& menu.findItem(102) == second;
				}
			});
		if (Build.VERSION.SDK_INT >= 34)
			check("system_color_ids", new Check() {
				@Override
				public boolean run() {
					android.content.res.Resources r = getResources();
					int id = android.R.color.system_surface_bright_dark;
					int old = android.R.color.white;
					int privateId = r.getIdentifier("notification_action_list_background_color",
							"color", "android");
					return id == 0x0106009e && r.getIdentifier("system_surface_bright_dark",
							"color", "android") == id
							&& "system_surface_bright_dark".equals(r.getResourceEntryName(id))
							&& (r.getColor(id, getTheme()) >>> 24) == 255
							&& r.getColorStateList(id, getTheme()).getDefaultColor() == r.getColor(id, getTheme())
							&& r.getColor(old, getTheme()) == android.graphics.Color.WHITE
							&& (privateId == 0 || (privateId != id && "notification_action_list_background_color"
									.equals(r.getResourceEntryName(privateId))));
				}
			});
		check("window_gravity", new Check() {
			@Override
			public boolean run() {
				android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams();
				if (lp.gravity != android.view.Gravity.NO_GRAVITY)
					return false;
				lp.gravity = android.view.Gravity.BOTTOM;
				if (lp.gravity != android.view.Gravity.BOTTOM)
					return false;
				int old = getWindow().getAttributes().gravity;
				int requested = android.view.Gravity.BOTTOM | android.view.Gravity.END;
				try {
					getWindow().setGravity(requested);
					return getWindow().getAttributes().gravity == requested;
				} finally {
					getWindow().setGravity(old);
				}
			}
		});
		if (Build.VERSION.SDK_INT >= 31)
			check("ui_context", new Check() {
				@Override
				public boolean run() {
					Context app = getApplicationContext();
					android.content.res.Configuration config = new android.content.res.Configuration(
							getResources().getConfiguration());
					return isUiContext() && getBaseContext().isUiContext() && !app.isUiContext()
							&& new android.content.ContextWrapper(ProbePortableActivity.this).isUiContext()
							&& !new android.content.ContextWrapper(app).isUiContext()
							&& !new android.content.ContextWrapper(null).isUiContext()
							&& createConfigurationContext(config).isUiContext()
							&& !app.createConfigurationContext(config).isUiContext()
							&& !createDisplayContext(getWindowManager().getDefaultDisplay()).isUiContext();
				}
			});
		if (Build.VERSION.SDK_INT >= 30)
			check("accessibility_action", new Check() {
				@Override
				public boolean run() {
					android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction press =
							android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_PRESS_AND_HOLD;
					android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction custom =
							new android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(press.getId(), "Hold");
					android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction scroll =
							android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP;
					return press.getId() == 0x0102004a && custom.getId() == press.getId()
							&& "Hold".contentEquals(custom.getLabel()) && press.equals(custom)
							&& press.hashCode() == custom.hashCode() && !press.equals(scroll)
							&& scroll.getId() == 0x01020038;
				}
			});
		check("periodic_flex", new Check() {
			@Override
			public boolean run() {
				return ProbeModernServices.periodicFlex(ProbePortableActivity.this);
			}
		});
		if (Build.VERSION.SDK_INT >= 33)
			check("back_registered", new Check() {
				@Override
				public boolean run() {
					return registerBackProbe();
				}
			});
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
					return ProbePublicRenderNode.check();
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
				reportViewDispatcher();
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

	private void reportViewDispatcher() {
		if (Build.VERSION.SDK_INT < 33)
			return;
		check("back_view_dispatcher", new Check() {
			@Override
			public boolean run() {
				final OnBackInvokedDispatcher supplied = getOnBackInvokedDispatcher();
				LinearLayout customAncestor = new LinearLayout(ProbePortableActivity.this) {
					@Override
					public OnBackInvokedDispatcher findOnBackInvokedDispatcherForChild(View child, View requester) {
						return supplied;
					}
				};
				View detachedChild = new View(ProbePortableActivity.this);
				boolean detachedNull = detachedChild.findOnBackInvokedDispatcher() == null;
				customAncestor.addView(detachedChild);
				boolean attached = input.isAttachedToWindow();
				boolean found = input.findOnBackInvokedDispatcher() != null;
				boolean ancestorFound = detachedChild.findOnBackInvokedDispatcher() == supplied;
				report("back_view_detail", "INFO", "attached=" + attached + " owner=" + found
						+ " detachedNull=" + detachedNull + " ancestor=" + ancestorFound);
				return attached && found && detachedNull && ancestorFound;
			}
		});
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

	private boolean registerBackProbe() {
		final OnBackInvokedDispatcher dispatcher = getOnBackInvokedDispatcher();
		if (dispatcher == null)
			return false;
		dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, new OnBackInvokedCallback() {
			@Override
			public void onBackInvoked() {
				report("back_default", "PASS", "default callback reached");
				second.setText("Default back received");
			}
		});
		dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, new OnBackInvokedCallback() {
			@Override
			public void onBackInvoked() {
				report("back_overlay", "PASS", "overlay callback reached and removed");
				second.setText("Overlay back received");
				dispatcher.unregisterOnBackInvokedCallback(this);
			}
		});
		return true;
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

}
