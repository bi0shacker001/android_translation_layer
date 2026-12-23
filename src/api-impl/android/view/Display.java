package android.view;

import android.app.Activity;
import android.app.Application;
import android.atl.ATLAppSettings;
import android.atl.ATLLoadedApp;
import android.atl.annotation.Export;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * The app's display. On ATL the "display" an app sees is its window: width and height are the
 * window's content area (or the letterbox inside it), and the configuration follows the window.
 *
 * Display, rotation and tablet mode (tracker#1019 P9): src/api-impl-jni/display/atl_display.c
 * watches the GtkWindow and calls {@link #onWindowStateChanged}; this class works out the
 * Android configuration (orientation, screen size, smallest width, keyboard state in tablet
 * mode, density override), updates the resources and delivers onConfigurationChanged to the
 * activities, their views and the application. Activities are not recreated on a change.
 */
@Export
public final class Display {
	private static final String TAG = "ATLDisplay";

	// the app's area in pixels (window content area, or the letterbox inside it)
	public static int window_width = 960;
	public static int window_height = 540;

	// the window's content area before any letterbox
	private static int raw_width = 960;
	private static int raw_height = 540;
	private static int rotation = 0; // Surface.ROTATION_*
	private static boolean tablet_mode = false;
	private static boolean maximized = false;
	private static boolean fullscreen = false;
	private static boolean pip = false;
	private static float refresh_rate = 60;
	private static long native_window = 0;

	// per-app settings (_registry_/<package>.settings.json, doc/PackageState.md) and test switches
	private static boolean settings_loaded = false;
	private static int density_override = 0;
	private static int resolution_width = 0;
	private static int resolution_height = 0;
	private static boolean resolution_fill = false;
	private static int frame_cap = 0;
	private static boolean fps_counter = false;

	// keyboard fields as the app started, restored when tablet mode ends
	private static Configuration baseline = null;
	private static boolean last_multi_window = false;
	private static boolean have_state = false;

	private static final List<WeakReference<Window>> windows = new ArrayList<>();
	private static Handler main_handler;
	private static boolean update_posted = false;

	private static long fps_window_start = 0;
	private static int fps_frames = 0;

	/* ---- the Display object apps see ---- */

	public void getMetrics(DisplayMetrics outMetrics) {
		outMetrics.widthPixels = window_width;
		outMetrics.heightPixels = window_height;
		applyDensity(outMetrics);
	}

	public void getRealMetrics(DisplayMetrics outMetrics) {
		outMetrics.widthPixels = raw_width;
		outMetrics.heightPixels = raw_height;
		applyDensity(outMetrics);
	}

	public int getWidth() {
		return window_width;
	}

	public int getHeight() {
		return window_height;
	}

	public int getRawWidth() {
		return raw_width;
	}

	public int getRawHeight() {
		return raw_height;
	}

	public int getRotation() {
		return rotation;
	}

	public int getOrientation() {
		return rotation;
	}

	public float getRefreshRate() {
		return effectiveRefreshRate();
	}

	public long getAppVsyncOffsetNanos() {
		return 0; // what else would we return here?
	}

	public int getDisplayId() {
		return 0;
	}

	public long getPresentationDeadlineNanos() {
		return 0; // what else...
	}

	public void getSize(Point size) {
		size.set(getWidth(), getHeight());
	}

	public void getRealSize(Point size) {
		size.set(raw_width, raw_height);
	}

	public void getRectSize(Rect rect) {
		rect.set(0, 0, getWidth(), getHeight());
	}

	public DisplayCutout getCutout() {
		return DisplayCutout.NO_CUTOUT;
	}

	public Display.Mode getMode() {
		return new Display.Mode();
	}

	public static final class Mode {

		public int getModeId() {
			return 1;
		}

		public int getPhysicalWidth() {
			return raw_width;
		}

		public int getPhysicalHeight() {
			return raw_height;
		}

		public float getRefreshRate() {
			return effectiveRefreshRate();
		}

		public float[] getAlternativeRefreshRates() {
			return new float[0];
		}
	}

	public Mode[] getSupportedModes() {
		return new Mode[] {getMode()};
	}

	public float[] getSupportedRefreshRates() {
		return new float[] {effectiveRefreshRate()};
	}

	/* ---- frame rate (used by Choreographer) ---- */

	/** The display's refresh rate, lowered to the app's frame cap when one is set. */
	public static float effectiveRefreshRate() {
		if (frame_cap > 0 && frame_cap < refresh_rate)
			return frame_cap;
		return refresh_rate;
	}

	/** Shortest time between two frames the app may be driven at, in ms (0: no cap). */
	public static long minFrameDelayMillis() {
		return frame_cap > 0 ? (long)Math.ceil(1000.0 / frame_cap) : 0;
	}

	/** Called by Choreographer for every frame; drives the FPS counter. */
	public static void onFrame() {
		if (!fps_counter || native_window == 0)
			return;
		long now = SystemClock.uptimeMillis();
		if (fps_window_start == 0)
			fps_window_start = now;
		fps_frames++;
		if (now - fps_window_start >= 1000) {
			int fps = (int)Math.round(fps_frames * 1000.0 / (now - fps_window_start));
			fps_frames = 0;
			fps_window_start = now;
			native_set_fps(native_window, fps);
		}
	}

	/* ---- multi-window and picture-in-picture (used by Activity) ---- */

	public static boolean isInMultiWindowMode() {
		return pip || !(maximized || fullscreen);
	}

	public static boolean isInPictureInPictureMode() {
		return pip;
	}

	/** Shrinks the window to a picture-in-picture window. Returns false when there is no window yet. */
	public static boolean enterPictureInPicture(int aspect_num, int aspect_den) {
		if (native_window == 0)
			return false;
		native_set_pip(native_window, true, aspect_num, aspect_den);
		return true;
	}

	/** Not an SDK API: puts a picture-in-picture window back to its earlier size (ATL's probe uses it). */
	public static void atlExitPictureInPicture() {
		if (native_window != 0)
			native_set_pip(native_window, false, 0, 0);
	}

	/** An activity asked for another orientation; letterbox or un-letterbox on the next turn of the loop. */
	public static void onRequestedOrientationChanged() {
		postUpdate();
	}

	/* ---- calls from atl_display.c and android_view_Window.c ---- */

	static void attachWindow(Window window) {
		synchronized (windows) {
			windows.add(new WeakReference<>(window));
		}
		if (window.native_window != 0)
			native_window = window.native_window;
		if (!settings_loaded) {
			settings_loaded = true;
			loadSettings();
		}
		if (have_state)
			postUpdate(); // a new activity: letterbox for its orientation if it needs one
	}

	static void onWindowStateChanged(long window, int width, int height, boolean is_maximized, boolean is_fullscreen,
	                                 boolean is_pip, int new_rotation, boolean is_tablet, float refresh) {
		native_window = window;
		raw_width = Math.max(width, 1);
		raw_height = Math.max(height, 1);
		maximized = is_maximized;
		fullscreen = is_fullscreen;
		boolean pip_changed = have_state && is_pip != pip;
		pip = is_pip;
		rotation = new_rotation;
		tablet_mode = is_tablet;
		if (refresh > 0)
			refresh_rate = refresh;
		have_state = true;
		update(pip_changed);
	}

	/* ---- internals ---- */

	private static native void native_set_content_box(long window, int width, int height);
	private static native void native_set_pip(long window, boolean on, int aspect_num, int aspect_den);
	private static native void native_set_fps(long window, int fps);

	private static void postUpdate() {
		if (main_handler == null)
			main_handler = new Handler(Looper.getMainLooper());
		if (update_posted)
			return;
		update_posted = true;
		main_handler.post(new Runnable() {
			@Override
			public void run() {
				update_posted = false;
				if (have_state)
					update(false);
			}
		});
	}

	private static void applyDensity(DisplayMetrics metrics) {
		if (density_override <= 0)
			return;
		metrics.densityDpi = density_override;
		metrics.density = density_override / (float)DisplayMetrics.DENSITY_DEFAULT;
		metrics.scaledDensity = metrics.density;
		metrics.xdpi = density_override;
		metrics.ydpi = density_override;
	}

	private static boolean wantsPortrait(int o) {
		return o == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT || o == ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT || o == ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT || o == ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT;
	}

	private static boolean wantsLandscape(int o) {
		return o == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE || o == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE || o == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE || o == ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE;
	}

	private static int requestedOrientation(Activity activity) {
		int o = activity.getRequestedOrientation();
		if (o != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
			return o;
		try {
			ActivityInfo info = activity.getPackageManager().getActivityInfo(activity.getComponentName(), 0);
			if (info != null)
				return info.screenOrientation;
		} catch (Throwable t) {
		}
		return ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
	}

	private static Field create_done_field;
	private static boolean create_done_looked_up;

	// activities still alive, oldest first; an activity counts once its onCreate has returned
	private static List<Activity> liveActivities(List<Window> out_windows) {
		List<Activity> activities = new ArrayList<>();
		if (!create_done_looked_up) {
			create_done_looked_up = true;
			try {
				create_done_field = Activity.class.getDeclaredField("createDone");
				create_done_field.setAccessible(true);
			} catch (Throwable t) {
				create_done_field = null;
			}
		}
		synchronized (windows) {
			for (int i = 0; i < windows.size(); i++) {
				Window w = windows.get(i).get();
				Object cb = w == null ? null : w.getCallback();
				if (w == null || w.native_window == 0 || !(cb instanceof Activity) || ((Activity)cb).isFinishing()) {
					windows.remove(i--);
					continue;
				}
				Activity a = (Activity)cb;
				if (activities.contains(a))
					continue;
				try {
					if (create_done_field != null && !create_done_field.getBoolean(a))
						continue;
				} catch (Throwable t) {
				}
				activities.add(a);
				if (out_windows != null)
					out_windows.add(w);
			}
		}
		return activities;
	}

	private static void computeConfig(Configuration c, int width, int height) {
		int density = density_override > 0 ? density_override : DisplayMetrics.DENSITY_DEVICE;
		if (density <= 0)
			density = DisplayMetrics.DENSITY_DEFAULT;
		int wdp = Math.round(width * (float)DisplayMetrics.DENSITY_DEFAULT / density);
		int hdp = Math.round(height * (float)DisplayMetrics.DENSITY_DEFAULT / density);
		c.screenWidthDp = wdp;
		c.screenHeightDp = hdp;
		c.smallestScreenWidthDp = Math.min(wdp, hdp);
		c.orientation = width > height ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;

		int long_dp = Math.max(wdp, hdp), short_dp = Math.min(wdp, hdp);
		int size;
		if (long_dp >= 960 && short_dp >= 720)
			size = Configuration.SCREENLAYOUT_SIZE_XLARGE;
		else if (long_dp >= 640 && short_dp >= 480)
			size = Configuration.SCREENLAYOUT_SIZE_LARGE;
		else if (long_dp >= 470 && short_dp >= 320)
			size = Configuration.SCREENLAYOUT_SIZE_NORMAL;
		else
			size = Configuration.SCREENLAYOUT_SIZE_SMALL;
		int is_long = ((long_dp * 3) / 5 >= short_dp - 1) ? Configuration.SCREENLAYOUT_LONG_YES : Configuration.SCREENLAYOUT_LONG_NO;
		c.screenLayout = (c.screenLayout & ~(Configuration.SCREENLAYOUT_SIZE_MASK | Configuration.SCREENLAYOUT_LONG_MASK)) | size | is_long;

		if (density_override > 0)
			c.densityDpi = density_override;

		if (tablet_mode) { // keyboard folded away or detached: touch only
			c.touchscreen = Configuration.TOUCHSCREEN_FINGER;
			c.keyboard = Configuration.KEYBOARD_NOKEYS;
			c.keyboardHidden = Configuration.KEYBOARDHIDDEN_YES;
			c.hardKeyboardHidden = Configuration.HARDKEYBOARDHIDDEN_YES;
		} else if (baseline != null) {
			c.touchscreen = baseline.touchscreen;
			c.keyboard = baseline.keyboard;
			c.keyboardHidden = baseline.keyboardHidden;
			c.hardKeyboardHidden = baseline.hardKeyboardHidden;
		}
	}

	private static void update(boolean pip_changed) {
		Configuration config = Context.sys_config;
		if (config == null)
			return;
		if (baseline == null)
			baseline = new Configuration(config);

		List<Window> live_windows = new ArrayList<>();
		List<Activity> activities = liveActivities(live_windows);
		Activity top = activities.isEmpty() ? null : activities.get(activities.size() - 1);

		// the app's area: the whole window, or a letterbox for an app locked to the other orientation
		int box_w = raw_width, box_h = raw_height;
		if (!pip) {
			int o = top != null ? requestedOrientation(top) : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
			if (wantsPortrait(o) && raw_width > raw_height) {
				box_w = Math.max(1, Math.round(raw_height * (float)raw_height / raw_width));
			} else if (wantsLandscape(o) && raw_height > raw_width) {
				box_h = Math.max(1, Math.round(raw_width * (float)raw_width / raw_height));
			} else if (resolution_width > 0 && resolution_height > 0 && !resolution_fill) {
				// fixed resolution, fitted into the window at its own aspect ratio
				float scale = Math.min(1f, Math.min(raw_width / (float)resolution_width, raw_height / (float)resolution_height));
				box_w = Math.max(1, Math.round(resolution_width * scale));
				box_h = Math.max(1, Math.round(resolution_height * scale));
			}
		}
		boolean boxed = box_w != raw_width || box_h != raw_height;
		if (native_window != 0)
			native_set_content_box(native_window, boxed ? box_w : 0, boxed ? box_h : 0);
		window_width = box_w;
		window_height = box_h;

		Configuration old_config = new Configuration(config);
		computeConfig(config, box_w, box_h);
		int changes = old_config.diff(config);

		boolean multi_window = isInMultiWindowMode();
		boolean multi_window_changed = multi_window != last_multi_window;
		last_multi_window = multi_window;

		if (changes != 0) {
			DisplayMetrics metrics = new DisplayMetrics();
			metrics.setToDefaults();
			applyDensity(metrics);
			IdentityHashMap<Resources, Boolean> done = new IdentityHashMap<>();
			Application app = null;
			try {
				app = ATLLoadedApp.getPrimaryApplication().getApplication();
				updateResources(app.getResources(), config, metrics, done);
			} catch (Throwable t) {
				Log.w(TAG, "could not update the application's resources: " + t);
			}
			for (Activity a : activities)
				updateResources(a.getResources(), config, metrics, done);

			for (int i = 0; i < activities.size(); i++) {
				Activity a = activities.get(i);
				try {
					a.onConfigurationChanged(new Configuration(config));
				} catch (Throwable t) {
					Log.e(TAG, "onConfigurationChanged threw in " + a, t);
				}
				View decor = live_windows.get(i).getDecorView();
				if (decor != null) {
					dispatchToViews(decor, config);
					decor.requestLayout();
				}
			}
			if (app != null) {
				try {
					app.onConfigurationChanged(new Configuration(config));
				} catch (Throwable t) {
					Log.e(TAG, "Application.onConfigurationChanged threw", t);
				}
			}
		}

		if (multi_window_changed) {
			for (Activity a : activities) {
				try {
					a.onMultiWindowModeChanged(multi_window, new Configuration(config));
				} catch (Throwable t) {
					Log.e(TAG, "onMultiWindowModeChanged threw in " + a, t);
				}
			}
		}
		if (pip_changed && top != null) {
			try {
				top.onPictureInPictureModeChanged(pip, new Configuration(config));
			} catch (Throwable t) {
				Log.e(TAG, "onPictureInPictureModeChanged threw in " + top, t);
			}
		}
	}

	private static void updateResources(Resources res, Configuration config, DisplayMetrics metrics, IdentityHashMap<Resources, Boolean> done) {
		if (res == null || done.containsKey(res))
			return;
		done.put(res, Boolean.TRUE);
		try {
			res.updateConfiguration(config, metrics);
		} catch (Throwable t) {
			Log.w(TAG, "could not update resources: " + t);
		}
	}

	private static void dispatchToViews(View view, Configuration config) {
		try {
			view.onConfigurationChanged(new Configuration(config));
		} catch (Throwable t) {
			Log.e(TAG, "View.onConfigurationChanged threw in " + view, t);
		}
		if (view instanceof ViewGroup) {
			ViewGroup group = (ViewGroup)view;
			for (int i = 0; i < group.getChildCount(); i++)
				dispatchToViews(group.getChildAt(i), config);
		}
	}

	private static int envInt(String name) {
		try {
			String v = System.getenv(name);
			return v == null || v.isEmpty() ? -1 : Integer.parseInt(v.trim());
		} catch (Throwable t) {
			return -1;
		}
	}

	// the app's display settings from P12's reader (_registry_/<package>.settings.json, doc/PackageState.md)
	private static void loadSettings() {
		try {
			ATLAppSettings settings = ATLAppSettings.current();
			density_override = Math.max(0, settings.density());
			frame_cap = Math.max(0, settings.frameCap());
			fps_counter = settings.fpsCounter();
			resolution_width = Math.max(0, settings.resolutionWidth());
			resolution_height = Math.max(0, settings.resolutionHeight());
			resolution_fill = "fill".equals(settings.resolutionScale());
		} catch (Throwable t) {
			Log.w(TAG, "could not read the app's settings: " + t);
		}
		int v;
		if ((v = envInt("ATL_DENSITY")) >= 0)
			density_override = v;
		if ((v = envInt("ATL_FRAME_CAP")) >= 0)
			frame_cap = v;
		if ((v = envInt("ATL_FPS_COUNTER")) >= 0)
			fps_counter = v != 0;
	}
}
