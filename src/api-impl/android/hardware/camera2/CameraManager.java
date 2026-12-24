// SPDX-License-Identifier: GPL-3.0-only
package android.hardware.camera2;

import android.graphics.Rect;
import android.hardware.camera2.impl.ATLCameraBackend;
import android.hardware.camera2.impl.ATLCameraDevice;
import android.hardware.camera2.impl.ATLDispatcher;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Handler;
import android.util.Range;
import android.util.Rational;
import android.util.Size;
import android.util.SizeF;
import java.util.Collections;
import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.Executor;

/** camera2 entry point over ATL's PipeWire camera backend (tracker #1019, P8). */
public final class CameraManager {

	public static abstract class AvailabilityCallback {
		public void onCameraAvailable(String cameraId) {}

		public void onCameraUnavailable(String cameraId) {}

		public void onCameraAccessPrioritiesChanged() {}

		public void onPhysicalCameraAvailable(String cameraId, String physicalCameraId) {}

		public void onPhysicalCameraUnavailable(String cameraId, String physicalCameraId) {}
	}

	public static abstract class TorchCallback {
		public void onTorchModeUnavailable(String cameraId) {}

		public void onTorchModeChanged(String cameraId, boolean enabled) {}

		public void onTorchStrengthLevelChanged(String cameraId, int newStrengthLevel) {}
	}

	private final HashMap<AvailabilityCallback, ATLDispatcher> availabilityCallbacks = new HashMap<AvailabilityCallback, ATLDispatcher>();

	public CameraManager() {}

	public String[] getCameraIdList() throws CameraAccessException {
		ATLCameraBackend.Info[] list = ATLCameraBackend.list();
		String[] ids = new String[list.length];
		for (int i = 0; i < list.length; i++)
			ids[i] = list[i].id;
		return ids;
	}

	public Set<Set<String>> getConcurrentCameraIds() throws CameraAccessException {
		return Collections.emptySet();
	}

	public CameraCharacteristics getCameraCharacteristics(String cameraId) throws CameraAccessException {
		if (cameraId == null)
			throw new IllegalArgumentException("cameraId was null");
		ATLCameraBackend.Info info = ATLCameraBackend.get(cameraId);
		if (info == null)
			throw new IllegalArgumentException("Camera id " + cameraId + " does not match any currently connected camera device");
		return characteristics(info);
	}

	private static CameraCharacteristics characteristics(ATLCameraBackend.Info info) {
		CameraCharacteristics c = new CameraCharacteristics();
		Size[] sizes = new Size[info.sizes.length];
		for (int i = 0; i < sizes.length; i++)
			sizes[i] = new Size(info.sizes[i][0], info.sizes[i][1]);
		int maxW = info.sizes[0][0], maxH = info.sizes[0][1];
		c.set(CameraCharacteristics.LENS_FACING, info.facing == 1 ? CameraMetadata.LENS_FACING_FRONT : CameraMetadata.LENS_FACING_BACK);
		c.set(CameraCharacteristics.SENSOR_ORIENTATION, info.orientation);
		c.set(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL, CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY);
		c.set(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP, new StreamConfigurationMap(sizes));
		c.set(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM, 1.0f);
		c.set(CameraCharacteristics.SCALER_CROPPING_TYPE, CameraMetadata.SCALER_CROPPING_TYPE_CENTER_ONLY);
		c.set(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE, new Rect(0, 0, maxW, maxH));
		c.set(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE, new Rect(0, 0, maxW, maxH));
		c.set(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE, new Size(maxW, maxH));
		c.set(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE, new SizeF(4.8f, 3.6f));
		c.set(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE, CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN);
		c.set(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES, new float[] {2.0f});
		c.set(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS, new float[] {4.0f});
		c.set(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION, new int[] {CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF});
		c.set(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE, 0.0f); // fixed focus
		c.set(CameraCharacteristics.LENS_INFO_HYPERFOCAL_DISTANCE, 0.0f);
		c.set(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION, CameraMetadata.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED);
		c.set(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES, new int[] {CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_AUTO});
		c.set(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES, new int[] {CameraMetadata.CONTROL_AE_MODE_ON});
		c.set(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP, new Rational(1, 1));
		@SuppressWarnings("unchecked")
		Range<Integer>[] fps = (Range<Integer>[])new Range[] {new Range<Integer>(15, 30), new Range<Integer>(30, 30)};
		c.set(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES, fps);
		c.set(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE, new Range<Integer>(0, 0));
		c.set(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE, new Range<Float>(1.0f, 1.0f));
		c.set(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE, false);
		c.set(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES, new int[] {CameraMetadata.CONTROL_AF_MODE_OFF});
		c.set(CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS, new int[] {CameraMetadata.CONTROL_EFFECT_MODE_OFF});
		c.set(CameraCharacteristics.CONTROL_AVAILABLE_MODES, new int[] {CameraMetadata.CONTROL_MODE_AUTO});
		c.set(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES, new int[] {CameraMetadata.CONTROL_SCENE_MODE_DISABLED});
		c.set(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES, new int[] {CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF});
		c.set(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES, new int[] {CameraMetadata.CONTROL_AWB_MODE_AUTO});
		c.set(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE, false);
		c.set(CameraCharacteristics.CONTROL_MAX_REGIONS_AE, 0);
		c.set(CameraCharacteristics.CONTROL_MAX_REGIONS_AF, 0);
		c.set(CameraCharacteristics.CONTROL_MAX_REGIONS_AWB, 0);
		c.set(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES, new int[] {CameraMetadata.EDGE_MODE_OFF, CameraMetadata.EDGE_MODE_FAST});
		c.set(CameraCharacteristics.FLASH_INFO_AVAILABLE, false);
		c.set(CameraCharacteristics.JPEG_AVAILABLE_THUMBNAIL_SIZES, new Size[] {new Size(0, 0)});
		c.set(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES, new int[] {CameraMetadata.NOISE_REDUCTION_MODE_OFF, CameraMetadata.NOISE_REDUCTION_MODE_FAST});
		c.set(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES, new int[] {CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE});
		c.set(CameraCharacteristics.REQUEST_MAX_NUM_OUTPUT_PROC, 2);
		c.set(CameraCharacteristics.REQUEST_MAX_NUM_OUTPUT_PROC_STALLING, 1);
		c.set(CameraCharacteristics.REQUEST_MAX_NUM_OUTPUT_RAW, 0);
		c.set(CameraCharacteristics.REQUEST_MAX_NUM_INPUT_STREAMS, 0);
		c.set(CameraCharacteristics.REQUEST_PARTIAL_RESULT_COUNT, 1);
		c.set(CameraCharacteristics.REQUEST_PIPELINE_MAX_DEPTH, (byte)4);
		c.set(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES, new int[] {CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF});
		c.set(CameraCharacteristics.STATISTICS_INFO_MAX_FACE_COUNT, 0);
		c.set(CameraCharacteristics.SYNC_MAX_LATENCY, CameraMetadata.SYNC_MAX_LATENCY_UNKNOWN);
		c.set(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES, new int[] {CameraMetadata.TONEMAP_MODE_FAST});
		return c;
	}

	public void openCamera(String cameraId, CameraDevice.StateCallback callback, Handler handler) throws CameraAccessException {
		open(cameraId, callback, ATLDispatcher.of(handler));
	}

	public void openCamera(String cameraId, Executor executor, CameraDevice.StateCallback callback) throws CameraAccessException {
		open(cameraId, callback, ATLDispatcher.of(executor));
	}

	private void open(String cameraId, CameraDevice.StateCallback callback, ATLDispatcher dispatcher) throws CameraAccessException {
		if (cameraId == null)
			throw new IllegalArgumentException("cameraId was null");
		if (callback == null)
			throw new IllegalArgumentException("callback was null");
		if (!ATLCameraBackend.permissionGranted())
			throw new SecurityException("Lacking privileges to access camera service");
		ATLCameraBackend.Info info = ATLCameraBackend.get(cameraId);
		if (ATLCameraBackend.state() == ATLCameraBackend.State.DENIED)
			throw new CameraAccessException(CameraAccessException.CAMERA_DISABLED, "the desktop refused camera access");
		if (info == null)
			throw new IllegalArgumentException("Camera id " + cameraId + " does not match any currently connected camera device");
		new ATLCameraDevice(info, callback, dispatcher).announceOpened();
	}

	public void registerAvailabilityCallback(AvailabilityCallback callback, Handler handler) {
		addAvailability(callback, ATLDispatcher.of(handler));
	}

	public void registerAvailabilityCallback(Executor executor, AvailabilityCallback callback) {
		addAvailability(callback, ATLDispatcher.of(executor));
	}

	private void addAvailability(final AvailabilityCallback callback, ATLDispatcher dispatcher) {
		synchronized (availabilityCallbacks) {
			availabilityCallbacks.put(callback, dispatcher);
		}
		// as on Android, a new callback hears about every camera that is there now
		for (final ATLCameraBackend.Info info : ATLCameraBackend.list())
			dispatcher.post(new Runnable() {
				public void run() {
					callback.onCameraAvailable(info.id);
				}
			});
	}

	public void unregisterAvailabilityCallback(AvailabilityCallback callback) {
		synchronized (availabilityCallbacks) {
			availabilityCallbacks.remove(callback);
		}
	}

	public void registerTorchCallback(TorchCallback callback, Handler handler) {}

	public void registerTorchCallback(Executor executor, TorchCallback callback) {}

	public void unregisterTorchCallback(TorchCallback callback) {}

	public void setTorchMode(String cameraId, boolean enabled) throws CameraAccessException {
		throw new IllegalArgumentException("Camera " + cameraId + " has no flash unit");
	}

	public void turnOnTorchWithStrengthLevel(String cameraId, int torchStrength) throws CameraAccessException {
		throw new IllegalArgumentException("Camera " + cameraId + " has no flash unit");
	}

	public int getTorchStrengthLevel(String cameraId) throws CameraAccessException {
		throw new IllegalArgumentException("Camera " + cameraId + " has no flash unit");
	}
}
