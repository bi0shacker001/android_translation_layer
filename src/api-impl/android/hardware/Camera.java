// SPDX-License-Identifier: GPL-3.0-only
package android.hardware;

import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.impl.ATLCameraBackend;
import android.hardware.camera2.impl.ATLCameraStream;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Slog;
import android.view.Surface;
import android.view.SurfaceHolder;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.StringTokenizer;

/**
 * The old camera API, backed by ATL's PipeWire camera backend (tracker #1019, P8).
 *
 * Preview frames go to a SurfaceView set with setPreviewDisplay and to preview callbacks as NV21.
 * takePicture delivers a JPEG. A SurfaceTexture preview target is accepted but not drawn yet.
 * Webcams have fixed focus: autoFocus reports success at once; there is no flash or zoom.
 */
public class Camera {
	private static final String TAG = "Camera";

	public static final String ACTION_NEW_PICTURE = "android.hardware.action.NEW_PICTURE";
	public static final String ACTION_NEW_VIDEO = "android.hardware.action.NEW_VIDEO";

	public static final int CAMERA_ERROR_UNKNOWN = 1;
	public static final int CAMERA_ERROR_EVICTED = 2;
	public static final int CAMERA_ERROR_DISABLED = 3;
	public static final int CAMERA_ERROR_SERVER_DIED = 100;

	// android.graphics.ImageFormat values (that class is not in ATL yet)
	private static final int FORMAT_NV21 = 17;
	private static final int FORMAT_YV12 = 0x32315659;
	private static final int FORMAT_JPEG = 256;
	private static final int FORMAT_RGB_565 = 4;
	private static final int FORMAT_NV16 = 16;
	private static final int FORMAT_YUY2 = 20;

	private static final HashSet<String> openIds = new HashSet<String>();

	public static class CameraInfo {
		public static final int CAMERA_FACING_BACK = 0;
		public static final int CAMERA_FACING_FRONT = 1;

		public int facing;
		public int orientation;
		public boolean canDisableShutterSound = true;
	}

	public interface PreviewCallback {
		void onPreviewFrame(byte[] data, Camera camera);
	}

	public interface AutoFocusCallback {
		void onAutoFocus(boolean success, Camera camera);
	}

	public interface AutoFocusMoveCallback {
		void onAutoFocusMoving(boolean start, Camera camera);
	}

	public interface ShutterCallback {
		void onShutter();
	}

	public interface PictureCallback {
		void onPictureTaken(byte[] data, Camera camera);
	}

	public interface ErrorCallback {
		void onError(int error, Camera camera);
	}

	public interface OnZoomChangeListener {
		void onZoomChange(int zoomValue, boolean stopped, Camera camera);
	}

	public interface FaceDetectionListener {
		void onFaceDetection(Face[] faces, Camera camera);
	}

	public static class Face {
		public Rect rect;
		public int score;
		public int id = -1;
		public android.graphics.Point leftEye = null;
		public android.graphics.Point rightEye = null;
		public android.graphics.Point mouth = null;

		public Face() {}
	}

	public class Size {
		public int width;
		public int height;

		public Size(int w, int h) {
			width = w;
			height = h;
		}

		@Override
		public boolean equals(Object obj) {
			if (!(obj instanceof Size))
				return false;
			Size s = (Size)obj;
			return width == s.width && height == s.height;
		}

		@Override
		public int hashCode() {
			return width * 32713 + height;
		}
	}

	public static class Area {
		public Rect rect;
		public int weight;

		public Area(Rect rect, int weight) {
			this.rect = rect;
			this.weight = weight;
		}

		@Override
		public boolean equals(Object obj) {
			if (!(obj instanceof Area))
				return false;
			Area a = (Area)obj;
			return weight == a.weight && (rect == null ? a.rect == null : rect.equals(a.rect));
		}

		@Override
		public int hashCode() {
			return (rect == null ? 0 : rect.hashCode()) * 31 + weight;
		}
	}

	// --- static ---

	public static int getNumberOfCameras() {
		return ATLCameraBackend.list().length;
	}

	public static void getCameraInfo(int cameraId, CameraInfo cameraInfo) {
		ATLCameraBackend.Info info = ATLCameraBackend.get(String.valueOf(cameraId));
		if (info == null)
			throw new RuntimeException("Unknown camera ID");
		cameraInfo.facing = info.facing;
		cameraInfo.orientation = info.orientation;
		cameraInfo.canDisableShutterSound = true;
	}

	/** The first back-facing camera, or null when there is none (as on Android). */
	public static Camera open() {
		for (ATLCameraBackend.Info info : ATLCameraBackend.list())
			if (info.facing == CameraInfo.CAMERA_FACING_BACK)
				return new Camera(info);
		return null;
	}

	public static Camera open(int cameraId) {
		ATLCameraBackend.Info info = ATLCameraBackend.get(String.valueOf(cameraId));
		if (info == null)
			throw new RuntimeException("Fail to connect to camera service");
		return new Camera(info);
	}

	// --- instance ---

	private final ATLCameraBackend.Info info;
	private final Handler handler;
	private final Object lock = new Object();
	private Parameters parameters;
	private boolean released;

	private ATLCameraStream stream; // non-null while previewing
	private long previewWidget;
	private SurfaceTexture previewTexture;
	private PreviewCallback previewCallback;
	private boolean oneShot;
	private volatile boolean withBuffer;
	private final LinkedList<byte[]> callbackBuffers = new LinkedList<byte[]>();
	private volatile boolean framePending;
	private int displayOrientation;

	private ErrorCallback errorCallback;
	private AutoFocusMoveCallback autoFocusMoveCallback;
	private OnZoomChangeListener zoomListener;
	private FaceDetectionListener faceListener;

	private boolean picturePending;
	private ShutterCallback pendingShutter;
	private PictureCallback pendingRaw;
	private PictureCallback pendingPostview;
	private PictureCallback pendingJpeg;

	private Camera(ATLCameraBackend.Info info) {
		if (!ATLCameraBackend.permissionGranted()) {
			Slog.w(TAG, "the app does not hold the CAMERA permission");
			throw new RuntimeException("Fail to connect to camera service");
		}
		synchronized (openIds) {
			if (openIds.contains(info.id))
				throw new RuntimeException("Fail to connect to camera service");
			openIds.add(info.id);
		}
		this.info = info;
		Looper looper = Looper.myLooper();
		handler = new Handler(looper != null ? looper : Looper.getMainLooper());
		parameters = defaultParameters(info);
	}

	private Parameters defaultParameters(ATLCameraBackend.Info info) {
		Parameters p = new Parameters();
		StringBuilder sizes = new StringBuilder();
		for (int[] s : info.sizes) {
			if (sizes.length() > 0)
				sizes.append(',');
			sizes.append(s[0]).append('x').append(s[1]);
		}
		int[] preview = info.closestSize(640, 480);
		int[] picture = info.sizes[0];
		p.set(Parameters.KEY_PREVIEW_SIZE, preview[0] + "x" + preview[1]);
		p.set(Parameters.KEY_PREVIEW_SIZE + Parameters.SUPPORTED_VALUES_SUFFIX, sizes.toString());
		p.set(Parameters.KEY_PREVIEW_FORMAT, Parameters.PIXEL_FORMAT_YUV420SP);
		p.set(Parameters.KEY_PREVIEW_FORMAT + Parameters.SUPPORTED_VALUES_SUFFIX, Parameters.PIXEL_FORMAT_YUV420SP);
		p.set(Parameters.KEY_PREVIEW_FRAME_RATE, "30");
		p.set(Parameters.KEY_PREVIEW_FRAME_RATE + Parameters.SUPPORTED_VALUES_SUFFIX, "15,30");
		p.set(Parameters.KEY_PREVIEW_FPS_RANGE, "15000,30000");
		p.set(Parameters.KEY_PREVIEW_FPS_RANGE + Parameters.SUPPORTED_VALUES_SUFFIX, "(15000,30000),(30000,30000)");
		p.set(Parameters.KEY_PICTURE_SIZE, picture[0] + "x" + picture[1]);
		p.set(Parameters.KEY_PICTURE_SIZE + Parameters.SUPPORTED_VALUES_SUFFIX, sizes.toString());
		p.set(Parameters.KEY_PICTURE_FORMAT, Parameters.PIXEL_FORMAT_JPEG);
		p.set(Parameters.KEY_PICTURE_FORMAT + Parameters.SUPPORTED_VALUES_SUFFIX, Parameters.PIXEL_FORMAT_JPEG);
		p.set(Parameters.KEY_JPEG_QUALITY, "90");
		p.set(Parameters.KEY_JPEG_THUMBNAIL_WIDTH, "0");
		p.set(Parameters.KEY_JPEG_THUMBNAIL_HEIGHT, "0");
		p.set(Parameters.KEY_JPEG_THUMBNAIL_QUALITY, "90");
		p.set(Parameters.KEY_JPEG_THUMBNAIL_SIZE + Parameters.SUPPORTED_VALUES_SUFFIX, "0x0");
		p.set(Parameters.KEY_FOCUS_MODE, Parameters.FOCUS_MODE_FIXED);
		p.set(Parameters.KEY_FOCUS_MODE + Parameters.SUPPORTED_VALUES_SUFFIX,
		      Parameters.FOCUS_MODE_FIXED + "," + Parameters.FOCUS_MODE_AUTO + "," + Parameters.FOCUS_MODE_INFINITY + "," +
		          Parameters.FOCUS_MODE_CONTINUOUS_VIDEO + "," + Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
		p.set(Parameters.KEY_FOCUS_DISTANCES, "Infinity,Infinity,Infinity");
		p.set(Parameters.KEY_WHITE_BALANCE, Parameters.WHITE_BALANCE_AUTO);
		p.set(Parameters.KEY_WHITE_BALANCE + Parameters.SUPPORTED_VALUES_SUFFIX, Parameters.WHITE_BALANCE_AUTO);
		p.set(Parameters.KEY_EFFECT, Parameters.EFFECT_NONE);
		p.set(Parameters.KEY_EFFECT + Parameters.SUPPORTED_VALUES_SUFFIX, Parameters.EFFECT_NONE);
		p.set(Parameters.KEY_ANTIBANDING, Parameters.ANTIBANDING_AUTO);
		p.set(Parameters.KEY_ANTIBANDING + Parameters.SUPPORTED_VALUES_SUFFIX, Parameters.ANTIBANDING_AUTO);
		p.set(Parameters.KEY_SCENE_MODE, Parameters.SCENE_MODE_AUTO);
		p.set(Parameters.KEY_SCENE_MODE + Parameters.SUPPORTED_VALUES_SUFFIX, Parameters.SCENE_MODE_AUTO);
		p.set(Parameters.KEY_FOCAL_LENGTH, "4.0");
		p.set(Parameters.KEY_HORIZONTAL_VIEW_ANGLE, "60.0");
		p.set(Parameters.KEY_VERTICAL_VIEW_ANGLE, "45.0");
		p.set(Parameters.KEY_EXPOSURE_COMPENSATION, "0");
		p.set(Parameters.KEY_MAX_EXPOSURE_COMPENSATION, "0");
		p.set(Parameters.KEY_MIN_EXPOSURE_COMPENSATION, "0");
		p.set(Parameters.KEY_EXPOSURE_COMPENSATION_STEP, "1.0");
		p.set(Parameters.KEY_ZOOM, "0");
		p.set(Parameters.KEY_MAX_ZOOM, "0");
		p.set(Parameters.KEY_ZOOM_RATIOS, "100");
		p.set(Parameters.KEY_ZOOM_SUPPORTED, Parameters.FALSE);
		p.set(Parameters.KEY_SMOOTH_ZOOM_SUPPORTED, Parameters.FALSE);
		p.set(Parameters.KEY_MAX_NUM_DETECTED_FACES_HW, "0");
		p.set(Parameters.KEY_MAX_NUM_DETECTED_FACES_SW, "0");
		p.set(Parameters.KEY_MAX_NUM_FOCUS_AREAS, "0");
		p.set(Parameters.KEY_MAX_NUM_METERING_AREAS, "0");
		p.set(Parameters.KEY_PREFERRED_PREVIEW_SIZE_FOR_VIDEO, preview[0] + "x" + preview[1]);
		p.set(Parameters.KEY_VIDEO_SNAPSHOT_SUPPORTED, Parameters.FALSE);
		p.set(Parameters.KEY_VIDEO_STABILIZATION_SUPPORTED, Parameters.FALSE);
		p.set(Parameters.KEY_AUTO_EXPOSURE_LOCK_SUPPORTED, Parameters.FALSE);
		p.set(Parameters.KEY_AUTO_WHITEBALANCE_LOCK_SUPPORTED, Parameters.FALSE);
		p.set(Parameters.KEY_RECORDING_HINT, Parameters.FALSE);
		p.set(Parameters.KEY_ROTATION, "0");
		return p;
	}

	private void checkReleased() {
		if (released)
			throw new RuntimeException("Camera is being used after Camera.release() was called");
	}

	public final void release() {
		synchronized (lock) {
			if (released)
				return;
			stopPreviewLocked();
			released = true;
		}
		synchronized (openIds) {
			openIds.remove(info.id);
		}
	}

	@Override
	protected void finalize() throws Throwable {
		release();
		super.finalize();
	}

	public final void unlock() {}

	public final void lock() {}

	public final void reconnect() throws IOException {
		checkReleased();
	}

	public final void setPreviewDisplay(SurfaceHolder holder) throws IOException {
		synchronized (lock) {
			checkReleased();
			Surface surface = holder != null ? holder.getSurface() : null;
			previewWidget = surface != null ? surface.widget : 0;
			if (stream != null)
				stream.setWidget(previewWidget);
		}
	}

	public final void setPreviewTexture(SurfaceTexture surfaceTexture) throws IOException {
		synchronized (lock) {
			checkReleased();
			previewTexture = surfaceTexture;
			if (surfaceTexture != null)
				Slog.w(TAG, "preview into a SurfaceTexture is not drawn yet; preview callbacks still work");
		}
	}

	public final void startPreview() {
		synchronized (lock) {
			checkReleased();
			if (stream != null)
				return;
			Size size = parameters.getPreviewSize();
			int width = size != null ? size.width : 640;
			int height = size != null ? size.height : 480;
			int[] range = new int[2];
			parameters.getPreviewFpsRange(range);
			stream = ATLCameraStream.open(info.id, width, height, Math.max(range[1] / 1000, 1), new StreamListener());
			if (stream == null)
				throw new RuntimeException("startPreview failed");
			stream.setWidget(previewWidget);
			updateFramesLocked();
		}
	}

	public final void stopPreview() {
		synchronized (lock) {
			if (released)
				return;
			stopPreviewLocked();
		}
	}

	private void stopPreviewLocked() {
		if (stream != null) {
			ATLCameraStream s = stream;
			stream = null;
			s.close();
		}
		framePending = false;
		picturePending = false;
		pendingShutter = null;
		pendingRaw = null;
		pendingPostview = null;
		pendingJpeg = null;
	}

	public final boolean previewEnabled() {
		synchronized (lock) {
			return stream != null;
		}
	}

	private void updateFramesLocked() {
		if (stream != null)
			stream.setFrames(previewCallback != null ? ATLCameraStream.FRAMES_DATA : ATLCameraStream.FRAMES_NONE);
	}

	public final void setPreviewCallback(PreviewCallback cb) {
		synchronized (lock) {
			previewCallback = cb;
			oneShot = false;
			withBuffer = false;
			updateFramesLocked();
		}
	}

	public final void setOneShotPreviewCallback(PreviewCallback cb) {
		synchronized (lock) {
			previewCallback = cb;
			oneShot = true;
			withBuffer = false;
			updateFramesLocked();
		}
	}

	public final void setPreviewCallbackWithBuffer(PreviewCallback cb) {
		synchronized (lock) {
			previewCallback = cb;
			oneShot = false;
			withBuffer = true;
			updateFramesLocked();
		}
	}

	public final void addCallbackBuffer(byte[] callbackBuffer) {
		if (callbackBuffer == null)
			return;
		synchronized (callbackBuffers) {
			callbackBuffers.add(callbackBuffer);
		}
	}

	public final void addRawImageCallbackBuffer(byte[] callbackBuffer) {}

	/*
	 * Camera thread. Must not take `lock` or call into the stream: another thread may hold `lock`
	 * while it waits for the camera thread inside the stream.
	 */
	private void deliverFrame(byte[] nv21) {
		if (nv21 == null)
			return;
		final byte[] data;
		if (withBuffer) {
			byte[] buf = null;
			synchronized (callbackBuffers) {
				while (!callbackBuffers.isEmpty() && buf == null) {
					byte[] b = callbackBuffers.poll();
					if (b.length >= nv21.length)
						buf = b; // a buffer that is too small is dropped, as on Android
				}
			}
			if (buf == null)
				return; // no free buffer: frame dropped
			System.arraycopy(nv21, 0, buf, 0, nv21.length);
			data = buf;
		} else {
			if (framePending)
				return; // the app has not finished the previous frame
			framePending = true;
			data = nv21;
		}
		handler.post(new Runnable() {
			public void run() {
				PreviewCallback cb;
				synchronized (lock) {
					framePending = false;
					if (stream == null)
						return;
					cb = previewCallback;
					if (oneShot) {
						previewCallback = null;
						oneShot = false;
						updateFramesLocked();
					}
				}
				if (cb != null)
					cb.onPreviewFrame(data, Camera.this);
			}
		});
	}

	private class StreamListener implements ATLCameraStream.Listener {
		public void onFrame(byte[] nv21, int width, int height, long timestampNs) {
			deliverFrame(nv21);
		}

		public void onJpeg(final byte[] jpeg, int width, int height, long timestampNs) {
			handler.post(new Runnable() {
				public void run() {
					deliverPicture(jpeg);
				}
			});
		}

		public void onError(final int code) {
			handler.post(new Runnable() {
				public void run() {
					ErrorCallback cb = errorCallback;
					if (cb != null)
						cb.onError(code == 3 ? CAMERA_ERROR_EVICTED : CAMERA_ERROR_UNKNOWN, Camera.this);
				}
			});
		}
	}

	public final void autoFocus(final AutoFocusCallback cb) {
		checkReleased();
		if (cb == null)
			return;
		// fixed-focus cameras: focus is always "done"
		handler.post(new Runnable() {
			public void run() {
				cb.onAutoFocus(true, Camera.this);
			}
		});
	}

	public final void cancelAutoFocus() {}

	public void setAutoFocusMoveCallback(AutoFocusMoveCallback cb) {
		autoFocusMoveCallback = cb;
	}

	public final void takePicture(ShutterCallback shutter, PictureCallback raw, PictureCallback jpeg) {
		takePicture(shutter, raw, null, jpeg);
	}

	public final void takePicture(ShutterCallback shutter, PictureCallback raw, PictureCallback postview, PictureCallback jpeg) {
		synchronized (lock) {
			checkReleased();
			if (stream == null || picturePending)
				throw new RuntimeException("takePicture failed");
			picturePending = true;
			pendingShutter = shutter;
			pendingRaw = raw;
			pendingPostview = postview;
			pendingJpeg = jpeg;
			Size size = parameters.getPictureSize();
			stream.capture(size != null ? size.width : 0, size != null ? size.height : 0, parameters.getJpegQuality());
		}
	}

	private void deliverPicture(byte[] jpeg) {
		ShutterCallback shutter;
		PictureCallback raw, postview, jpegCb;
		synchronized (lock) {
			if (!picturePending)
				return;
			shutter = pendingShutter;
			raw = pendingRaw;
			postview = pendingPostview;
			jpegCb = pendingJpeg;
			// Android stops the preview after a picture; the app calls startPreview again
			stopPreviewLocked();
		}
		if (shutter != null)
			shutter.onShutter();
		if (raw != null)
			raw.onPictureTaken(null, this);
		if (postview != null)
			postview.onPictureTaken(null, this);
		if (jpeg == null) {
			ErrorCallback cb = errorCallback;
			if (cb != null)
				cb.onError(CAMERA_ERROR_UNKNOWN, this);
			return;
		}
		if (jpegCb != null)
			jpegCb.onPictureTaken(jpeg, this);
	}

	public final void startSmoothZoom(int value) {}

	public final void stopSmoothZoom() {}

	public final void setDisplayOrientation(int degrees) {
		displayOrientation = degrees;
	}

	public final boolean enableShutterSound(boolean enabled) {
		return true;
	}

	public final void setZoomChangeListener(OnZoomChangeListener listener) {
		zoomListener = listener;
	}

	public final void setFaceDetectionListener(FaceDetectionListener listener) {
		faceListener = listener;
	}

	public final void startFaceDetection() {
		// no face detection: Android throws when the maximum number of faces is 0
		throw new IllegalArgumentException("face detection is not supported");
	}

	public final void stopFaceDetection() {}

	public final void setErrorCallback(ErrorCallback cb) {
		errorCallback = cb;
	}

	public void setParameters(Parameters params) {
		if (params == null)
			throw new NullPointerException();
		synchronized (lock) {
			checkReleased();
			Parameters copy = new Parameters();
			copy.unflatten(params.flatten());
			Size newSize = copy.getPreviewSize();
			if (stream != null && newSize != null && !newSize.equals(parameters.getPreviewSize()))
				stream.setSize(newSize.width, newSize.height);
			parameters = copy;
		}
	}

	public Parameters getParameters() {
		synchronized (lock) {
			checkReleased();
			Parameters copy = new Parameters();
			copy.unflatten(parameters.flatten());
			return copy;
		}
	}

	/** Camera settings, kept in Android's key=value string form. */
	public class Parameters {
		private static final String KEY_PREVIEW_SIZE = "preview-size";
		private static final String KEY_PREVIEW_FORMAT = "preview-format";
		private static final String KEY_PREVIEW_FRAME_RATE = "preview-frame-rate";
		private static final String KEY_PREVIEW_FPS_RANGE = "preview-fps-range";
		private static final String KEY_PICTURE_SIZE = "picture-size";
		private static final String KEY_PICTURE_FORMAT = "picture-format";
		private static final String KEY_JPEG_THUMBNAIL_SIZE = "jpeg-thumbnail-size";
		private static final String KEY_JPEG_THUMBNAIL_WIDTH = "jpeg-thumbnail-width";
		private static final String KEY_JPEG_THUMBNAIL_HEIGHT = "jpeg-thumbnail-height";
		private static final String KEY_JPEG_THUMBNAIL_QUALITY = "jpeg-thumbnail-quality";
		private static final String KEY_JPEG_QUALITY = "jpeg-quality";
		private static final String KEY_ROTATION = "rotation";
		private static final String KEY_GPS_LATITUDE = "gps-latitude";
		private static final String KEY_GPS_LONGITUDE = "gps-longitude";
		private static final String KEY_GPS_ALTITUDE = "gps-altitude";
		private static final String KEY_GPS_TIMESTAMP = "gps-timestamp";
		private static final String KEY_GPS_PROCESSING_METHOD = "gps-processing-method";
		private static final String KEY_WHITE_BALANCE = "whitebalance";
		private static final String KEY_EFFECT = "effect";
		private static final String KEY_ANTIBANDING = "antibanding";
		private static final String KEY_SCENE_MODE = "scene-mode";
		private static final String KEY_FLASH_MODE = "flash-mode";
		private static final String KEY_FOCUS_MODE = "focus-mode";
		private static final String KEY_MAX_NUM_FOCUS_AREAS = "max-num-focus-areas";
		private static final String KEY_FOCAL_LENGTH = "focal-length";
		private static final String KEY_HORIZONTAL_VIEW_ANGLE = "horizontal-view-angle";
		private static final String KEY_VERTICAL_VIEW_ANGLE = "vertical-view-angle";
		private static final String KEY_EXPOSURE_COMPENSATION = "exposure-compensation";
		private static final String KEY_MAX_EXPOSURE_COMPENSATION = "max-exposure-compensation";
		private static final String KEY_MIN_EXPOSURE_COMPENSATION = "min-exposure-compensation";
		private static final String KEY_EXPOSURE_COMPENSATION_STEP = "exposure-compensation-step";
		private static final String KEY_AUTO_EXPOSURE_LOCK = "auto-exposure-lock";
		private static final String KEY_AUTO_EXPOSURE_LOCK_SUPPORTED = "auto-exposure-lock-supported";
		private static final String KEY_AUTO_WHITEBALANCE_LOCK = "auto-whitebalance-lock";
		private static final String KEY_AUTO_WHITEBALANCE_LOCK_SUPPORTED = "auto-whitebalance-lock-supported";
		private static final String KEY_MAX_NUM_METERING_AREAS = "max-num-metering-areas";
		private static final String KEY_ZOOM = "zoom";
		private static final String KEY_MAX_ZOOM = "max-zoom";
		private static final String KEY_ZOOM_RATIOS = "zoom-ratios";
		private static final String KEY_ZOOM_SUPPORTED = "zoom-supported";
		private static final String KEY_SMOOTH_ZOOM_SUPPORTED = "smooth-zoom-supported";
		private static final String KEY_FOCUS_DISTANCES = "focus-distances";
		private static final String KEY_PREFERRED_PREVIEW_SIZE_FOR_VIDEO = "preferred-preview-size-for-video";
		private static final String KEY_MAX_NUM_DETECTED_FACES_HW = "max-num-detected-faces-hw";
		private static final String KEY_MAX_NUM_DETECTED_FACES_SW = "max-num-detected-faces-sw";
		private static final String KEY_RECORDING_HINT = "recording-hint";
		private static final String KEY_VIDEO_SNAPSHOT_SUPPORTED = "video-snapshot-supported";
		private static final String KEY_VIDEO_STABILIZATION = "video-stabilization";
		private static final String KEY_VIDEO_STABILIZATION_SUPPORTED = "video-stabilization-supported";

		private static final String SUPPORTED_VALUES_SUFFIX = "-values";
		private static final String TRUE = "true";
		private static final String FALSE = "false";

		public static final String WHITE_BALANCE_AUTO = "auto";
		public static final String WHITE_BALANCE_INCANDESCENT = "incandescent";
		public static final String WHITE_BALANCE_FLUORESCENT = "fluorescent";
		public static final String WHITE_BALANCE_WARM_FLUORESCENT = "warm-fluorescent";
		public static final String WHITE_BALANCE_DAYLIGHT = "daylight";
		public static final String WHITE_BALANCE_CLOUDY_DAYLIGHT = "cloudy-daylight";
		public static final String WHITE_BALANCE_TWILIGHT = "twilight";
		public static final String WHITE_BALANCE_SHADE = "shade";

		public static final String EFFECT_NONE = "none";
		public static final String EFFECT_MONO = "mono";
		public static final String EFFECT_NEGATIVE = "negative";
		public static final String EFFECT_SOLARIZE = "solarize";
		public static final String EFFECT_SEPIA = "sepia";
		public static final String EFFECT_POSTERIZE = "posterize";
		public static final String EFFECT_WHITEBOARD = "whiteboard";
		public static final String EFFECT_BLACKBOARD = "blackboard";
		public static final String EFFECT_AQUA = "aqua";

		public static final String ANTIBANDING_AUTO = "auto";
		public static final String ANTIBANDING_50HZ = "50hz";
		public static final String ANTIBANDING_60HZ = "60hz";
		public static final String ANTIBANDING_OFF = "off";

		public static final String FLASH_MODE_OFF = "off";
		public static final String FLASH_MODE_AUTO = "auto";
		public static final String FLASH_MODE_ON = "on";
		public static final String FLASH_MODE_RED_EYE = "red-eye";
		public static final String FLASH_MODE_TORCH = "torch";

		public static final String SCENE_MODE_AUTO = "auto";
		public static final String SCENE_MODE_ACTION = "action";
		public static final String SCENE_MODE_PORTRAIT = "portrait";
		public static final String SCENE_MODE_LANDSCAPE = "landscape";
		public static final String SCENE_MODE_NIGHT = "night";
		public static final String SCENE_MODE_NIGHT_PORTRAIT = "night-portrait";
		public static final String SCENE_MODE_THEATRE = "theatre";
		public static final String SCENE_MODE_BEACH = "beach";
		public static final String SCENE_MODE_SNOW = "snow";
		public static final String SCENE_MODE_SUNSET = "sunset";
		public static final String SCENE_MODE_STEADYPHOTO = "steadyphoto";
		public static final String SCENE_MODE_FIREWORKS = "fireworks";
		public static final String SCENE_MODE_SPORTS = "sports";
		public static final String SCENE_MODE_PARTY = "party";
		public static final String SCENE_MODE_CANDLELIGHT = "candlelight";
		public static final String SCENE_MODE_BARCODE = "barcode";
		public static final String SCENE_MODE_HDR = "hdr";

		public static final String FOCUS_MODE_AUTO = "auto";
		public static final String FOCUS_MODE_INFINITY = "infinity";
		public static final String FOCUS_MODE_MACRO = "macro";
		public static final String FOCUS_MODE_FIXED = "fixed";
		public static final String FOCUS_MODE_EDOF = "edof";
		public static final String FOCUS_MODE_CONTINUOUS_VIDEO = "continuous-video";
		public static final String FOCUS_MODE_CONTINUOUS_PICTURE = "continuous-picture";

		public static final int FOCUS_DISTANCE_NEAR_INDEX = 0;
		public static final int FOCUS_DISTANCE_OPTIMAL_INDEX = 1;
		public static final int FOCUS_DISTANCE_FAR_INDEX = 2;
		public static final int PREVIEW_FPS_MIN_INDEX = 0;
		public static final int PREVIEW_FPS_MAX_INDEX = 1;

		private static final String PIXEL_FORMAT_YUV422SP = "yuv422sp";
		private static final String PIXEL_FORMAT_YUV420SP = "yuv420sp";
		private static final String PIXEL_FORMAT_YUV422I = "yuv422i-yuyv";
		private static final String PIXEL_FORMAT_YUV420P = "yuv420p";
		private static final String PIXEL_FORMAT_RGB565 = "rgb565";
		private static final String PIXEL_FORMAT_JPEG = "jpeg";

		private final LinkedHashMap<String, String> map = new LinkedHashMap<String, String>(64);

		private Parameters() {}

		public void dump() {
			Slog.i(TAG, "parameters: " + flatten());
		}

		public String flatten() {
			StringBuilder b = new StringBuilder(128);
			for (String k : map.keySet())
				b.append(k).append('=').append(map.get(k)).append(';');
			if (b.length() > 0)
				b.deleteCharAt(b.length() - 1);
			return b.toString();
		}

		public void unflatten(String flattened) {
			map.clear();
			TextUtils.StringSplitter splitter = new TextUtils.SimpleStringSplitter(';');
			splitter.setString(flattened);
			for (String kv : splitter) {
				int pos = kv.indexOf('=');
				if (pos == -1)
					continue;
				map.put(kv.substring(0, pos), kv.substring(pos + 1));
			}
		}

		public void remove(String key) {
			map.remove(key);
		}

		public void set(String key, String value) {
			if (key.indexOf('=') != -1 || key.indexOf(';') != -1 || key.indexOf(0) != -1)
				return;
			if (value != null && (value.indexOf('=') != -1 || value.indexOf(';') != -1 || value.indexOf(0) != -1))
				return;
			if (value == null)
				map.remove(key);
			else
				map.put(key, value);
		}

		public void set(String key, int value) {
			map.put(key, Integer.toString(value));
		}

		public String get(String key) {
			return map.get(key);
		}

		public int getInt(String key) {
			return Integer.parseInt(map.get(key));
		}

		private int getInt(String key, int def) {
			try {
				return Integer.parseInt(map.get(key));
			} catch (RuntimeException e) {
				return def;
			}
		}

		private float getFloat(String key, float def) {
			try {
				return Float.parseFloat(map.get(key));
			} catch (RuntimeException e) {
				return def;
			}
		}

		public void setPreviewSize(int width, int height) {
			set(KEY_PREVIEW_SIZE, width + "x" + height);
		}

		public Size getPreviewSize() {
			return strToSize(get(KEY_PREVIEW_SIZE));
		}

		public List<Size> getSupportedPreviewSizes() {
			return splitSize(get(KEY_PREVIEW_SIZE + SUPPORTED_VALUES_SUFFIX));
		}

		public List<Size> getSupportedVideoSizes() {
			return null; // same as the preview sizes
		}

		public Size getPreferredPreviewSizeForVideo() {
			return strToSize(get(KEY_PREFERRED_PREVIEW_SIZE_FOR_VIDEO));
		}

		public void setJpegThumbnailSize(int width, int height) {
			set(KEY_JPEG_THUMBNAIL_WIDTH, width);
			set(KEY_JPEG_THUMBNAIL_HEIGHT, height);
		}

		public Size getJpegThumbnailSize() {
			return new Size(getInt(KEY_JPEG_THUMBNAIL_WIDTH, 0), getInt(KEY_JPEG_THUMBNAIL_HEIGHT, 0));
		}

		public List<Size> getSupportedJpegThumbnailSizes() {
			return splitSize(get(KEY_JPEG_THUMBNAIL_SIZE + SUPPORTED_VALUES_SUFFIX));
		}

		public void setJpegThumbnailQuality(int quality) {
			set(KEY_JPEG_THUMBNAIL_QUALITY, quality);
		}

		public int getJpegThumbnailQuality() {
			return getInt(KEY_JPEG_THUMBNAIL_QUALITY, 90);
		}

		public void setJpegQuality(int quality) {
			set(KEY_JPEG_QUALITY, quality);
		}

		public int getJpegQuality() {
			return getInt(KEY_JPEG_QUALITY, 90);
		}

		@Deprecated
		public void setPreviewFrameRate(int fps) {
			set(KEY_PREVIEW_FRAME_RATE, fps);
		}

		@Deprecated
		public int getPreviewFrameRate() {
			return getInt(KEY_PREVIEW_FRAME_RATE, 30);
		}

		@Deprecated
		public List<Integer> getSupportedPreviewFrameRates() {
			return splitInt(get(KEY_PREVIEW_FRAME_RATE + SUPPORTED_VALUES_SUFFIX));
		}

		public void setPreviewFpsRange(int min, int max) {
			set(KEY_PREVIEW_FPS_RANGE, min + "," + max);
		}

		public void getPreviewFpsRange(int[] range) {
			if (range == null || range.length != 2)
				throw new IllegalArgumentException("range must be an array with two elements.");
			range[0] = 15000;
			range[1] = 30000;
			String v = get(KEY_PREVIEW_FPS_RANGE);
			if (v != null) {
				String[] f = v.split(",");
				try {
					range[0] = Integer.parseInt(f[0].trim());
					range[1] = Integer.parseInt(f[1].trim());
				} catch (RuntimeException e) {
				}
			}
		}

		public List<int[]> getSupportedPreviewFpsRange() {
			ArrayList<int[]> list = new ArrayList<int[]>();
			String v = get(KEY_PREVIEW_FPS_RANGE + SUPPORTED_VALUES_SUFFIX);
			if (v == null)
				return list;
			StringTokenizer t = new StringTokenizer(v, "()");
			while (t.hasMoreTokens()) {
				String r = t.nextToken();
				String[] f = r.split(",");
				if (f.length == 2) {
					try {
						list.add(new int[] {Integer.parseInt(f[0].trim()), Integer.parseInt(f[1].trim())});
					} catch (NumberFormatException e) {
					}
				}
			}
			return list;
		}

		public void setPreviewFormat(int pixel_format) {
			String s = cameraFormatForPixelFormat(pixel_format);
			if (s == null)
				throw new IllegalArgumentException("Invalid pixel_format=" + pixel_format);
			set(KEY_PREVIEW_FORMAT, s);
		}

		public int getPreviewFormat() {
			return pixelFormatForCameraFormat(get(KEY_PREVIEW_FORMAT));
		}

		public List<Integer> getSupportedPreviewFormats() {
			ArrayList<Integer> formats = new ArrayList<Integer>();
			for (String s : split(get(KEY_PREVIEW_FORMAT + SUPPORTED_VALUES_SUFFIX))) {
				int f = pixelFormatForCameraFormat(s);
				if (f != 0)
					formats.add(f);
			}
			return formats;
		}

		public void setPictureSize(int width, int height) {
			set(KEY_PICTURE_SIZE, width + "x" + height);
		}

		public Size getPictureSize() {
			return strToSize(get(KEY_PICTURE_SIZE));
		}

		public List<Size> getSupportedPictureSizes() {
			return splitSize(get(KEY_PICTURE_SIZE + SUPPORTED_VALUES_SUFFIX));
		}

		public void setPictureFormat(int pixel_format) {
			String s = cameraFormatForPixelFormat(pixel_format);
			if (s == null)
				throw new IllegalArgumentException("Invalid pixel_format=" + pixel_format);
			set(KEY_PICTURE_FORMAT, s);
		}

		public int getPictureFormat() {
			return pixelFormatForCameraFormat(get(KEY_PICTURE_FORMAT));
		}

		public List<Integer> getSupportedPictureFormats() {
			ArrayList<Integer> formats = new ArrayList<Integer>();
			for (String s : split(get(KEY_PICTURE_FORMAT + SUPPORTED_VALUES_SUFFIX))) {
				int f = pixelFormatForCameraFormat(s);
				if (f != 0)
					formats.add(f);
			}
			return formats;
		}

		private String cameraFormatForPixelFormat(int pixel_format) {
			switch (pixel_format) {
				case FORMAT_NV16: return PIXEL_FORMAT_YUV422SP;
				case FORMAT_NV21: return PIXEL_FORMAT_YUV420SP;
				case FORMAT_YUY2: return PIXEL_FORMAT_YUV422I;
				case FORMAT_YV12: return PIXEL_FORMAT_YUV420P;
				case FORMAT_RGB_565: return PIXEL_FORMAT_RGB565;
				case FORMAT_JPEG: return PIXEL_FORMAT_JPEG;
				default: return null;
			}
		}

		private int pixelFormatForCameraFormat(String format) {
			if (format == null)
				return 0;
			if (format.equals(PIXEL_FORMAT_YUV422SP))
				return FORMAT_NV16;
			if (format.equals(PIXEL_FORMAT_YUV420SP))
				return FORMAT_NV21;
			if (format.equals(PIXEL_FORMAT_YUV422I))
				return FORMAT_YUY2;
			if (format.equals(PIXEL_FORMAT_YUV420P))
				return FORMAT_YV12;
			if (format.equals(PIXEL_FORMAT_RGB565))
				return FORMAT_RGB_565;
			if (format.equals(PIXEL_FORMAT_JPEG))
				return FORMAT_JPEG;
			return 0;
		}

		public void setRotation(int rotation) {
			if (rotation == 0 || rotation == 90 || rotation == 180 || rotation == 270)
				set(KEY_ROTATION, rotation);
			else
				throw new IllegalArgumentException("Invalid rotation=" + rotation);
		}

		public void setGpsLatitude(double latitude) {
			set(KEY_GPS_LATITUDE, Double.toString(latitude));
		}

		public void setGpsLongitude(double longitude) {
			set(KEY_GPS_LONGITUDE, Double.toString(longitude));
		}

		public void setGpsAltitude(double altitude) {
			set(KEY_GPS_ALTITUDE, Double.toString(altitude));
		}

		public void setGpsTimestamp(long timestamp) {
			set(KEY_GPS_TIMESTAMP, Long.toString(timestamp));
		}

		public void setGpsProcessingMethod(String processing_method) {
			set(KEY_GPS_PROCESSING_METHOD, processing_method);
		}

		public void removeGpsData() {
			remove(KEY_GPS_LATITUDE);
			remove(KEY_GPS_LONGITUDE);
			remove(KEY_GPS_ALTITUDE);
			remove(KEY_GPS_TIMESTAMP);
			remove(KEY_GPS_PROCESSING_METHOD);
		}

		public String getWhiteBalance() {
			return get(KEY_WHITE_BALANCE);
		}

		public void setWhiteBalance(String value) {
			set(KEY_WHITE_BALANCE, value);
		}

		public List<String> getSupportedWhiteBalance() {
			return split(get(KEY_WHITE_BALANCE + SUPPORTED_VALUES_SUFFIX));
		}

		public String getColorEffect() {
			return get(KEY_EFFECT);
		}

		public void setColorEffect(String value) {
			set(KEY_EFFECT, value);
		}

		public List<String> getSupportedColorEffects() {
			return split(get(KEY_EFFECT + SUPPORTED_VALUES_SUFFIX));
		}

		public String getAntibanding() {
			return get(KEY_ANTIBANDING);
		}

		public void setAntibanding(String antibanding) {
			set(KEY_ANTIBANDING, antibanding);
		}

		public List<String> getSupportedAntibanding() {
			return split(get(KEY_ANTIBANDING + SUPPORTED_VALUES_SUFFIX));
		}

		public String getSceneMode() {
			return get(KEY_SCENE_MODE);
		}

		public void setSceneMode(String value) {
			set(KEY_SCENE_MODE, value);
		}

		public List<String> getSupportedSceneModes() {
			return split(get(KEY_SCENE_MODE + SUPPORTED_VALUES_SUFFIX));
		}

		/** null: these cameras have no flash */
		public String getFlashMode() {
			return get(KEY_FLASH_MODE);
		}

		public void setFlashMode(String value) {
			set(KEY_FLASH_MODE, value);
		}

		public List<String> getSupportedFlashModes() {
			String v = get(KEY_FLASH_MODE + SUPPORTED_VALUES_SUFFIX);
			return v == null ? null : split(v);
		}

		public String getFocusMode() {
			return get(KEY_FOCUS_MODE);
		}

		public void setFocusMode(String value) {
			set(KEY_FOCUS_MODE, value);
		}

		public List<String> getSupportedFocusModes() {
			return split(get(KEY_FOCUS_MODE + SUPPORTED_VALUES_SUFFIX));
		}

		public float getFocalLength() {
			return getFloat(KEY_FOCAL_LENGTH, 4.0f);
		}

		public float getHorizontalViewAngle() {
			return getFloat(KEY_HORIZONTAL_VIEW_ANGLE, 60.0f);
		}

		public float getVerticalViewAngle() {
			return getFloat(KEY_VERTICAL_VIEW_ANGLE, 45.0f);
		}

		public int getExposureCompensation() {
			return getInt(KEY_EXPOSURE_COMPENSATION, 0);
		}

		public void setExposureCompensation(int value) {
			set(KEY_EXPOSURE_COMPENSATION, value);
		}

		public int getMaxExposureCompensation() {
			return getInt(KEY_MAX_EXPOSURE_COMPENSATION, 0);
		}

		public int getMinExposureCompensation() {
			return getInt(KEY_MIN_EXPOSURE_COMPENSATION, 0);
		}

		public float getExposureCompensationStep() {
			return getFloat(KEY_EXPOSURE_COMPENSATION_STEP, 1.0f);
		}

		public void setAutoExposureLock(boolean toggle) {
			set(KEY_AUTO_EXPOSURE_LOCK, toggle ? TRUE : FALSE);
		}

		public boolean getAutoExposureLock() {
			return TRUE.equals(get(KEY_AUTO_EXPOSURE_LOCK));
		}

		public boolean isAutoExposureLockSupported() {
			return TRUE.equals(get(KEY_AUTO_EXPOSURE_LOCK_SUPPORTED));
		}

		public void setAutoWhiteBalanceLock(boolean toggle) {
			set(KEY_AUTO_WHITEBALANCE_LOCK, toggle ? TRUE : FALSE);
		}

		public boolean getAutoWhiteBalanceLock() {
			return TRUE.equals(get(KEY_AUTO_WHITEBALANCE_LOCK));
		}

		public boolean isAutoWhiteBalanceLockSupported() {
			return TRUE.equals(get(KEY_AUTO_WHITEBALANCE_LOCK_SUPPORTED));
		}

		public int getZoom() {
			return getInt(KEY_ZOOM, 0);
		}

		public void setZoom(int value) {
			set(KEY_ZOOM, value);
		}

		public boolean isZoomSupported() {
			return TRUE.equals(get(KEY_ZOOM_SUPPORTED));
		}

		public int getMaxZoom() {
			return getInt(KEY_MAX_ZOOM, 0);
		}

		public List<Integer> getZoomRatios() {
			return splitInt(get(KEY_ZOOM_RATIOS));
		}

		public boolean isSmoothZoomSupported() {
			return TRUE.equals(get(KEY_SMOOTH_ZOOM_SUPPORTED));
		}

		public void getFocusDistances(float[] output) {
			if (output == null || output.length != 3)
				throw new IllegalArgumentException("output must be a float array with three elements.");
			output[0] = output[1] = output[2] = Float.POSITIVE_INFINITY;
		}

		public int getMaxNumFocusAreas() {
			return getInt(KEY_MAX_NUM_FOCUS_AREAS, 0);
		}

		public List<Area> getFocusAreas() {
			return null;
		}

		public void setFocusAreas(List<Area> focusAreas) {}

		public int getMaxNumMeteringAreas() {
			return getInt(KEY_MAX_NUM_METERING_AREAS, 0);
		}

		public List<Area> getMeteringAreas() {
			return null;
		}

		public void setMeteringAreas(List<Area> meteringAreas) {}

		public int getMaxNumDetectedFaces() {
			return getInt(KEY_MAX_NUM_DETECTED_FACES_HW, 0);
		}

		public void setRecordingHint(boolean hint) {
			set(KEY_RECORDING_HINT, hint ? TRUE : FALSE);
		}

		public boolean isVideoSnapshotSupported() {
			return TRUE.equals(get(KEY_VIDEO_SNAPSHOT_SUPPORTED));
		}

		public void setVideoStabilization(boolean toggle) {
			set(KEY_VIDEO_STABILIZATION, toggle ? TRUE : FALSE);
		}

		public boolean getVideoStabilization() {
			return TRUE.equals(get(KEY_VIDEO_STABILIZATION));
		}

		public boolean isVideoStabilizationSupported() {
			return TRUE.equals(get(KEY_VIDEO_STABILIZATION_SUPPORTED));
		}

		// --- parsing ---

		private ArrayList<String> split(String str) {
			ArrayList<String> list = new ArrayList<String>();
			if (str == null)
				return list;
			for (String s : str.split(","))
				if (s.length() > 0)
					list.add(s);
			return list;
		}

		private ArrayList<Integer> splitInt(String str) {
			ArrayList<Integer> list = new ArrayList<Integer>();
			for (String s : split(str)) {
				try {
					list.add(Integer.parseInt(s.trim()));
				} catch (NumberFormatException e) {
				}
			}
			return list;
		}

		private ArrayList<Size> splitSize(String str) {
			ArrayList<Size> list = new ArrayList<Size>();
			for (String s : split(str)) {
				Size size = strToSize(s);
				if (size != null)
					list.add(size);
			}
			return list;
		}

		private Size strToSize(String str) {
			if (str == null)
				return null;
			int pos = str.indexOf('x');
			if (pos == -1)
				return null;
			try {
				return new Size(Integer.parseInt(str.substring(0, pos)), Integer.parseInt(str.substring(pos + 1)));
			} catch (NumberFormatException e) {
				return null;
			}
		}
	}
}
