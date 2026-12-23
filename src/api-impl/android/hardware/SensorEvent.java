package android.hardware;

import android.atl.annotation.Export;

public class SensorEvent {

	public final float[] values;

	public Sensor sensor;

	public int accuracy;

	/** Nanoseconds, in the SystemClock.elapsedRealtimeNanos() time base. */
	public long timestamp;

	@Export
	public SensorEvent(float[] values, Sensor sensor) {
		this.values = values;
		this.sensor = sensor;
	}

	public SensorEvent(Sensor sensor, int accuracy, long timestamp, float[] values) {
		this.values = values;
		this.sensor = sensor;
		this.accuracy = accuracy;
		this.timestamp = timestamp;
	}
}
