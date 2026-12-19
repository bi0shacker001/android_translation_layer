package android.app;

import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.os.SystemClock;
import android.text.format.DateUtils;
import android.util.Slog;
import java.util.HashMap;
import java.util.Map;

public class AlarmManager {
	private static final String TAG = "AlarmManager";

	// One scheduled alarm per PendingIntent, as on Android: setting it again replaces it,
	// cancel removes it. Alarms still last only while the app runs (no background model yet).
	private static final Handler handler = new Handler(Looper.getMainLooper());
	private static final Map<PendingIntent, Runnable> scheduled = new HashMap<PendingIntent, Runnable>();
	private static final Map<OnAlarmListener, Runnable> listeners = new HashMap<OnAlarmListener, Runnable>();

	private static void schedule(PendingIntent operation, Runnable r, long delay) {
		synchronized (scheduled) {
			Runnable old = scheduled.put(operation, r);
			if (old != null)
				handler.removeCallbacks(old);
		}
		handler.postDelayed(r, Math.max(0, delay));
	}

	private static boolean stillScheduled(PendingIntent operation, Runnable r) {
		synchronized (scheduled) {
			return scheduled.get(operation) == r;
		}
	}

	public static final int RTC = 1;
	public static final int RTC_WAKEUP = 0;
	public static final int ELAPSED_REALTIME = 3;
	public static final int ELAPSED_REALTIME_WAKEUP = 2;

	public void setRepeating(int type, long triggerTime, long interval, PendingIntent operation) {
		Slog.i(TAG, "setRepeating(" + type + ", " + triggerTime + ", " + interval + ", " + operation + ") called");
		setInexactRepeating(type, triggerTime, interval, operation);
	}

	public void cancel(PendingIntent operation) {
		Slog.i(TAG, "cancel(" + operation + ") called");
		Runnable r;
		synchronized (scheduled) {
			r = scheduled.remove(operation);
		}
		if (r != null)
			handler.removeCallbacks(r);
	}

	public void cancel(OnAlarmListener listener) {
		Slog.i(TAG, "cancel(" + listener + ") called");
		Runnable r;
		synchronized (listeners) {
			r = listeners.remove(listener);
		}
		if (r != null)
			handler.removeCallbacks(r);
	}

	public void set(int type, long triggerAtMillis, String tag, final OnAlarmListener listener, Handler targetHandler) {
		setExact(type, triggerAtMillis, tag, listener, targetHandler);
	}

	public void setExact(int type, long triggerAtMillis, String tag, final OnAlarmListener listener, Handler targetHandler) {
		long delay = triggerAtMillis - ((type == 2 || type == 3) ? SystemClock.elapsedRealtime() : System.currentTimeMillis());
		final Handler target = targetHandler != null ? targetHandler : handler;
		Runnable r = new Runnable() {
			@Override
			public void run() {
				synchronized (listeners) {
					if (listeners.get(listener) != this)
						return;
					listeners.remove(listener);
				}
				target.post(new Runnable() {
					@Override
					public void run() {
						listener.onAlarm();
					}
				});
			}
		};
		synchronized (listeners) {
			Runnable old = listeners.put(listener, r);
			if (old != null)
				handler.removeCallbacks(old);
		}
		handler.postDelayed(r, Math.max(0, delay));
	}

	public void setInexactRepeating(int type, long triggerTime, long interval, PendingIntent operation) {
		Slog.i(TAG, "setInexactRepeating(" + type + ", " + triggerTime + ", " + interval + ", " + operation + ") called");
		long delay = triggerTime - ((type == 2 || type == 3) ? SystemClock.elapsedRealtime() : System.currentTimeMillis());
		Slog.i(TAG, "setInexactRepeating() delay: " + DateUtils.formatElapsedTime(delay) + " interval: " + DateUtils.formatElapsedTime(interval));
		schedule(operation, new Runnable() {
			@Override
			public void run() {
				if (!stillScheduled(operation, this))
					return;
				Slog.i(TAG, "delivering repeating alarm: " + operation);
				operation.send();
				handler.postDelayed(this, interval);
			}
		}, delay);
	}

	public void setExact(int type, long triggerTime, PendingIntent operation) {
		Slog.i(TAG, "setExact(" + type + ", " + triggerTime + ", " + operation + ") called");
		long delay = triggerTime - ((type == 2 || type == 3) ? SystemClock.elapsedRealtime() : System.currentTimeMillis());
		Slog.i(TAG, "setExact() delay: " + DateUtils.formatElapsedTime(delay));
		schedule(operation, new Runnable() {
			@Override
			public void run() {
				synchronized (scheduled) {
					if (scheduled.get(operation) != this)
						return;
					scheduled.remove(operation);
				}
				Slog.i(TAG, "delivering alarm: " + operation);
				operation.send();
			}
		}, delay);
	}

	public void set(int type, long triggerTime, PendingIntent operation) {
		setExact(type, triggerTime, operation);
	}

	public void setExactAndAllowWhileIdle(int type, long triggerAtMillis, PendingIntent operation) {
		setExact(type, triggerAtMillis, operation);
	}

	public void setAlarmClock(AlarmClockInfo info, PendingIntent operation) {
	}

	public void setAndAllowWhileIdle(int type, long triggerAtMillis, PendingIntent operation) {
		setExact(type, triggerAtMillis, operation);
	}

	public boolean canScheduleExactAlarms() {
		return true;
	}

	public static class AlarmClockInfo implements Parcelable {
		private long mTriggerTime;
		private PendingIntent mPendingIntent;
		public AlarmClockInfo(long triggerTime, PendingIntent showIntent) {
			mTriggerTime = triggerTime;
			mPendingIntent = showIntent;
		}

		public long getTriggerTime() {
			return mTriggerTime;
		}

		public PendingIntent getShowIntent() {
			return mPendingIntent;
		}
	}

	public static interface OnAlarmListener {
		void onAlarm();
	}
}
