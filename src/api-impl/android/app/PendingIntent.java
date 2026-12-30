package android.app;

import android.atl.ATLLoadedApp;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;
import android.view.GestureDetector;

public class PendingIntent implements Parcelable {

	private int requestCode;
	Intent intent;
	int type; // 0: activity, 1: service, 2: broadcast

	private PendingIntent(int requestCode, Intent intent, int type) {
		this.requestCode = requestCode;
		this.intent = intent;
		this.type = type;
	}
	public static PendingIntent getBroadcast(Context context, int requestCode, Intent intent, int flags) {
		return new PendingIntent(requestCode, intent, 2);
	}

	/** Android's identity rule: same kind, request code and intent (extras ignored). Needed to cancel alarms. */
	@Override
	public boolean equals(Object other) {
		if (this == other)
			return true;
		if (!(other instanceof PendingIntent))
			return false;
		PendingIntent o = (PendingIntent)other;
		if (type != o.type || requestCode != o.requestCode)
			return false;
		return intent == null ? o.intent == null : (o.intent != null && intent.filterEquals(o.intent));
	}

	@Override
	public int hashCode() {
		return 31 * (31 * type + requestCode) + (intent == null ? 0 : intent.filterHashCode());
	}

	public IntentSender getIntentSender() {
		return new IntentSender(this);
	}

	/** Sends this PendingIntent's intent with {@code fillIn}'s extras added, as its kind says. */
	public void send(Context context, int code, Intent fillIn) {
		Intent target = intent == null ? new Intent() : new Intent(intent);
		if (fillIn != null)
			target.putExtras(fillIn);
		dispatch(context != null ? context : ATLLoadedApp.getPrimaryApplication().getApplication(), target);
	}

	public void send() {
		dispatch(ATLLoadedApp.getPrimaryApplication().getApplication(), intent);
	}

	private void dispatch(Context context, Intent target) {
		if (type == 0) { // type Activity
			context.startActivity(target);
		} else if (type == 1) { // type Service
			context.startService(target);
		} else if (type == 2) { // type Broadcast
			context.sendBroadcast(target);
		}
	}

	public static PendingIntent getActivity(Context context, int requestCode, Intent intent, int flags) {
		return new PendingIntent(requestCode, intent, 0);
	}

	public static PendingIntent getService(Context context, int requestCode, Intent intent, int flags) {
		return new PendingIntent(requestCode, intent, 1);
	}

	public static PendingIntent getActivities(Context context, int requestCode, Intent[] intents, int flags, Bundle options) {
		return new PendingIntent(requestCode, intents[0], 0);
	}

	public String toString() {
		return "PendingIntent [requestCode=" + requestCode + ", intent=" + intent + ", type="
		     + new String[] {"activity", "service", "broadcast"}[type] + "]";
	}

	public void cancel() {}

	public class CanceledException extends Exception {
	}

	public String getCreatorPackage() {
		return ATLLoadedApp.getPrimaryApplication().pkg.packageName;
	}

	public int getCreatorUid() {
		return ATLLoadedApp.getPrimaryApplication().pkg.applicationInfo.uid;
	}

	public static PendingIntent getForegroundService(Context context, int requestCode, Intent intent, int flags) {
		return getService(context, requestCode, intent, flags);
	}

	/* Parcelled as a strong binder, as on Android. ATL binders stay in the process, so the binder
	 * just carries the PendingIntent itself. Google's and microG's location APIs parcel
	 * PendingIntents and look up CREATOR (tracker #1019 P20a). */
	private static final class Token extends Binder {
		final PendingIntent owner;

		Token(PendingIntent owner) {
			this.owner = owner;
		}
	}

	@Override
	public void writeToParcel(Parcel dest, int flags) {
		dest.writeStrongBinder(new Token(this));
	}

	public static void writePendingIntentOrNullToParcel(PendingIntent sender, Parcel out) {
		out.writeStrongBinder(sender == null ? null : new Token(sender));
	}

	public static PendingIntent readPendingIntentOrNullFromParcel(Parcel in) {
		IBinder b = in.readStrongBinder();
		return b instanceof Token ? ((Token)b).owner : null;
	}

	public static final Parcelable.Creator<PendingIntent> CREATOR = new Parcelable.Creator<PendingIntent>() {
		@Override
		public PendingIntent createFromParcel(Parcel in) {
			return readPendingIntentOrNullFromParcel(in);
		}

		@Override
		public PendingIntent[] newArray(int size) {
			return new PendingIntent[size];
		}
	};
}
