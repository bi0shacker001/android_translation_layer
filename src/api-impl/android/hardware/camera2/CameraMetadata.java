// SPDX-License-Identifier: GPL-3.0-only
package android.hardware.camera2;

import java.util.List;

/** Base of CameraCharacteristics, CaptureRequest and CaptureResult, with the metadata enum values. */
public abstract class CameraMetadata<TKey> {
	protected CameraMetadata() {}

	public abstract List<TKey> getKeys();

	public static final int LENS_FACING_FRONT = 0;
	public static final int LENS_FACING_BACK = 1;
	public static final int LENS_FACING_EXTERNAL = 2;

	public static final int LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED = 0;
	public static final int LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE = 1;
	public static final int LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED = 2;
	public static final int LENS_OPTICAL_STABILIZATION_MODE_OFF = 0;
	public static final int LENS_OPTICAL_STABILIZATION_MODE_ON = 1;
	public static final int LENS_STATE_STATIONARY = 0;
	public static final int LENS_STATE_MOVING = 1;

	public static final int INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED = 0;
	public static final int INFO_SUPPORTED_HARDWARE_LEVEL_FULL = 1;
	public static final int INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY = 2;
	public static final int INFO_SUPPORTED_HARDWARE_LEVEL_3 = 3;
	public static final int INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL = 4;

	public static final int REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE = 0;
	public static final int REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR = 1;
	public static final int REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING = 2;
	public static final int REQUEST_AVAILABLE_CAPABILITIES_RAW = 3;
	public static final int REQUEST_AVAILABLE_CAPABILITIES_PRIVATE_REPROCESSING = 4;
	public static final int REQUEST_AVAILABLE_CAPABILITIES_READ_SENSOR_SETTINGS = 5;
	public static final int REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE = 6;
	public static final int REQUEST_AVAILABLE_CAPABILITIES_YUV_REPROCESSING = 7;
	public static final int REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT = 8;
	public static final int REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO = 9;
	public static final int REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA = 11;

	public static final int SCALER_CROPPING_TYPE_CENTER_ONLY = 0;
	public static final int SCALER_CROPPING_TYPE_FREEFORM = 1;

	public static final int SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN = 0;
	public static final int SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME = 1;

	public static final int SYNC_MAX_LATENCY_PER_FRAME_CONTROL = 0;
	public static final int SYNC_MAX_LATENCY_UNKNOWN = -1;

	public static final int COLOR_CORRECTION_MODE_TRANSFORM_MATRIX = 0;
	public static final int COLOR_CORRECTION_MODE_FAST = 1;
	public static final int COLOR_CORRECTION_MODE_HIGH_QUALITY = 2;

	public static final int CONTROL_AE_ANTIBANDING_MODE_OFF = 0;
	public static final int CONTROL_AE_ANTIBANDING_MODE_50HZ = 1;
	public static final int CONTROL_AE_ANTIBANDING_MODE_60HZ = 2;
	public static final int CONTROL_AE_ANTIBANDING_MODE_AUTO = 3;

	public static final int CONTROL_AE_MODE_OFF = 0;
	public static final int CONTROL_AE_MODE_ON = 1;
	public static final int CONTROL_AE_MODE_ON_AUTO_FLASH = 2;
	public static final int CONTROL_AE_MODE_ON_ALWAYS_FLASH = 3;
	public static final int CONTROL_AE_MODE_ON_AUTO_FLASH_REDEYE = 4;
	public static final int CONTROL_AE_MODE_ON_EXTERNAL_FLASH = 5;

	public static final int CONTROL_AE_PRECAPTURE_TRIGGER_IDLE = 0;
	public static final int CONTROL_AE_PRECAPTURE_TRIGGER_START = 1;
	public static final int CONTROL_AE_PRECAPTURE_TRIGGER_CANCEL = 2;

	public static final int CONTROL_AE_STATE_INACTIVE = 0;
	public static final int CONTROL_AE_STATE_SEARCHING = 1;
	public static final int CONTROL_AE_STATE_CONVERGED = 2;
	public static final int CONTROL_AE_STATE_LOCKED = 3;
	public static final int CONTROL_AE_STATE_FLASH_REQUIRED = 4;
	public static final int CONTROL_AE_STATE_PRECAPTURE = 5;

	public static final int CONTROL_AF_MODE_OFF = 0;
	public static final int CONTROL_AF_MODE_AUTO = 1;
	public static final int CONTROL_AF_MODE_MACRO = 2;
	public static final int CONTROL_AF_MODE_CONTINUOUS_VIDEO = 3;
	public static final int CONTROL_AF_MODE_CONTINUOUS_PICTURE = 4;
	public static final int CONTROL_AF_MODE_EDOF = 5;

	public static final int CONTROL_AF_STATE_INACTIVE = 0;
	public static final int CONTROL_AF_STATE_PASSIVE_SCAN = 1;
	public static final int CONTROL_AF_STATE_PASSIVE_FOCUSED = 2;
	public static final int CONTROL_AF_STATE_ACTIVE_SCAN = 3;
	public static final int CONTROL_AF_STATE_FOCUSED_LOCKED = 4;
	public static final int CONTROL_AF_STATE_NOT_FOCUSED_LOCKED = 5;
	public static final int CONTROL_AF_STATE_PASSIVE_UNFOCUSED = 6;

	public static final int CONTROL_AF_TRIGGER_IDLE = 0;
	public static final int CONTROL_AF_TRIGGER_START = 1;
	public static final int CONTROL_AF_TRIGGER_CANCEL = 2;

	public static final int CONTROL_AWB_MODE_OFF = 0;
	public static final int CONTROL_AWB_MODE_AUTO = 1;
	public static final int CONTROL_AWB_MODE_INCANDESCENT = 2;
	public static final int CONTROL_AWB_MODE_FLUORESCENT = 3;
	public static final int CONTROL_AWB_MODE_WARM_FLUORESCENT = 4;
	public static final int CONTROL_AWB_MODE_DAYLIGHT = 5;
	public static final int CONTROL_AWB_MODE_CLOUDY_DAYLIGHT = 6;
	public static final int CONTROL_AWB_MODE_TWILIGHT = 7;
	public static final int CONTROL_AWB_MODE_SHADE = 8;

	public static final int CONTROL_AWB_STATE_INACTIVE = 0;
	public static final int CONTROL_AWB_STATE_SEARCHING = 1;
	public static final int CONTROL_AWB_STATE_CONVERGED = 2;
	public static final int CONTROL_AWB_STATE_LOCKED = 3;

	public static final int CONTROL_CAPTURE_INTENT_CUSTOM = 0;
	public static final int CONTROL_CAPTURE_INTENT_PREVIEW = 1;
	public static final int CONTROL_CAPTURE_INTENT_STILL_CAPTURE = 2;
	public static final int CONTROL_CAPTURE_INTENT_VIDEO_RECORD = 3;
	public static final int CONTROL_CAPTURE_INTENT_VIDEO_SNAPSHOT = 4;
	public static final int CONTROL_CAPTURE_INTENT_ZERO_SHUTTER_LAG = 5;
	public static final int CONTROL_CAPTURE_INTENT_MANUAL = 6;

	public static final int CONTROL_EFFECT_MODE_OFF = 0;
	public static final int CONTROL_MODE_OFF = 0;
	public static final int CONTROL_MODE_AUTO = 1;
	public static final int CONTROL_MODE_USE_SCENE_MODE = 2;
	public static final int CONTROL_MODE_OFF_KEEP_STATE = 3;
	public static final int CONTROL_SCENE_MODE_DISABLED = 0;
	public static final int CONTROL_SCENE_MODE_FACE_PRIORITY = 1;
	public static final int CONTROL_VIDEO_STABILIZATION_MODE_OFF = 0;
	public static final int CONTROL_VIDEO_STABILIZATION_MODE_ON = 1;

	public static final int EDGE_MODE_OFF = 0;
	public static final int EDGE_MODE_FAST = 1;
	public static final int EDGE_MODE_HIGH_QUALITY = 2;

	public static final int FLASH_MODE_OFF = 0;
	public static final int FLASH_MODE_SINGLE = 1;
	public static final int FLASH_MODE_TORCH = 2;
	public static final int FLASH_STATE_UNAVAILABLE = 0;
	public static final int FLASH_STATE_CHARGING = 1;
	public static final int FLASH_STATE_READY = 2;
	public static final int FLASH_STATE_FIRED = 3;
	public static final int FLASH_STATE_PARTIAL = 4;

	public static final int NOISE_REDUCTION_MODE_OFF = 0;
	public static final int NOISE_REDUCTION_MODE_FAST = 1;
	public static final int NOISE_REDUCTION_MODE_HIGH_QUALITY = 2;

	public static final int STATISTICS_FACE_DETECT_MODE_OFF = 0;
	public static final int STATISTICS_FACE_DETECT_MODE_SIMPLE = 1;
	public static final int STATISTICS_FACE_DETECT_MODE_FULL = 2;
	public static final int STATISTICS_LENS_SHADING_MAP_MODE_OFF = 0;

	public static final int TONEMAP_MODE_CONTRAST_CURVE = 0;
	public static final int TONEMAP_MODE_FAST = 1;
	public static final int TONEMAP_MODE_HIGH_QUALITY = 2;

	public static final int HOT_PIXEL_MODE_OFF = 0;
	public static final int HOT_PIXEL_MODE_FAST = 1;
	public static final int SHADING_MODE_OFF = 0;
	public static final int SHADING_MODE_FAST = 1;
}
