// SPDX-License-Identifier: GPL-3.0-only
package android.hardware.camera2.impl;

/**
 * One running camera stream. Callbacks arrive on the camera thread; listeners post to the app's
 * thread themselves and must not block.
 */
public final class ATLCameraStream {
	public static final int FRAMES_NONE = 0;
	/** onFrame with a null array: only "a frame arrived" (camera2 capture results) */
	public static final int FRAMES_NOTIFY = 1;
	/** onFrame with NV21 data */
	public static final int FRAMES_DATA = 2;

	public interface Listener {
		/** nv21 is null in FRAMES_NOTIFY mode */
		void onFrame(byte[] nv21, int width, int height, long timestampNs);
		/** jpeg is null when encoding failed */
		void onJpeg(byte[] jpeg, int width, int height, long timestampNs);
		/** android.hardware.Camera.CAMERA_ERROR_* */
		void onError(int code);
	}

	private final Listener listener;
	private long handle;
	private volatile boolean closed;
	public final String id;
	private int width;
	private int height;

	private ATLCameraStream(String id, int width, int height, Listener listener) {
		this.id = id;
		this.width = width;
		this.height = height;
		this.listener = listener;
	}

	/** Starts the camera; null when it cannot be opened. */
	public static ATLCameraStream open(String id, int width, int height, int fps, Listener listener) {
		ATLCameraStream s = new ATLCameraStream(id, width, height, listener);
		try {
			s.handle = ATLCameraBackend.nativeOpen(id, width, height, fps, s);
		} catch (UnsatisfiedLinkError e) {
			return null;
		}
		return s.handle == 0 ? null : s;
	}

	public int getWidth() {
		return width;
	}

	public int getHeight() {
		return height;
	}

	public synchronized void setSize(int width, int height) {
		if (closed)
			return;
		this.width = width;
		this.height = height;
		ATLCameraBackend.nativeSetSize(handle, width, height);
	}

	/** android.view.Surface.widget of a SurfaceView, or 0 */
	public synchronized void setWidget(long widget) {
		if (!closed)
			ATLCameraBackend.nativeSetWidget(handle, widget);
	}

	public synchronized void setFrames(int mode) {
		if (!closed)
			ATLCameraBackend.nativeSetWantFrames(handle, mode);
	}

	public synchronized void capture(int width, int height, int quality) {
		if (!closed)
			ATLCameraBackend.nativeCapture(handle, width, height, quality);
	}

	public void close() {
		long h;
		synchronized (this) {
			if (closed)
				return;
			closed = true;
			h = handle;
			handle = 0;
		}
		ATLCameraBackend.nativeClose(h);
	}

	public boolean isClosed() {
		return closed;
	}

	// called from native code on the camera thread
	void onNativeFrame(byte[] nv21, int width, int height, long timestampNs) {
		if (!closed)
			listener.onFrame(nv21, width, height, timestampNs);
	}

	void onNativeJpeg(byte[] jpeg, int width, int height, long timestampNs) {
		if (!closed)
			listener.onJpeg(jpeg, width, height, timestampNs);
	}

	void onNativeError(int code) {
		if (!closed)
			listener.onError(code);
	}
}
