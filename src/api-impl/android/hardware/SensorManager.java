package android.hardware;

import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * ATL's SensorManager (tracker #1019, piece P10).
 *
 * Four base sensors come from the native backend (sensors/sensor_backend.c):
 * the accelerometer, ambient light, proximity and a compass heading, read from
 * the raw IIO accelerometer, iio-sensor-proxy, or virtual sensors on machines
 * without any. Every Android sensor type that can honestly be served from those
 * is listed and derived here; the rest (gyroscope, pressure, step counter, ...)
 * are absent, so getDefaultSensor() returns null for them as on a phone that
 * lacks them.
 *
 * The static helpers (getRotationMatrix, getOrientation, ...) follow AOSP.
 */
public class SensorManager {

	public static final int SENSOR_DELAY_FASTEST = 0;
	public static final int SENSOR_DELAY_GAME = 1;
	public static final int SENSOR_DELAY_UI = 2;
	public static final int SENSOR_DELAY_NORMAL = 3;

	public static final int SENSOR_STATUS_NO_CONTACT = -1;
	public static final int SENSOR_STATUS_UNRELIABLE = 0;
	public static final int SENSOR_STATUS_ACCURACY_LOW = 1;
	public static final int SENSOR_STATUS_ACCURACY_MEDIUM = 2;
	public static final int SENSOR_STATUS_ACCURACY_HIGH = 3;

	public static final float STANDARD_GRAVITY = 9.80665f;
	public static final float GRAVITY_SUN = 275.0f;
	public static final float GRAVITY_MERCURY = 3.70f;
	public static final float GRAVITY_VENUS = 8.87f;
	public static final float GRAVITY_EARTH = 9.80665f;
	public static final float GRAVITY_MOON = 1.6f;
	public static final float GRAVITY_MARS = 3.71f;
	public static final float GRAVITY_JUPITER = 23.12f;
	public static final float GRAVITY_SATURN = 8.96f;
	public static final float GRAVITY_URANUS = 8.69f;
	public static final float GRAVITY_NEPTUNE = 11.0f;
	public static final float GRAVITY_PLUTO = 0.6f;
	public static final float GRAVITY_DEATH_STAR_I = 0.000000353036145f;
	public static final float GRAVITY_THE_ISLAND = 4.815162342f;

	public static final float MAGNETIC_FIELD_EARTH_MAX = 60.0f;
	public static final float MAGNETIC_FIELD_EARTH_MIN = 30.0f;
	public static final float PRESSURE_STANDARD_ATMOSPHERE = 1013.25f;

	public static final float LIGHT_SUNLIGHT_MAX = 120000.0f;
	public static final float LIGHT_SUNLIGHT = 110000.0f;
	public static final float LIGHT_SHADE = 20000.0f;
	public static final float LIGHT_OVERCAST = 10000.0f;
	public static final float LIGHT_SUNRISE = 400.0f;
	public static final float LIGHT_CLOUDY = 100.0f;
	public static final float LIGHT_FULLMOON = 0.25f;
	public static final float LIGHT_NO_MOON = 0.001f;

	public static final int AXIS_X = 1;
	public static final int AXIS_Y = 2;
	public static final int AXIS_Z = 3;
	public static final int AXIS_MINUS_X = AXIS_X | 0x80;
	public static final int AXIS_MINUS_Y = AXIS_Y | 0x80;
	public static final int AXIS_MINUS_Z = AXIS_Z | 0x80;

	@Deprecated public static final int SENSOR_ORIENTATION = 1 << 0;
	@Deprecated public static final int SENSOR_ACCELEROMETER = 1 << 1;
	@Deprecated public static final int SENSOR_TEMPERATURE = 1 << 2;
	@Deprecated public static final int SENSOR_MAGNETIC_FIELD = 1 << 3;
	@Deprecated public static final int SENSOR_LIGHT = 1 << 4;
	@Deprecated public static final int SENSOR_PROXIMITY = 1 << 5;
	@Deprecated public static final int SENSOR_TRICORDER = 1 << 6;
	@Deprecated public static final int SENSOR_ORIENTATION_RAW = 1 << 7;
	@Deprecated public static final int SENSOR_ALL = 0x7F;
	@Deprecated public static final int SENSOR_MIN = SENSOR_ORIENTATION;
	@Deprecated public static final int SENSOR_MAX = ((SENSOR_ALL + 1) >> 1);
	@Deprecated public static final int DATA_X = 0;
	@Deprecated public static final int DATA_Y = 1;
	@Deprecated public static final int DATA_Z = 2;
	@Deprecated public static final int RAW_DATA_INDEX = 3;
	@Deprecated public static final int RAW_DATA_X = 3;
	@Deprecated public static final int RAW_DATA_Y = 4;
	@Deprecated public static final int RAW_DATA_Z = 5;

	/* base sensors, as numbered in sensor_backend.h */
	static final int BASE_ACCEL = 0;
	static final int BASE_LIGHT = 1;
	static final int BASE_PROXIMITY = 2;
	static final int BASE_COMPASS = 3;

	/* sources, as numbered in sensor_backend.h */
	static final int SOURCE_NONE = 0;
	static final int SOURCE_IIO = 1;
	static final int SOURCE_PROXY = 2;
	static final int SOURCE_VIRTUAL = 3;

	static final String VENDOR = "Onii Rainbow ATL";

	private static List<Sensor> sSensors;
	private static final ArrayList<Registration> sRegistrations = new ArrayList<Registration>();

	public SensorManager() {}

	/* ---- the sensor list ---- */

	private static String sourceLabel(int source) {
		switch (source) {
			case SOURCE_IIO:
				return "iio";
			case SOURCE_PROXY:
				return "iio-sensor-proxy";
			case SOURCE_VIRTUAL:
				return "virtual";
			default:
				return "none";
		}
	}

	private static synchronized List<Sensor> sensors() {
		if (sSensors != null)
			return sSensors;
		int accel = nativeSource(BASE_ACCEL);
		int light = nativeSource(BASE_LIGHT);
		int prox = nativeSource(BASE_PROXIMITY);
		int compass = nativeSource(BASE_COMPASS);
		ArrayList<Sensor> list = new ArrayList<Sensor>();
		int handle = 1;
		if (accel != SOURCE_NONE) {
			String from = " (" + sourceLabel(accel) + ")";
			list.add(new Sensor(Sensor.TYPE_ACCELEROMETER, "Accelerometer" + from, VENDOR, 4 * STANDARD_GRAVITY, 0.0096f, 0.2f, 10000, handle++));
			list.add(new Sensor(Sensor.TYPE_GRAVITY, "Gravity" + from, VENDOR, 2 * STANDARD_GRAVITY, 0.0096f, 0.2f, 10000, handle++));
			list.add(new Sensor(Sensor.TYPE_LINEAR_ACCELERATION, "Linear acceleration" + from, VENDOR, 4 * STANDARD_GRAVITY, 0.0096f, 0.2f, 10000, handle++));
			list.add(new Sensor(Sensor.TYPE_GAME_ROTATION_VECTOR, "Game rotation vector" + from, VENDOR, 1.0f, 5.96e-8f, 0.2f, 10000, handle++));
			list.add(new Sensor(Sensor.TYPE_ORIENTATION, "Orientation" + from, VENDOR, 360.0f, 1.0f, 0.2f, 10000, handle++));
			if (compass != SOURCE_NONE) {
				String both = " (" + sourceLabel(accel) + ", compass " + sourceLabel(compass) + ")";
				list.add(new Sensor(Sensor.TYPE_MAGNETIC_FIELD, "Magnetic field" + both, VENDOR, 2000.0f, 0.1f, 0.5f, 20000, handle++));
				list.add(new Sensor(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED, "Magnetic field, uncalibrated" + both, VENDOR, 2000.0f, 0.1f, 0.5f, 20000, handle++));
				list.add(new Sensor(Sensor.TYPE_ROTATION_VECTOR, "Rotation vector" + both, VENDOR, 1.0f, 5.96e-8f, 0.7f, 20000, handle++));
				list.add(new Sensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR, "Geomagnetic rotation vector" + both, VENDOR, 1.0f, 5.96e-8f, 0.7f, 20000, handle++));
			}
		}
		if (light != SOURCE_NONE)
			list.add(new Sensor(Sensor.TYPE_LIGHT, "Ambient light (" + sourceLabel(light) + ")", VENDOR, LIGHT_SUNLIGHT_MAX, 1.0f, 0.1f, 0, handle++));
		if (prox != SOURCE_NONE)
			list.add(new Sensor(Sensor.TYPE_PROXIMITY, "Proximity (" + sourceLabel(prox) + ")", VENDOR, 5.0f, 5.0f, 0.1f, 0, handle++));
		sSensors = Collections.unmodifiableList(list);
		return sSensors;
	}

	public List<Sensor> getSensorList(int type) {
		ArrayList<Sensor> out = new ArrayList<Sensor>();
		for (Sensor s : sensors())
			if (type == Sensor.TYPE_ALL || s.getType() == type)
				out.add(s);
		return Collections.unmodifiableList(out);
	}

	public List<Sensor> getDynamicSensorList(int type) {
		return Collections.<Sensor>emptyList();
	}

	public boolean isDynamicSensorDiscoverySupported() {
		return false;
	}

	public Sensor getDefaultSensor(int type) {
		for (Sensor s : sensors())
			if (s.getType() == type)
				return s;
		return null;
	}

	public Sensor getDefaultSensor(int type, boolean wakeUp) {
		return wakeUp ? null : getDefaultSensor(type);
	}

	/* ---- listeners ---- */

	private static int periodMs(int samplingPeriodUs) {
		switch (samplingPeriodUs) {
			case SENSOR_DELAY_FASTEST:
				return 10;
			case SENSOR_DELAY_GAME:
				return 20;
			case SENSOR_DELAY_UI:
				return 66;
			case SENSOR_DELAY_NORMAL:
				return 200;
			default:
				return Math.max(10, samplingPeriodUs / 1000);
		}
	}

	private static int[] basesFor(int type) {
		switch (type) {
			case Sensor.TYPE_ACCELEROMETER:
			case Sensor.TYPE_GRAVITY:
			case Sensor.TYPE_LINEAR_ACCELERATION:
			case Sensor.TYPE_GAME_ROTATION_VECTOR:
				return new int[] {BASE_ACCEL};
			case Sensor.TYPE_ORIENTATION:
				return nativeSource(BASE_COMPASS) != SOURCE_NONE ? new int[] {BASE_ACCEL, BASE_COMPASS} : new int[] {BASE_ACCEL};
			case Sensor.TYPE_MAGNETIC_FIELD:
			case Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED:
			case Sensor.TYPE_ROTATION_VECTOR:
			case Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR:
				return new int[] {BASE_ACCEL, BASE_COMPASS};
			case Sensor.TYPE_LIGHT:
				return new int[] {BASE_LIGHT};
			case Sensor.TYPE_PROXIMITY:
				return new int[] {BASE_PROXIMITY};
			default:
				return null;
		}
	}

	public boolean registerListener(SensorEventListener listener, Sensor sensor, int samplingPeriodUs) {
		return registerListener(listener, sensor, samplingPeriodUs, 0, null);
	}

	public boolean registerListener(SensorEventListener listener, Sensor sensor, int samplingPeriodUs, int maxReportLatencyUs) {
		return registerListener(listener, sensor, samplingPeriodUs, maxReportLatencyUs, null);
	}

	public boolean registerListener(SensorEventListener listener, Sensor sensor, int samplingPeriodUs, Handler handler) {
		return registerListener(listener, sensor, samplingPeriodUs, 0, handler);
	}

	public boolean registerListener(SensorEventListener listener, Sensor sensor, int samplingPeriodUs, int maxReportLatencyUs, Handler handler) {
		if (listener == null || sensor == null || !sensors().contains(sensor))
			return false;
		int[] bases = basesFor(sensor.getType());
		if (bases == null)
			return false;
		synchronized (sRegistrations) {
			for (Registration r : sRegistrations)
				if (r.listener == listener && r.sensor == sensor)
					return true; /* already registered, as on Android */
		}
		Registration r = new Registration(listener, sensor, handler);
		synchronized (sRegistrations) {
			sRegistrations.add(r);
		}
		int ms = periodMs(samplingPeriodUs);
		for (int i = 0; i < bases.length; i++) {
			/* the compass only feeds the accelerometer-driven output, so read it at the UI rate */
			int period = bases[i] == BASE_COMPASS ? Math.max(ms, 50) : ms;
			r.feeds[i] = nativeSubscribe(bases[i], period, new Feed(r));
		}
		return true;
	}

	public void unregisterListener(SensorEventListener listener) {
		unregisterListener(listener, null);
	}

	public void unregisterListener(SensorEventListener listener, Sensor sensor) {
		ArrayList<Registration> gone = new ArrayList<Registration>();
		synchronized (sRegistrations) {
			for (Registration r : sRegistrations)
				if (r.listener == listener && (sensor == null || r.sensor == sensor))
					gone.add(r);
			sRegistrations.removeAll(gone);
		}
		for (Registration r : gone)
			r.stop();
	}

	public boolean flush(SensorEventListener listener) {
		if (!(listener instanceof SensorEventListener2))
			return true;
		final SensorEventListener2 l2 = (SensorEventListener2)listener;
		ArrayList<Registration> mine = new ArrayList<Registration>();
		synchronized (sRegistrations) {
			for (Registration r : sRegistrations)
				if (r.listener == listener)
					mine.add(r);
		}
		for (final Registration r : mine)
			r.post(new Runnable() {
				public void run() {
					l2.onFlushCompleted(r.sensor);
				}
			});
		return true;
	}

	/** Called on ATL's UI thread by the native backend. */
	static final class Feed {
		final Registration registration;

		Feed(Registration registration) {
			this.registration = registration;
		}

		void onNativeEvent(int base, float[] values, long timestampNs) {
			registration.onBase(base, values, timestampNs);
		}
	}

	static final class Registration {
		final SensorEventListener listener;
		final Sensor sensor;
		final Handler handler;
		final long[] feeds = new long[2];
		final int type;
		volatile boolean active = true;
		boolean accuracySent;
		final float[] accel = new float[3];
		float[] gravity;
		float heading = Float.NaN;
		final float[] R = new float[9];
		final float[] north = new float[3];
		final float[] up = new float[3];

		Registration(SensorEventListener listener, Sensor sensor, Handler handler) {
			this.listener = listener;
			this.sensor = sensor;
			this.handler = handler;
			this.type = sensor.getType();
		}

		void stop() {
			active = false;
			for (int i = 0; i < feeds.length; i++) {
				if (feeds[i] != 0)
					nativeUnsubscribe(feeds[i]);
				feeds[i] = 0;
			}
		}

		void post(Runnable r) {
			if (handler == null || handler.getLooper() == Looper.getMainLooper())
				r.run();
			else
				handler.post(r);
		}

		int accuracy() {
			/* iio-sensor-proxy gives the accelerometer as one of six orientations only */
			if (nativeSource(BASE_ACCEL) == SOURCE_PROXY && type != Sensor.TYPE_LIGHT && type != Sensor.TYPE_PROXIMITY)
				return SENSOR_STATUS_ACCURACY_MEDIUM;
			return SENSOR_STATUS_ACCURACY_HIGH;
		}

		void onBase(int base, float[] values, long ts) {
			if (!active)
				return;
			switch (base) {
				case BASE_COMPASS:
					heading = values[0];
					return; /* output follows the accelerometer's rate */
				case BASE_LIGHT:
				case BASE_PROXIMITY:
					emit(new float[] {values[0], 0, 0}, ts);
					return;
				case BASE_ACCEL:
					System.arraycopy(values, 0, accel, 0, 3);
					onAccel(ts);
					return;
			}
		}

		private void onAccel(long ts) {
			switch (type) {
				case Sensor.TYPE_ACCELEROMETER:
					emit(accel.clone(), ts);
					return;
				case Sensor.TYPE_GRAVITY:
				case Sensor.TYPE_LINEAR_ACCELERATION: {
					if (gravity == null) {
						gravity = accel.clone();
					} else {
						final float alpha = 0.8f;
						for (int i = 0; i < 3; i++)
							gravity[i] = alpha * gravity[i] + (1 - alpha) * accel[i];
					}
					if (type == Sensor.TYPE_GRAVITY)
						emit(gravity.clone(), ts);
					else
						emit(new float[] {accel[0] - gravity[0], accel[1] - gravity[1], accel[2] - gravity[2]}, ts);
					return;
				}
				case Sensor.TYPE_GAME_ROTATION_VECTOR: {
					if (!SensorFusion.rotationMatrix(accel, Float.NaN, R, null, null))
						return;
					float[] q = new float[4];
					SensorFusion.quaternion(R, q);
					emit(q, ts);
					return;
				}
				case Sensor.TYPE_ROTATION_VECTOR:
				case Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR: {
					if (Float.isNaN(heading) || !SensorFusion.rotationMatrix(accel, heading, R, null, null))
						return;
					float[] q = new float[5];
					SensorFusion.quaternion(R, q);
					q[4] = (float)Math.toRadians(10); /* heading accuracy estimate */
					emit(q, ts);
					return;
				}
				case Sensor.TYPE_MAGNETIC_FIELD:
				case Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED: {
					if (Float.isNaN(heading) || !SensorFusion.rotationMatrix(accel, heading, R, north, up))
						return;
					float[] m = new float[type == Sensor.TYPE_MAGNETIC_FIELD ? 3 : 6];
					SensorFusion.magneticField(north, up, m);
					emit(m, ts);
					return;
				}
				case Sensor.TYPE_ORIENTATION: {
					if (!SensorFusion.rotationMatrix(accel, heading, R, null, null))
						return;
					float[] o = new float[3];
					getOrientation(R, o);
					float azimuth = (float)Math.toDegrees(o[0]);
					if (azimuth < 0)
						azimuth += 360;
					emit(new float[] {azimuth, (float)Math.toDegrees(o[1]), (float)-Math.toDegrees(o[2])}, ts);
					return;
				}
			}
		}

		private void emit(final float[] values, final long ts) {
			final int acc = accuracy();
			final boolean firstEvent = !accuracySent;
			accuracySent = true;
			post(new Runnable() {
				public void run() {
					if (!active)
						return;
					if (firstEvent)
						listener.onAccuracyChanged(sensor, acc);
					listener.onSensorChanged(new SensorEvent(sensor, acc, ts, values));
				}
			});
		}
	}

	/* ---- AOSP math helpers ---- */

	public static boolean getRotationMatrix(float[] R, float[] I, float[] gravity, float[] geomagnetic) {
		float Ax = gravity[0];
		float Ay = gravity[1];
		float Az = gravity[2];
		final float normsqA = (Ax * Ax + Ay * Ay + Az * Az);
		final float g = 9.81f;
		final float freeFallGravitySquared = 0.01f * g * g;
		if (normsqA < freeFallGravitySquared)
			return false; /* free fall: no way to know which way is up */
		final float Ex = geomagnetic[0];
		final float Ey = geomagnetic[1];
		final float Ez = geomagnetic[2];
		float Hx = Ey * Az - Ez * Ay;
		float Hy = Ez * Ax - Ex * Az;
		float Hz = Ex * Ay - Ey * Ax;
		final float normH = (float)Math.sqrt(Hx * Hx + Hy * Hy + Hz * Hz);
		if (normH < 0.1f)
			return false; /* device close to free fall, magnetic north, or in space */
		final float invH = 1.0f / normH;
		Hx *= invH;
		Hy *= invH;
		Hz *= invH;
		final float invA = 1.0f / (float)Math.sqrt(Ax * Ax + Ay * Ay + Az * Az);
		Ax *= invA;
		Ay *= invA;
		Az *= invA;
		final float Mx = Ay * Hz - Az * Hy;
		final float My = Az * Hx - Ax * Hz;
		final float Mz = Ax * Hy - Ay * Hx;
		if (R != null) {
			if (R.length == 9) {
				R[0] = Hx; R[1] = Hy; R[2] = Hz;
				R[3] = Mx; R[4] = My; R[5] = Mz;
				R[6] = Ax; R[7] = Ay; R[8] = Az;
			} else if (R.length == 16) {
				R[0] = Hx; R[1] = Hy; R[2] = Hz; R[3] = 0;
				R[4] = Mx; R[5] = My; R[6] = Mz; R[7] = 0;
				R[8] = Ax; R[9] = Ay; R[10] = Az; R[11] = 0;
				R[12] = 0; R[13] = 0; R[14] = 0; R[15] = 1;
			}
		}
		if (I != null) {
			final float invE = 1.0f / (float)Math.sqrt(Ex * Ex + Ey * Ey + Ez * Ez);
			final float c = (Ex * Mx + Ey * My + Ez * Mz) * invE;
			final float s = (Ex * Ax + Ey * Ay + Ez * Az) * invE;
			if (I.length == 9) {
				I[0] = 1; I[1] = 0; I[2] = 0;
				I[3] = 0; I[4] = c; I[5] = s;
				I[6] = 0; I[7] = -s; I[8] = c;
			} else if (I.length == 16) {
				I[0] = 1; I[1] = 0; I[2] = 0;
				I[4] = 0; I[5] = c; I[6] = s;
				I[8] = 0; I[9] = -s; I[10] = c;
				I[3] = I[7] = I[11] = I[12] = I[13] = I[14] = 0;
				I[15] = 1;
			}
		}
		return true;
	}

	public static float getInclination(float[] I) {
		if (I.length == 9)
			return (float)Math.atan2(I[5], I[4]);
		return (float)Math.atan2(I[6], I[5]);
	}

	private static final float[] sTempMatrix = new float[16];

	public static boolean remapCoordinateSystem(float[] inR, int X, int Y, float[] outR) {
		if (inR == outR) {
			final float[] temp = sTempMatrix;
			synchronized (temp) {
				if (remapCoordinateSystemImpl(inR, X, Y, temp)) {
					final int size = outR.length;
					for (int i = 0; i < size; i++)
						outR[i] = temp[i];
					return true;
				}
			}
		}
		return remapCoordinateSystemImpl(inR, X, Y, outR);
	}

	private static boolean remapCoordinateSystemImpl(float[] inR, int X, int Y, float[] outR) {
		final int length = outR.length;
		if (inR.length != length)
			return false;
		if ((X & 0x7C) != 0 || (Y & 0x7C) != 0)
			return false;
		if (((X & 0x3) == 0) || ((Y & 0x3) == 0))
			return false;
		if ((X & 0x3) == (Y & 0x3))
			return false;
		int Z = X ^ Y;
		final int x = (X & 0x3) - 1;
		final int y = (Y & 0x3) - 1;
		final int z = (Z & 0x3) - 1;
		final int axis_y = (z + 1) % 3;
		final int axis_z = (z + 2) % 3;
		if (((x ^ axis_y) | (y ^ axis_z)) != 0)
			Z ^= 0x80;
		final boolean sx = (X >= 0x80);
		final boolean sy = (Y >= 0x80);
		final boolean sz = (Z >= 0x80);
		final int rowLength = ((length == 16) ? 4 : 3);
		for (int j = 0; j < 3; j++) {
			final int offset = j * rowLength;
			for (int i = 0; i < 3; i++) {
				if (x == i)
					outR[offset + i] = sx ? -inR[offset + 0] : inR[offset + 0];
				if (y == i)
					outR[offset + i] = sy ? -inR[offset + 1] : inR[offset + 1];
				if (z == i)
					outR[offset + i] = sz ? -inR[offset + 2] : inR[offset + 2];
			}
		}
		if (length == 16) {
			outR[3] = outR[7] = outR[11] = outR[12] = outR[13] = outR[14] = 0;
			outR[15] = 1;
		}
		return true;
	}

	public static float[] getOrientation(float[] R, float[] values) {
		if (R.length == 9) {
			values[0] = (float)Math.atan2(R[1], R[4]);
			values[1] = (float)Math.asin(-R[7]);
			values[2] = (float)Math.atan2(-R[6], R[8]);
		} else {
			values[0] = (float)Math.atan2(R[1], R[5]);
			values[1] = (float)Math.asin(-R[9]);
			values[2] = (float)Math.atan2(-R[8], R[10]);
		}
		return values;
	}

	public static float getAltitude(float p0, float p) {
		final float coef = 1.0f / 5.255f;
		return 44330.0f * (1.0f - (float)Math.pow(p / p0, coef));
	}

	public static void getAngleChange(float[] angleChange, float[] R, float[] prevR) {
		float ri0 = 0, ri1 = 0, ri2 = 0, ri3 = 0, ri4 = 0, ri5 = 0, ri6 = 0, ri7 = 0, ri8 = 0;
		float pri0 = 0, pri1 = 0, pri2 = 0, pri3 = 0, pri4 = 0, pri5 = 0, pri6 = 0, pri7 = 0, pri8 = 0;
		if (R.length == 9) {
			ri0 = R[0]; ri1 = R[1]; ri2 = R[2];
			ri3 = R[3]; ri4 = R[4]; ri5 = R[5];
			ri6 = R[6]; ri7 = R[7]; ri8 = R[8];
		} else if (R.length == 16) {
			ri0 = R[0]; ri1 = R[1]; ri2 = R[2];
			ri3 = R[4]; ri4 = R[5]; ri5 = R[6];
			ri6 = R[8]; ri7 = R[9]; ri8 = R[10];
		}
		if (prevR.length == 9) {
			pri0 = prevR[0]; pri1 = prevR[1]; pri2 = prevR[2];
			pri3 = prevR[3]; pri4 = prevR[4]; pri5 = prevR[5];
			pri6 = prevR[6]; pri7 = prevR[7]; pri8 = prevR[8];
		} else if (prevR.length == 16) {
			pri0 = prevR[0]; pri1 = prevR[1]; pri2 = prevR[2];
			pri3 = prevR[4]; pri4 = prevR[5]; pri5 = prevR[6];
			pri6 = prevR[8]; pri7 = prevR[9]; pri8 = prevR[10];
		}
		float rd1 = pri0 * ri1 + pri3 * ri4 + pri6 * ri7;
		float rd4 = pri1 * ri1 + pri4 * ri4 + pri7 * ri7;
		float rd6 = pri2 * ri0 + pri5 * ri3 + pri8 * ri6;
		float rd7 = pri2 * ri1 + pri5 * ri4 + pri8 * ri7;
		float rd8 = pri2 * ri2 + pri5 * ri5 + pri8 * ri8;
		angleChange[0] = (float)Math.atan2(rd1, rd4);
		angleChange[1] = (float)Math.asin(-rd7);
		angleChange[2] = (float)Math.atan2(-rd6, rd8);
	}

	public static void getRotationMatrixFromVector(float[] R, float[] rotationVector) {
		float q0;
		float q1 = rotationVector[0];
		float q2 = rotationVector[1];
		float q3 = rotationVector[2];
		if (rotationVector.length >= 4) {
			q0 = rotationVector[3];
		} else {
			q0 = 1 - q1 * q1 - q2 * q2 - q3 * q3;
			q0 = (q0 > 0) ? (float)Math.sqrt(q0) : 0;
		}
		float sq_q1 = 2 * q1 * q1;
		float sq_q2 = 2 * q2 * q2;
		float sq_q3 = 2 * q3 * q3;
		float q1_q2 = 2 * q1 * q2;
		float q3_q0 = 2 * q3 * q0;
		float q1_q3 = 2 * q1 * q3;
		float q2_q0 = 2 * q2 * q0;
		float q2_q3 = 2 * q2 * q3;
		float q1_q0 = 2 * q1 * q0;
		if (R.length == 9) {
			R[0] = 1 - sq_q2 - sq_q3; R[1] = q1_q2 - q3_q0; R[2] = q1_q3 + q2_q0;
			R[3] = q1_q2 + q3_q0; R[4] = 1 - sq_q1 - sq_q3; R[5] = q2_q3 - q1_q0;
			R[6] = q1_q3 - q2_q0; R[7] = q2_q3 + q1_q0; R[8] = 1 - sq_q1 - sq_q2;
		} else if (R.length == 16) {
			R[0] = 1 - sq_q2 - sq_q3; R[1] = q1_q2 - q3_q0; R[2] = q1_q3 + q2_q0; R[3] = 0.0f;
			R[4] = q1_q2 + q3_q0; R[5] = 1 - sq_q1 - sq_q3; R[6] = q2_q3 - q1_q0; R[7] = 0.0f;
			R[8] = q1_q3 - q2_q0; R[9] = q2_q3 + q1_q0; R[10] = 1 - sq_q1 - sq_q2; R[11] = 0.0f;
			R[12] = R[13] = R[14] = 0.0f;
			R[15] = 1.0f;
		}
	}

	public static void getQuaternionFromVector(float[] Q, float[] rv) {
		if (rv.length >= 4) {
			Q[0] = rv[3];
		} else {
			Q[0] = 1 - rv[0] * rv[0] - rv[1] * rv[1] - rv[2] * rv[2];
			Q[0] = (Q[0] > 0) ? (float)Math.sqrt(Q[0]) : 0;
		}
		Q[1] = rv[0];
		Q[2] = rv[1];
		Q[3] = rv[2];
	}

	/**
	 * @hide ATL only: drives the virtual sensors (tracker #1019, P10). The
	 * controls overlay uses the D-Bus interface described in
	 * sensors/VirtualSensors.md, which reaches the same state; this class exists
	 * for in-process callers and the probe app (through reflection).
	 */
	public static final class AtlVirtualSensors {
		private AtlVirtualSensors() {}

		public static boolean setOrientation(String orientation) {
			return nativeVirtualSetOrientation(orientation);
		}

		public static void setTilt(double pitchDegrees, double rollDegrees) {
			nativeVirtualSetTilt(pitchDegrees, rollDegrees);
		}

		public static void shake(double seconds) {
			nativeVirtualShake(seconds);
		}

		public static void setLight(double lux) {
			nativeVirtualSetLight(lux);
		}

		public static void setProximity(boolean near) {
			nativeVirtualSetProximity(near);
		}

		public static void setHeading(double degrees) {
			nativeVirtualSetHeading(degrees);
		}

		public static void reset() {
			nativeVirtualReset();
		}

		/** "iio", "iio-sensor-proxy", "virtual" or "none" for base 0..3. */
		public static String source(int base) {
			return sourceLabel(nativeSource(base));
		}
	}

	static native int nativeSource(int base);
	static native long nativeSubscribe(int base, int periodMs, Feed feed);
	static native void nativeUnsubscribe(long id);
	static native boolean nativeRead(int base, float[] out);
	static native boolean nativeVirtualSetOrientation(String orientation);
	static native void nativeVirtualSetTilt(double pitch, double roll);
	static native void nativeVirtualShake(double seconds);
	static native void nativeVirtualSetLight(double lux);
	static native void nativeVirtualSetProximity(boolean near);
	static native void nativeVirtualSetHeading(double degrees);
	static native void nativeVirtualReset();
}
