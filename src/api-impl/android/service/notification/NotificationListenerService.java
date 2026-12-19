package android.service.notification;

import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.os.IBinder;

/**
 * Present so apps that ship a notification listener can load and start; ATL has no
 * notification access to grant, so the listener is never connected and sees no
 * notifications. Methods answer as Android does for a listener without access.
 */
public abstract class NotificationListenerService extends Service {
	public static final String SERVICE_INTERFACE = "android.service.notification.NotificationListenerService";
	public static final int HINT_HOST_DISABLE_EFFECTS = 1;
	public static final int HINT_HOST_DISABLE_NOTIFICATION_EFFECTS = 2;
	public static final int HINT_HOST_DISABLE_CALL_EFFECTS = 4;
	public static final int INTERRUPTION_FILTER_UNKNOWN = 0;
	public static final int INTERRUPTION_FILTER_ALL = 1;
	public static final int INTERRUPTION_FILTER_PRIORITY = 2;
	public static final int INTERRUPTION_FILTER_NONE = 3;
	public static final int INTERRUPTION_FILTER_ALARMS = 4;
	public static final int REASON_CLICK = 1;
	public static final int REASON_CANCEL = 2;
	public static final int REASON_CANCEL_ALL = 3;
	public static final int REASON_APP_CANCEL = 8;

	@Override
	public IBinder onBind(Intent intent) {
		return null;
	}

	public void onListenerConnected() {}
	public void onListenerDisconnected() {}
	public void onNotificationPosted(StatusBarNotification sbn) {}
	public void onNotificationPosted(StatusBarNotification sbn, RankingMap rankingMap) {
		onNotificationPosted(sbn);
	}
	public void onNotificationRemoved(StatusBarNotification sbn) {}
	public void onNotificationRemoved(StatusBarNotification sbn, RankingMap rankingMap) {
		onNotificationRemoved(sbn);
	}
	public void onNotificationRemoved(StatusBarNotification sbn, RankingMap rankingMap, int reason) {
		onNotificationRemoved(sbn, rankingMap);
	}
	public void onNotificationRankingUpdate(RankingMap rankingMap) {}
	public void onListenerHintsChanged(int hints) {}
	public void onInterruptionFilterChanged(int interruptionFilter) {}

	public StatusBarNotification[] getActiveNotifications() {
		return new StatusBarNotification[0];
	}

	public StatusBarNotification[] getActiveNotifications(String[] keys) {
		return new StatusBarNotification[0];
	}

	public RankingMap getCurrentRanking() {
		return new RankingMap();
	}

	public final int getCurrentInterruptionFilter() {
		return INTERRUPTION_FILTER_UNKNOWN;
	}

	public final int getCurrentListenerHints() {
		return 0;
	}

	public final void cancelNotification(String key) {}
	public final void cancelNotifications(String[] keys) {}
	public final void cancelAllNotifications() {}
	public final void requestInterruptionFilter(int interruptionFilter) {}
	public final void requestListenerHints(int hints) {}
	public final void requestUnbind() {}
	public final void setNotificationsShown(String[] keys) {}
	public final void snoozeNotification(String key, long durationMs) {}

	public static void requestRebind(ComponentName componentName) {}

	public static class RankingMap {
		public String[] getOrderedKeys() {
			return new String[0];
		}

		public boolean getRanking(String key, Ranking outRanking) {
			return false;
		}
	}

	public static class Ranking {
		public String getKey() {
			return null;
		}

		public int getRank() {
			return -1;
		}

		public boolean isAmbient() {
			return false;
		}

		public int getImportance() {
			return 0;
		}
	}
}
