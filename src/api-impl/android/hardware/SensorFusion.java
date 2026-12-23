// SPDX-License-Identifier: GPL-3.0-only
package android.hardware;

/**
 * ATL (tracker #1019, P10): derives Android's fused sensor types from the
 * accelerometer and a compass heading. iio-sensor-proxy gives a heading, not a
 * field vector, and there is no gyroscope, so this is gyroscope-free orientation.
 */
final class SensorFusion {
	/* a typical mid-latitude field, microtesla */
	static final float FIELD_HORIZONTAL = 20.0f;
	static final float FIELD_VERTICAL = 40.0f;

	private SensorFusion() {}

	private static float norm(float[] v) {
		return (float)Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
	}

	private static float[] cross(float[] a, float[] b) {
		return new float[] {a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
	}

	/**
	 * Builds the device-to-world rotation matrix (rows east, north, up in
	 * device coordinates, as SensorManager.getRotationMatrix returns it).
	 *
	 * @param accel accelerometer reading (points up at rest)
	 * @param headingDeg degrees clockwise from north of the device's top edge
	 *        (or, held upright, of its back); NaN when unknown, which puts
	 *        north wherever the device faces
	 * @param R 9 floats, filled in
	 * @param north, up optional, 3 floats each, filled in (device coordinates)
	 * @return false when the reading is too small to know which way is up
	 */
	static boolean rotationMatrix(float[] accel, float headingDeg, float[] R, float[] north, float[] up) {
		float n = norm(accel);
		if (n < 0.1f * SensorManager.STANDARD_GRAVITY)
			return false;
		float[] u = {accel[0] / n, accel[1] / n, accel[2] / n};
		/* the device's top edge, made horizontal; when it points (nearly)
		 * straight up use the device's back instead */
		float dot = u[1];
		float[] f = {-dot * u[0], 1 - dot * u[1], -dot * u[2]};
		if (norm(f) < 0.2f) {
			dot = -u[2];
			f = new float[] {-dot * u[0], -dot * u[1], -1 - dot * u[2]};
		}
		float fn = norm(f);
		f[0] /= fn;
		f[1] /= fn;
		f[2] /= fn;
		float h = Float.isNaN(headingDeg) ? 0f : (float)Math.toRadians(headingDeg);
		/* rotate the forward vector about up, counter-clockwise by the heading, to reach north */
		float[] uxf = cross(u, f);
		float c = (float)Math.cos(h), s = (float)Math.sin(h);
		float[] nn = {f[0] * c + uxf[0] * s, f[1] * c + uxf[1] * s, f[2] * c + uxf[2] * s};
		float[] e = cross(nn, u);
		R[0] = e[0];
		R[1] = e[1];
		R[2] = e[2];
		R[3] = nn[0];
		R[4] = nn[1];
		R[5] = nn[2];
		R[6] = u[0];
		R[7] = u[1];
		R[8] = u[2];
		if (north != null)
			System.arraycopy(nn, 0, north, 0, 3);
		if (up != null)
			System.arraycopy(u, 0, up, 0, 3);
		return true;
	}

	/** The magnetic field a magnetometer would read, from north and up. */
	static void magneticField(float[] north, float[] up, float[] out) {
		for (int i = 0; i < 3; i++)
			out[i] = FIELD_HORIZONTAL * north[i] - FIELD_VERTICAL * up[i];
	}

	/** Rotation-vector values (x, y, z, w) of a rotation matrix; w >= 0. */
	static void quaternion(float[] R, float[] q) {
		float w, x, y, z;
		float tr = R[0] + R[4] + R[8];
		if (tr > 0) {
			float s = (float)Math.sqrt(tr + 1.0) * 2;
			w = 0.25f * s;
			x = (R[7] - R[5]) / s;
			y = (R[2] - R[6]) / s;
			z = (R[3] - R[1]) / s;
		} else if (R[0] > R[4] && R[0] > R[8]) {
			float s = (float)Math.sqrt(1.0 + R[0] - R[4] - R[8]) * 2;
			w = (R[7] - R[5]) / s;
			x = 0.25f * s;
			y = (R[1] + R[3]) / s;
			z = (R[2] + R[6]) / s;
		} else if (R[4] > R[8]) {
			float s = (float)Math.sqrt(1.0 + R[4] - R[0] - R[8]) * 2;
			w = (R[2] - R[6]) / s;
			x = (R[1] + R[3]) / s;
			y = 0.25f * s;
			z = (R[5] + R[7]) / s;
		} else {
			float s = (float)Math.sqrt(1.0 + R[8] - R[0] - R[4]) * 2;
			w = (R[3] - R[1]) / s;
			x = (R[2] + R[6]) / s;
			y = (R[5] + R[7]) / s;
			z = 0.25f * s;
		}
		if (w < 0) {
			w = -w;
			x = -x;
			y = -y;
			z = -z;
		}
		q[0] = x;
		q[1] = y;
		q[2] = z;
		if (q.length > 3)
			q[3] = w;
	}
}
