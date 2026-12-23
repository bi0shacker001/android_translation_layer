// SPDX-License-Identifier: GPL-3.0-only
package android.hardware.camera2.impl;

import android.atl.ATLLoadedApp;
import android.atl.ATLPermissions;
import android.content.pm.PackageManager;
import android.util.Slog;
import android.view.Surface;
import java.util.ArrayList;
import java.util.WeakHashMap;

/**
 * ATL's camera backend (tracker #1019, P8), shared by android.hardware.Camera and camera2.
 *
 * Cameras are PipeWire video sources reached through the XDG camera portal (or PipeWire directly
 * where no portal runs); see src/api-impl-jni/camera/atl_camera.h. Android's CAMERA permission is
 * checked here before the portal is ever asked.
 */
public final class ATLCameraBackend {
	private static final String TAG = "ATLCamera";

	/** One camera as the backend sees it. */
	public static final class Info {
		public final String id;
		/** android.hardware.Camera.CameraInfo.CAMERA_FACING_BACK (0) or _FRONT (1) */
		public final int facing;
		public final int orientation;
		/** {width, height} pairs, largest first */
		public final int[][] sizes;
		public final String name;

		Info(String id, int facing, int orientation, int[][] sizes, String name) {
			this.id = id;
			this.facing = facing;
			this.orientation = orientation;
			this.sizes = sizes;
			this.name = name;
		}

		/** The listed size closest to width x height (by area, same aspect preferred). */
		public int[] closestSize(int width, int height) {
			int[] best = sizes[0];
			long bestScore = Long.MAX_VALUE;
			for (int[] s : sizes) {
				long score = Math.abs((long)s[0] * s[1] - (long)width * height);
				if ((long)s[0] * height != (long)s[1] * width)
					score += (long)width * height; // different aspect ratio counts against it
				if (score < bestScore) {
					bestScore = score;
					best = s;
				}
			}
			return best;
		}
	}

	/** Receives camera2 output for a Surface that is not a SurfaceView (ImageReader and the like). */
	public interface FrameSink {
		/** android.graphics.ImageFormat value: 17 NV21, 35 YUV_420_888 or 256 JPEG */
		int getFormat();
		int getWidth();
		int getHeight();
		/** NV21 frames, or one JPEG when the format is JPEG */
		void onFrame(byte[] data, int width, int height, long timestampNs);
	}

	private static final WeakHashMap<Surface, FrameSink> sinks = new WeakHashMap<Surface, FrameSink>();

	public static void registerSurfaceSink(Surface surface, FrameSink sink) {
		synchronized (sinks) {
			sinks.put(surface, sink);
		}
	}

	public static void unregisterSurfaceSink(Surface surface) {
		synchronized (sinks) {
			sinks.remove(surface);
		}
	}

	public static FrameSink sinkFor(Surface surface) {
		if (surface == null)
			return null;
		synchronized (sinks) {
			return sinks.get(surface);
		}
	}

	// backend states, as atl_camera_state in atl_camera.h
	public static final class State {
		public static final int NONE = 0;
		public static final int READY = 1;
		public static final int NEEDS_ACCESS = 2;
		public static final int DENIED = 3;
	}

	private static Info[] cached = new Info[0];
	private static int cachedState = State.NONE;
	private static long cachedAt;
	private static boolean cachedWithPermission;

	private ATLCameraBackend() {}

	private static String packageName() {
		try {
			return ATLLoadedApp.getPrimaryApplication().getApplication().getPackageName();
		} catch (Throwable t) {
			return null;
		}
	}

	/** Whether the running app holds Android's CAMERA permission in ATL. */
	public static boolean permissionGranted() {
		String pkg = packageName();
		return pkg != null && ATLPermissions.check(pkg, "android.permission.CAMERA") == PackageManager.PERMISSION_GRANTED;
	}

	/** Lists the cameras; asks the portal for access only when the app holds the CAMERA permission. */
	public static synchronized Info[] list() {
		boolean permitted = permissionGranted();
		long now = System.nanoTime();
		if (cachedAt != 0 && now - cachedAt < 2000000000L && cachedWithPermission == permitted)
			return cached;
		String[] raw;
		try {
			raw = nativeList(permitted);
		} catch (UnsatisfiedLinkError e) {
			Slog.w(TAG, "camera backend not built in: " + e);
			raw = new String[] {"0"};
		}
		ArrayList<Info> infos = new ArrayList<Info>();
		int state = State.NONE;
		try {
			state = Integer.parseInt(raw[0]);
		} catch (RuntimeException e) {
		}
		for (int i = 1; i < raw.length; i++) {
			String[] f = raw[i].split("\t", 5);
			if (f.length < 4)
				continue;
			ArrayList<int[]> sizes = new ArrayList<int[]>();
			for (String s : f[3].split(",")) {
				int x = s.indexOf('x');
				if (x > 0) {
					try {
						sizes.add(new int[] {Integer.parseInt(s.substring(0, x)), Integer.parseInt(s.substring(x + 1))});
					} catch (NumberFormatException e) {
					}
				}
			}
			if (sizes.isEmpty())
				sizes.add(new int[] {640, 480});
			infos.add(new Info(f[0], Integer.parseInt(f[1]), Integer.parseInt(f[2]), sizes.toArray(new int[0][]),
			                   f.length > 4 ? f[4] : "Camera"));
		}
		cached = infos.toArray(new Info[0]);
		cachedState = state;
		cachedAt = now;
		cachedWithPermission = permitted;
		Slog.i(TAG, "cameras: " + cached.length + " (backend state " + state + ")");
		return cached;
	}

	/** The backend state after the last list(): one of {@link State}. */
	public static synchronized int state() {
		list();
		return cachedState;
	}

	public static Info get(String id) {
		for (Info i : list())
			if (i.id.equals(id))
				return i;
		return null;
	}

	public static boolean hasCamera() {
		return list().length > 0;
	}

	public static boolean hasCamera(int facing) {
		for (Info i : list())
			if (i.facing == facing)
				return true;
		return false;
	}

	/** Forget the cached list, e.g. after the CAMERA permission changed. */
	public static synchronized void invalidate() {
		cachedAt = 0;
	}

	// natives: src/api-impl-jni/camera/android_hardware_camera2_impl_ATLCameraBackend.c
	static native String[] nativeList(boolean mayPrompt);
	static native long nativeOpen(String id, int width, int height, int fps, ATLCameraStream stream);
	static native void nativeSetSize(long handle, int width, int height);
	static native void nativeSetWidget(long handle, long widget);
	static native void nativeSetWantFrames(long handle, int mode);
	static native void nativeCapture(long handle, int width, int height, int quality);
	static native void nativeClose(long handle);
}
