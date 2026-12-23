// SPDX-License-Identifier: GPL-3.0-only
package android.hardware;

public abstract class SensorEventCallback implements SensorEventListener2 {

	@Override
	public void onSensorChanged(SensorEvent event) {}

	@Override
	public void onAccuracyChanged(Sensor sensor, int accuracy) {}

	@Override
	public void onFlushCompleted(Sensor sensor) {}
}
