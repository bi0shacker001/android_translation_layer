// SPDX-License-Identifier: GPL-3.0-only
package android.hardware.camera2;

import android.graphics.Rect;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.util.Range;
import android.util.Rational;
import android.util.Size;
import android.util.SizeF;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

/** What one camera can do. ATL fills it from the PipeWire camera's formats (tracker #1019, P8). */
public final class CameraCharacteristics extends CameraMetadata<CameraCharacteristics.Key<?>> {

	public static final class Key<T> {
		private final String name;
		private final Class<T> type;

		public Key(String name, Class<T> type) {
			this.name = name;
			this.type = type;
		}

		public String getName() {
			return name;
		}

		@Override
		public boolean equals(Object o) {
			return o instanceof Key && ((Key<?>)o).name.equals(name);
		}

		@Override
		public int hashCode() {
			return name.hashCode();
		}

		@Override
		public String toString() {
			return "CameraCharacteristics.Key(" + name + ")";
		}
	}

	private final HashMap<String, Object> values = new HashMap<String, Object>();
	private final ArrayList<Key<?>> keys = new ArrayList<Key<?>>();

	/** @hide built by CameraManager */
	public CameraCharacteristics() {}

	/** @hide */
	public <T> void set(Key<T> key, T value) {
		if (!values.containsKey(key.getName()))
			keys.add(key);
		values.put(key.getName(), value);
	}

	@SuppressWarnings("unchecked")
	public <T> T get(Key<T> key) {
		return (T)values.get(key.getName());
	}

	@Override
	public List<Key<?>> getKeys() {
		return Collections.unmodifiableList(keys);
	}

	public List<CaptureRequest.Key<?>> getAvailableCaptureRequestKeys() {
		return CaptureRequest.allKeys();
	}

	public List<CaptureResult.Key<?>> getAvailableCaptureResultKeys() {
		return CaptureResult.allKeys();
	}

	public List<CaptureRequest.Key<?>> getAvailableSessionKeys() {
		return Collections.emptyList();
	}

	public Set<String> getPhysicalCameraIds() {
		return Collections.emptySet();
	}

	public static final Key<Integer> LENS_FACING = new Key<Integer>("android.lens.facing", Integer.class);
	public static final Key<float[]> LENS_INFO_AVAILABLE_APERTURES = new Key<float[]>("android.lens.info.availableApertures", float[].class);
	public static final Key<float[]> LENS_INFO_AVAILABLE_FOCAL_LENGTHS = new Key<float[]>("android.lens.info.availableFocalLengths", float[].class);
	public static final Key<int[]> LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION = new Key<int[]>("android.lens.info.availableOpticalStabilization", int[].class);
	public static final Key<Float> LENS_INFO_MINIMUM_FOCUS_DISTANCE = new Key<Float>("android.lens.info.minimumFocusDistance", Float.class);
	public static final Key<Float> LENS_INFO_HYPERFOCAL_DISTANCE = new Key<Float>("android.lens.info.hyperfocalDistance", Float.class);
	public static final Key<Integer> LENS_INFO_FOCUS_DISTANCE_CALIBRATION = new Key<Integer>("android.lens.info.focusDistanceCalibration", Integer.class);
	public static final Key<Integer> SENSOR_ORIENTATION = new Key<Integer>("android.sensor.orientation", Integer.class);
	public static final Key<Rect> SENSOR_INFO_ACTIVE_ARRAY_SIZE = new Key<Rect>("android.sensor.info.activeArraySize", Rect.class);
	public static final Key<Rect> SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE = new Key<Rect>("android.sensor.info.preCorrectionActiveArraySize", Rect.class);
	public static final Key<Size> SENSOR_INFO_PIXEL_ARRAY_SIZE = new Key<Size>("android.sensor.info.pixelArraySize", Size.class);
	public static final Key<SizeF> SENSOR_INFO_PHYSICAL_SIZE = new Key<SizeF>("android.sensor.info.physicalSize", SizeF.class);
	public static final Key<Integer> SENSOR_INFO_TIMESTAMP_SOURCE = new Key<Integer>("android.sensor.info.timestampSource", Integer.class);
	public static final Key<Integer> INFO_SUPPORTED_HARDWARE_LEVEL = new Key<Integer>("android.info.supportedHardwareLevel", Integer.class);
	public static final Key<String> INFO_VERSION = new Key<String>("android.info.version", String.class);
	public static final Key<StreamConfigurationMap> SCALER_STREAM_CONFIGURATION_MAP = new Key<StreamConfigurationMap>("android.scaler.streamConfigurationMap", StreamConfigurationMap.class);
	public static final Key<Float> SCALER_AVAILABLE_MAX_DIGITAL_ZOOM = new Key<Float>("android.scaler.availableMaxDigitalZoom", Float.class);
	public static final Key<Integer> SCALER_CROPPING_TYPE = new Key<Integer>("android.scaler.croppingType", Integer.class);
	public static final Key<int[]> CONTROL_AE_AVAILABLE_ANTIBANDING_MODES = new Key<int[]>("android.control.aeAvailableAntibandingModes", int[].class);
	@SuppressWarnings("unchecked")
	public static final Key<Range<Integer>[]> CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES = new Key<Range<Integer>[]>("android.control.aeAvailableTargetFpsRanges", (Class<Range<Integer>[]>)(Class<?>)Range[].class);
	@SuppressWarnings("unchecked")
	public static final Key<Range<Integer>> CONTROL_AE_COMPENSATION_RANGE = new Key<Range<Integer>>("android.control.aeCompensationRange", (Class<Range<Integer>>)(Class<?>)Range.class);
	@SuppressWarnings("unchecked")
	public static final Key<Range<Float>> CONTROL_ZOOM_RATIO_RANGE = new Key<Range<Float>>("android.control.zoomRatioRange", (Class<Range<Float>>)(Class<?>)Range.class);
	public static final Key<int[]> CONTROL_AE_AVAILABLE_MODES = new Key<int[]>("android.control.aeAvailableModes", int[].class);
	public static final Key<Rational> CONTROL_AE_COMPENSATION_STEP = new Key<Rational>("android.control.aeCompensationStep", Rational.class);
	public static final Key<Boolean> CONTROL_AE_LOCK_AVAILABLE = new Key<Boolean>("android.control.aeLockAvailable", Boolean.class);
	public static final Key<int[]> CONTROL_AF_AVAILABLE_MODES = new Key<int[]>("android.control.afAvailableModes", int[].class);
	public static final Key<int[]> CONTROL_AVAILABLE_EFFECTS = new Key<int[]>("android.control.availableEffects", int[].class);
	public static final Key<int[]> CONTROL_AVAILABLE_MODES = new Key<int[]>("android.control.availableModes", int[].class);
	public static final Key<int[]> CONTROL_AVAILABLE_SCENE_MODES = new Key<int[]>("android.control.availableSceneModes", int[].class);
	public static final Key<int[]> CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES = new Key<int[]>("android.control.availableVideoStabilizationModes", int[].class);
	public static final Key<int[]> CONTROL_AWB_AVAILABLE_MODES = new Key<int[]>("android.control.awbAvailableModes", int[].class);
	public static final Key<Boolean> CONTROL_AWB_LOCK_AVAILABLE = new Key<Boolean>("android.control.awbLockAvailable", Boolean.class);
	public static final Key<Integer> CONTROL_MAX_REGIONS_AE = new Key<Integer>("android.control.maxRegionsAe", Integer.class);
	public static final Key<Integer> CONTROL_MAX_REGIONS_AF = new Key<Integer>("android.control.maxRegionsAf", Integer.class);
	public static final Key<Integer> CONTROL_MAX_REGIONS_AWB = new Key<Integer>("android.control.maxRegionsAwb", Integer.class);
	public static final Key<int[]> EDGE_AVAILABLE_EDGE_MODES = new Key<int[]>("android.edge.availableEdgeModes", int[].class);
	public static final Key<Boolean> FLASH_INFO_AVAILABLE = new Key<Boolean>("android.flash.info.available", Boolean.class);
	public static final Key<Size[]> JPEG_AVAILABLE_THUMBNAIL_SIZES = new Key<Size[]>("android.jpeg.availableThumbnailSizes", Size[].class);
	public static final Key<int[]> NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES = new Key<int[]>("android.noiseReduction.availableNoiseReductionModes", int[].class);
	public static final Key<int[]> REQUEST_AVAILABLE_CAPABILITIES = new Key<int[]>("android.request.availableCapabilities", int[].class);
	public static final Key<Integer> REQUEST_MAX_NUM_OUTPUT_PROC = new Key<Integer>("android.request.maxNumOutputProc", Integer.class);
	public static final Key<Integer> REQUEST_MAX_NUM_OUTPUT_PROC_STALLING = new Key<Integer>("android.request.maxNumOutputProcStalling", Integer.class);
	public static final Key<Integer> REQUEST_MAX_NUM_OUTPUT_RAW = new Key<Integer>("android.request.maxNumOutputRaw", Integer.class);
	public static final Key<Integer> REQUEST_MAX_NUM_INPUT_STREAMS = new Key<Integer>("android.request.maxNumInputStreams", Integer.class);
	public static final Key<Integer> REQUEST_PARTIAL_RESULT_COUNT = new Key<Integer>("android.request.partialResultCount", Integer.class);
	public static final Key<Byte> REQUEST_PIPELINE_MAX_DEPTH = new Key<Byte>("android.request.pipelineMaxDepth", Byte.class);
	public static final Key<int[]> STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES = new Key<int[]>("android.statistics.info.availableFaceDetectModes", int[].class);
	public static final Key<Integer> STATISTICS_INFO_MAX_FACE_COUNT = new Key<Integer>("android.statistics.info.maxFaceCount", Integer.class);
	public static final Key<Integer> SYNC_MAX_LATENCY = new Key<Integer>("android.sync.maxLatency", Integer.class);
	public static final Key<int[]> TONEMAP_AVAILABLE_TONE_MAP_MODES = new Key<int[]>("android.tonemap.availableToneMapModes", int[].class);
}
