// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Sensor checks for tracker #1019 piece P10. CI has no sensors and no system
 * bus, so ATL serves virtual sensors there; the checks drive them through ATL's
 * own control class (the same state the D-Bus interface in
 * sensors/VirtualSensors.md changes). On a device with real sensors the
 * virtual-only checks report SKIP and the rest check real readings.
 */
class ProbeSensors {
	private final ProbeActivity probe;
	private final SensorManager sm;
	private Class<?> control;

	private ProbeSensors(ProbeActivity probe) {
		this.probe = probe;
		this.sm = (SensorManager)probe.getSystemService(Context.SENSOR_SERVICE);
		try {
			control = Class.forName("android.hardware.SensorManager$AtlVirtualSensors");
		} catch (Throwable t) {
			control = null;
		}
	}

	static void run(ProbeActivity probe) {
		new ProbeSensors(probe).runChecks();
	}

	private Object call(String method, Object... args) throws Exception {
		for (Method m : control.getMethods())
			if (m.getName().equals(method) && m.getParameterTypes().length == args.length)
				return m.invoke(null, args);
		throw new NoSuchMethodException(method);
	}

	private boolean virtualAccel() {
		try {
			return control != null && "virtual".equals(call("source", 0));
		} catch (Exception e) {
			return false;
		}
	}

	/** Collects events of one sensor; latest() waits for the next event that matches. */
	static class Collector implements SensorEventListener {
		volatile float[] last;
		volatile long lastTs;
		volatile int count;
		volatile boolean accuracySeen;
		volatile boolean timestampsIncrease = true;
		volatile CountDownLatch waiting = new CountDownLatch(1);

		public void onSensorChanged(SensorEvent e) {
			if (e.timestamp <= lastTs && count > 0)
				timestampsIncrease = false;
			lastTs = e.timestamp;
			last = e.values.clone();
			count++;
			waiting.countDown();
		}

		public void onAccuracyChanged(Sensor s, int accuracy) {
			accuracySeen = true;
		}

		interface Test {
			boolean ok(float[] v);
		}

		float[] waitFor(Test test, int seconds) throws InterruptedException {
			long end = System.currentTimeMillis() + seconds * 1000L;
			while (System.currentTimeMillis() < end) {
				float[] v = last;
				if (v != null && test.ok(v))
					return v;
				waiting = new CountDownLatch(1);
				waiting.await(200, TimeUnit.MILLISECONDS);
			}
			return null;
		}
	}

	private static final Collector.Test ANY = new Collector.Test() {
		public boolean ok(float[] v) {
			return true;
		}
	};

	private static String fmt(float[] v) {
		StringBuilder b = new StringBuilder("(");
		for (int i = 0; i < v.length; i++)
			b.append(i > 0 ? "," : "").append(String.format("%.2f", v[i]));
		return b.append(")").toString();
	}

	private void runChecks() {
		probe.check("sensors_list", new ProbeActivity.Check() {
			public String run() {
				List<Sensor> all = sm.getSensorList(Sensor.TYPE_ALL);
				if (all.isEmpty())
					return "FAIL:no sensors listed";
				StringBuilder b = new StringBuilder();
				for (Sensor s : all)
					b.append(s.getStringType().replace("android.sensor.", "")).append(' ');
				if (sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) == null)
					return "FAIL:no accelerometer; listed " + b;
				if (sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null)
					return "FAIL:a gyroscope is listed but ATL has no gyroscope source";
				if (sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null)
					return "FAIL:a step counter is listed";
				return all.size() + " sensors: " + b.toString().trim() + " via " + sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER).getName();
			}
		});

		probe.check("sensors_accelerometer", new ProbeActivity.Check() {
			public String run() throws Throwable {
				Sensor s = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
				if (s == null)
					return "SKIP:no accelerometer";
				Collector c = new Collector();
				if (!sm.registerListener(c, s, SensorManager.SENSOR_DELAY_GAME))
					return "FAIL:registerListener returned false";
				try {
					long end = System.currentTimeMillis() + 3000;
					while (c.count < 5 && System.currentTimeMillis() < end)
						Thread.sleep(50);
					if (c.count < 5)
						return "FAIL:" + c.count + " events in 3 s";
					float[] v = c.last;
					double g = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
					if (g < 8.5 || g > 11.0)
						return "FAIL:magnitude " + g + " " + fmt(v);
					if (!c.timestampsIncrease || c.lastTs <= 0)
						return "FAIL:timestamps not increasing";
					if (!c.accuracySeen)
						return "FAIL:onAccuracyChanged never called";
					return c.count + " events, last " + fmt(v);
				} finally {
					sm.unregisterListener(c);
				}
			}
		});

		probe.check("sensors_unregister", new ProbeActivity.Check() {
			public String run() throws Throwable {
				Sensor s = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
				if (s == null)
					return "SKIP:no accelerometer";
				Collector c = new Collector();
				sm.registerListener(c, s, SensorManager.SENSOR_DELAY_FASTEST);
				if (c.waitFor(ANY, 3) == null)
					return "FAIL:no event in 3 s";
				sm.unregisterListener(c);
				Thread.sleep(200); /* events already queued may still land */
				int n = c.count;
				Thread.sleep(500);
				return c.count == n ? "no events after unregisterListener" : "FAIL:" + (c.count - n) + " events after unregisterListener";
			}
		});

		probe.check("sensors_virtual_orientation", new ProbeActivity.Check() {
			public String run() throws Throwable {
				if (!virtualAccel())
					return "SKIP:accelerometer is not virtual here";
				Collector c = new Collector();
				sm.registerListener(c, sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER), SensorManager.SENSOR_DELAY_GAME);
				try {
					call("setOrientation", "left-up");
					float[] v = c.waitFor(new Collector.Test() {
						public boolean ok(float[] v) {
							return v[0] < -9.0f && Math.abs(v[1]) < 0.5f;
						}
					}, 3);
					if (v == null)
						return "FAIL:left-up not seen; last " + (c.last == null ? "none" : fmt(c.last));
					call("setOrientation", "face-up");
					call("setTilt", 0.0, 30.0);
					float[] t = c.waitFor(new Collector.Test() {
						public boolean ok(float[] v) {
							return Math.abs(v[0] - 4.90f) < 0.2f && Math.abs(v[2] - 8.49f) < 0.2f;
						}
					}, 3);
					if (t == null)
						return "FAIL:tilt not seen; last " + fmt(c.last);
					return "left-up " + fmt(v) + ", face-up tilted right " + fmt(t);
				} finally {
					sm.unregisterListener(c);
					call("reset");
				}
			}
		});

		probe.check("sensors_rotation_vector", new ProbeActivity.Check() {
			public String run() throws Throwable {
				Sensor s = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
				if (s == null)
					return "SKIP:no compass, so no rotation vector";
				boolean virt = virtualAccel();
				if (virt) {
					call("setOrientation", "face-up");
					call("setHeading", 90.0);
				}
				Collector c = new Collector();
				sm.registerListener(c, s, SensorManager.SENSOR_DELAY_GAME);
				try {
					final float[] R = new float[9];
					final float[] o = new float[3];
					float[] v = c.waitFor(new Collector.Test() {
						public boolean ok(float[] v) {
							SensorManager.getRotationMatrixFromVector(R, v);
							SensorManager.getOrientation(R, o);
							return Math.abs(Math.toDegrees(o[0]) - 90) < 2;
						}
					}, 3);
					if (!virt)
						return c.last == null ? "FAIL:no event in 3 s" : "real rotation vector " + fmt(c.last);
					if (v == null)
						return "FAIL:azimuth not 90; last " + (c.last == null ? "none" : fmt(c.last));
					return "azimuth " + String.format("%.1f", Math.toDegrees(o[0])) + " from " + fmt(v);
				} finally {
					sm.unregisterListener(c);
					if (virt)
						call("reset");
				}
			}
		});

		probe.check("sensors_light_proximity", new ProbeActivity.Check() {
			public String run() throws Throwable {
				Sensor light = sm.getDefaultSensor(Sensor.TYPE_LIGHT);
				Sensor prox = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY);
				if (light == null && prox == null)
					return "SKIP:no light or proximity sensor";
				StringBuilder b = new StringBuilder();
				if (light != null) {
					Collector c = new Collector();
					sm.registerListener(c, light, SensorManager.SENSOR_DELAY_UI);
					float[] v = c.waitFor(ANY, 3);
					sm.unregisterListener(c);
					if (v == null || v[0] < 0)
						return "FAIL:no light reading";
					b.append("light ").append(v[0]).append(" lux ");
				}
				if (prox != null) {
					Collector c = new Collector();
					sm.registerListener(c, prox, SensorManager.SENSOR_DELAY_UI);
					try {
						float[] v = c.waitFor(ANY, 3);
						if (v == null)
							return "FAIL:no proximity reading";
						b.append("proximity ").append(v[0]).append(" cm");
						if (control != null && "virtual".equals(call("source", 2))) {
							call("setProximity", true);
							if (c.waitFor(new Collector.Test() {
								    public boolean ok(float[] v) {
									    return v[0] == 0f;
								    }
							    }, 3) == null)
								return "FAIL:virtual proximity did not report near";
							b.append(", near after SetProximity");
						}
					} finally {
						sm.unregisterListener(c);
						if (control != null)
							call("reset");
					}
				}
				return b.toString().trim();
			}
		});

		probe.check("sensors_math", new ProbeActivity.Check() {
			public String run() {
				float[] R = new float[9], I = new float[9], o = new float[3];
				/* flat, top edge north */
				if (!SensorManager.getRotationMatrix(R, I, new float[] {0, 0, 9.81f}, new float[] {0, 20, -40}))
					return "FAIL:getRotationMatrix returned false";
				for (int i = 0; i < 9; i++)
					if (Math.abs(R[i] - (i % 4 == 0 ? 1 : 0)) > 1e-4)
						return "FAIL:R not identity at " + i + ": " + fmt(R);
				SensorManager.getOrientation(R, o);
				if (Math.abs(o[0]) > 1e-4 || Math.abs(o[1]) > 1e-4 || Math.abs(o[2]) > 1e-4)
					return "FAIL:orientation " + fmt(o);
				float incl = (float)Math.toDegrees(SensorManager.getInclination(I));
				if (Math.abs(Math.abs(incl) - 63.43f) > 0.1f)
					return "FAIL:inclination " + incl;
				float[] out = new float[9];
				if (!SensorManager.remapCoordinateSystem(R, SensorManager.AXIS_X, SensorManager.AXIS_Z, out))
					return "FAIL:remapCoordinateSystem returned false";
				float[] expect = {1, 0, 0, 0, 0, 1, 0, -1, 0};
				for (int i = 0; i < 9; i++)
					if (Math.abs(out[i] - expect[i]) > 1e-4)
						return "FAIL:remapped " + fmt(out);
				float[] q = new float[4];
				SensorManager.getQuaternionFromVector(q, new float[] {0, 0, 0.70710677f, 0.70710677f});
				if (Math.abs(q[0] - 0.7071f) > 1e-3 || Math.abs(q[3] - 0.7071f) > 1e-3)
					return "FAIL:quaternion " + fmt(q);
				float alt = SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, 900f);
				if (alt < 980 || alt > 1000)
					return "FAIL:altitude " + alt;
				return "rotation matrix, orientation, inclination, remap, quaternion and altitude match AOSP";
			}
		});
	}
}
