// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.os.Build;
import android.os.SystemClock;
import android.util.Rational;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Display, windows and tablet mode (tracker#1019 P9).
 * config_rotation: asking for the other orientation letterboxes the window and delivers
 * onConfigurationChanged with the new orientation; asking for none puts it back.
 * window_pip: picture-in-picture can be entered and left, and the activity reports it.
 */
final class ProbeConfig {
	private ProbeConfig() {}

	/** A 1x1 view in the decor view that records configuration changes. */
	static final class Watcher extends View {
		volatile CountDownLatch changed = new CountDownLatch(1);
		volatile Configuration last;

		Watcher(Context context) {
			super(context);
		}

		@Override
		protected void onConfigurationChanged(Configuration config) {
			super.onConfigurationChanged(config);
			last = new Configuration(config);
			changed.countDown();
		}
	}

	static void run(final ProbeActivity a) {
		a.check("config_rotation", new ProbeActivity.Check() {
			public String run() throws Throwable {
				final Watcher watcher = new Watcher(a);
				a.runOnMain(new Runnable() {
					public void run() {
						((ViewGroup)a.getWindow().getDecorView()).addView(watcher, new ViewGroup.LayoutParams(1, 1));
					}
				});
				try {
					Display d = a.getWindowManager().getDefaultDisplay();
					int w0 = d.getWidth(), h0 = d.getHeight();
					final boolean to_portrait = w0 >= h0;
					final int want = to_portrait ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
					int expect = to_portrait ? Configuration.ORIENTATION_PORTRAIT : Configuration.ORIENTATION_LANDSCAPE;
					a.runOnMain(new Runnable() {
						public void run() {
							a.setRequestedOrientation(want);
						}
					});
					if (!watcher.changed.await(5, TimeUnit.SECONDS))
						return "FAIL:no onConfigurationChanged within 5 s after asking for " + (to_portrait ? "portrait" : "landscape") + " in a " + w0 + "x" + h0 + " window";
					Configuration c = watcher.last;
					int w1 = d.getWidth(), h1 = d.getHeight();
					if (c.orientation != expect)
						return "FAIL:orientation " + c.orientation + ", expected " + expect;
					if (to_portrait ? w1 >= h1 : h1 >= w1)
						return "FAIL:display still " + w1 + "x" + h1;

					watcher.changed = new CountDownLatch(1);
					a.runOnMain(new Runnable() {
						public void run() {
							a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
						}
					});
					if (!watcher.changed.await(5, TimeUnit.SECONDS))
						return "FAIL:no onConfigurationChanged when the orientation request was dropped";
					int w2 = d.getWidth(), h2 = d.getHeight();
					if (w2 != w0 || h2 != h0)
						return "FAIL:back to " + w2 + "x" + h2 + ", expected " + w0 + "x" + h0;
					return w0 + "x" + h0 + " -> " + w1 + "x" + h1 + " (" + (to_portrait ? "portrait" : "landscape") + ") -> " + w2 + "x" + h2 + " sw" + c.smallestScreenWidthDp + "dp";
				} finally {
					a.runOnMain(new Runnable() {
						public void run() {
							((ViewGroup)a.getWindow().getDecorView()).removeView(watcher);
						}
					});
				}
			}
		});

		a.check("window_pip", new ProbeActivity.Check() {
			public String run() throws Throwable {
				if (Build.VERSION.SDK_INT < 26)
					return "SKIP:needs API 26";
				final boolean[] entered = new boolean[1];
				a.runOnMain(new Runnable() {
					public void run() {
						entered[0] = a.enterPictureInPictureMode(new PictureInPictureParams.Builder().setAspectRatio(new Rational(16, 9)).build());
					}
				});
				if (!entered[0])
					return "FAIL:enterPictureInPictureMode returned false";
				if (!waitFor(a, true))
					return "FAIL:isInPictureInPictureMode not true within 5 s";
				boolean multi = a.isInMultiWindowMode();
				// apps cannot leave picture-in-picture themselves; use ATL's own hook in place of the person's click
				Class.forName("android.view.Display").getMethod("atlExitPictureInPicture").invoke(null);
				if (!waitFor(a, false))
					return "FAIL:still in picture-in-picture 5 s after leaving";
				if (!multi)
					return "FAIL:isInMultiWindowMode false while in picture-in-picture";
				return "entered and left; multi-window while small";
			}
		});
	}

	private static boolean waitFor(ProbeActivity a, boolean pip) throws InterruptedException {
		long end = SystemClock.uptimeMillis() + 5000;
		while (SystemClock.uptimeMillis() < end) {
			if (a.isInPictureInPictureMode() == pip)
				return true;
			Thread.sleep(100);
		}
		return false;
	}
}
