// SPDX-License-Identifier: GPL-3.0-only
package android.hardware.camera2;

import android.graphics.Rect;
import android.hardware.camera2.params.MeteringRectangle;
import android.location.Location;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Settings and output surfaces for one capture (tracker #1019, P8). */
public final class CaptureRequest extends CameraMetadata<CaptureRequest.Key<?>> {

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
			return "CaptureRequest.Key(" + name + ")";
		}
	}

	private final HashMap<String, Object> values;
	private final ArrayList<Key<?>> keys;
	private final LinkedHashSet<Surface> targets;
	private final Object tag;
	private final int template;

	private CaptureRequest(Builder b) {
		values = new HashMap<String, Object>(b.values);
		keys = new ArrayList<Key<?>>(b.keys);
		targets = new LinkedHashSet<Surface>(b.targets);
		tag = b.tag;
		template = b.template;
	}

	@SuppressWarnings("unchecked")
	public <T> T get(Key<T> key) {
		return (T)values.get(key.getName());
	}

	@Override
	public List<Key<?>> getKeys() {
		return Collections.unmodifiableList(keys);
	}

	public Object getTag() {
		return tag;
	}

	public boolean isReprocess() {
		return false;
	}

	/** @hide */
	public Collection<Surface> getTargets() {
		return Collections.unmodifiableCollection(targets);
	}

	/** @hide the values by key name, for building results */
	public Map<String, Object> getValues() {
		return Collections.unmodifiableMap(values);
	}

	/** @hide */
	public int getTemplate() {
		return template;
	}

	public static final class Builder {
		private final HashMap<String, Object> values = new HashMap<String, Object>();
		private final ArrayList<Key<?>> keys = new ArrayList<Key<?>>();
		private final LinkedHashSet<Surface> targets = new LinkedHashSet<Surface>();
		private Object tag;
		private final int template;

		/** @hide created by CameraDevice.createCaptureRequest */
		public Builder(int template) {
			this.template = template;
		}

		/** @hide */
		public Builder(CaptureRequest from) {
			this.template = from.template;
			values.putAll(from.values);
			keys.addAll(from.keys);
			targets.addAll(from.targets);
			tag = from.tag;
		}

		public void addTarget(Surface outputTarget) {
			if (outputTarget == null)
				throw new IllegalArgumentException("output target must not be null");
			targets.add(outputTarget);
		}

		public void removeTarget(Surface outputTarget) {
			targets.remove(outputTarget);
		}

		public <T> void set(Key<T> key, T value) {
			if (!values.containsKey(key.getName()))
				keys.add(key);
			values.put(key.getName(), value);
		}

		@SuppressWarnings("unchecked")
		public <T> T get(Key<T> key) {
			return (T)values.get(key.getName());
		}

		public <T> void setPhysicalCameraKey(Key<T> key, T value, String physicalCameraId) {
			set(key, value);
		}

		public void setTag(Object tag) {
			this.tag = tag;
		}

		public CaptureRequest build() {
			return new CaptureRequest(this);
		}
	}

	private static final ArrayList<Key<?>> ALL = new ArrayList<Key<?>>();

	private static <T> Key<T> key(String name, Class<T> type) {
		Key<T> k = new Key<T>(name, type);
		ALL.add(k);
		return k;
	}

	/** @hide */
	public static List<Key<?>> allKeys() {
		return Collections.unmodifiableList(ALL);
	}

	public static final Key<Integer> COLOR_CORRECTION_MODE = key("android.colorCorrection.mode", Integer.class);
	public static final Key<Integer> COLOR_CORRECTION_ABERRATION_MODE = key("android.colorCorrection.aberrationMode", Integer.class);
	public static final Key<Integer> CONTROL_AE_ANTIBANDING_MODE = key("android.control.aeAntibandingMode", Integer.class);
	public static final Key<Integer> CONTROL_AE_EXPOSURE_COMPENSATION = key("android.control.aeExposureCompensation", Integer.class);
	public static final Key<Boolean> CONTROL_AE_LOCK = key("android.control.aeLock", Boolean.class);
	public static final Key<Integer> CONTROL_AE_MODE = key("android.control.aeMode", Integer.class);
	public static final Key<MeteringRectangle[]> CONTROL_AE_REGIONS = key("android.control.aeRegions", MeteringRectangle[].class);
	public static final Key<Integer> CONTROL_AE_PRECAPTURE_TRIGGER = key("android.control.aePrecaptureTrigger", Integer.class);
	@SuppressWarnings("unchecked")
	public static final Key<Range<Integer>> CONTROL_AE_TARGET_FPS_RANGE = key("android.control.aeTargetFpsRange", (Class<Range<Integer>>)(Class<?>)Range.class);
	public static final Key<Integer> CONTROL_AF_MODE = key("android.control.afMode", Integer.class);
	public static final Key<MeteringRectangle[]> CONTROL_AF_REGIONS = key("android.control.afRegions", MeteringRectangle[].class);
	public static final Key<Integer> CONTROL_AF_TRIGGER = key("android.control.afTrigger", Integer.class);
	public static final Key<Boolean> CONTROL_AWB_LOCK = key("android.control.awbLock", Boolean.class);
	public static final Key<Integer> CONTROL_AWB_MODE = key("android.control.awbMode", Integer.class);
	public static final Key<MeteringRectangle[]> CONTROL_AWB_REGIONS = key("android.control.awbRegions", MeteringRectangle[].class);
	public static final Key<Integer> CONTROL_CAPTURE_INTENT = key("android.control.captureIntent", Integer.class);
	public static final Key<Integer> CONTROL_EFFECT_MODE = key("android.control.effectMode", Integer.class);
	public static final Key<Integer> CONTROL_MODE = key("android.control.mode", Integer.class);
	public static final Key<Integer> CONTROL_SCENE_MODE = key("android.control.sceneMode", Integer.class);
	public static final Key<Integer> CONTROL_VIDEO_STABILIZATION_MODE = key("android.control.videoStabilizationMode", Integer.class);
	public static final Key<Integer> CONTROL_POST_RAW_SENSITIVITY_BOOST = key("android.control.postRawSensitivityBoost", Integer.class);
	public static final Key<Boolean> CONTROL_ENABLE_ZSL = key("android.control.enableZsl", Boolean.class);
	public static final Key<Float> CONTROL_ZOOM_RATIO = key("android.control.zoomRatio", Float.class);
	public static final Key<Integer> EDGE_MODE = key("android.edge.mode", Integer.class);
	public static final Key<Integer> FLASH_MODE = key("android.flash.mode", Integer.class);
	public static final Key<Integer> HOT_PIXEL_MODE = key("android.hotPixel.mode", Integer.class);
	public static final Key<Location> JPEG_GPS_LOCATION = key("android.jpeg.gpsLocation", Location.class);
	public static final Key<Integer> JPEG_ORIENTATION = key("android.jpeg.orientation", Integer.class);
	public static final Key<Byte> JPEG_QUALITY = key("android.jpeg.quality", Byte.class);
	public static final Key<Byte> JPEG_THUMBNAIL_QUALITY = key("android.jpeg.thumbnailQuality", Byte.class);
	public static final Key<Size> JPEG_THUMBNAIL_SIZE = key("android.jpeg.thumbnailSize", Size.class);
	public static final Key<Float> LENS_APERTURE = key("android.lens.aperture", Float.class);
	public static final Key<Float> LENS_FOCAL_LENGTH = key("android.lens.focalLength", Float.class);
	public static final Key<Float> LENS_FOCUS_DISTANCE = key("android.lens.focusDistance", Float.class);
	public static final Key<Integer> LENS_OPTICAL_STABILIZATION_MODE = key("android.lens.opticalStabilizationMode", Integer.class);
	public static final Key<Integer> NOISE_REDUCTION_MODE = key("android.noiseReduction.mode", Integer.class);
	public static final Key<Rect> SCALER_CROP_REGION = key("android.scaler.cropRegion", Rect.class);
	public static final Key<Long> SENSOR_EXPOSURE_TIME = key("android.sensor.exposureTime", Long.class);
	public static final Key<Long> SENSOR_FRAME_DURATION = key("android.sensor.frameDuration", Long.class);
	public static final Key<Integer> SENSOR_SENSITIVITY = key("android.sensor.sensitivity", Integer.class);
	public static final Key<Integer> SENSOR_TEST_PATTERN_MODE = key("android.sensor.testPatternMode", Integer.class);
	public static final Key<Integer> SHADING_MODE = key("android.shading.mode", Integer.class);
	public static final Key<Integer> STATISTICS_FACE_DETECT_MODE = key("android.statistics.faceDetectMode", Integer.class);
	public static final Key<Boolean> STATISTICS_HOT_PIXEL_MAP_MODE = key("android.statistics.hotPixelMapMode", Boolean.class);
	public static final Key<Integer> STATISTICS_LENS_SHADING_MAP_MODE = key("android.statistics.lensShadingMapMode", Integer.class);
	public static final Key<Integer> TONEMAP_MODE = key("android.tonemap.mode", Integer.class);
}
