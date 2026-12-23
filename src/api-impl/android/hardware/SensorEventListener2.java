// SPDX-License-Identifier: GPL-3.0-only
package android.hardware;

public interface SensorEventListener2 extends SensorEventListener {

	/** Called after SensorManager.flush() has delivered everything buffered. */
	public void onFlushCompleted(Sensor sensor);
}
