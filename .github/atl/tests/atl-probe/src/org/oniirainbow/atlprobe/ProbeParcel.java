// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.WorkSource;
import java.lang.reflect.Method;

/**
 * Parcel wire format and binder checks (tracker #1019 piece P20a): typed arrays and objects with
 * Android's int presence flags (what Google's SafeParcel writers produce), WorkSource as a
 * Parcelable, and the IBinder liveness methods.
 */
final class ProbeParcel {
	private ProbeParcel() {}

	static WorkSource workSource(int uid, String name) throws Exception {
		WorkSource ws = new WorkSource();
		// add(int, String) is hidden in the SDK; microG reaches it the same way.
		Method add = WorkSource.class.getMethod("add", int.class, String.class);
		add.invoke(ws, uid, name);
		return ws;
	}

	static void run(final ProbeActivity a) {
		a.check("parcel_worksource", new ProbeActivity.Check() {
			public String run() throws Throwable {
				WorkSource ws = workSource(1234, "org.example.one");
				Object asObject = ws;
				Parcelable p = (Parcelable) asObject;
				Parcel parcel = Parcel.obtain();
				p.writeToParcel(parcel, 0);
				parcel.setDataPosition(0);
				WorkSource back = WorkSource.CREATOR.createFromParcel(parcel);
				// size() is hidden in the SDK, like add(int, String).
				int size = (Integer) WorkSource.class.getMethod("size").invoke(back);
				String detail = "size=" + size + " " + back;
				return back.equals(ws) && size == 1 ? detail : "FAIL:" + detail + " expected " + ws;
			}
		});

		a.check("parcel_typed_array_foreign", new ProbeActivity.Check() {
			public String run() throws Throwable {
				// Written by hand the way Android (and Google's SafeParcelWriter) lays it out: a count,
				// then per element an int that is 0 for null and non-zero before the element.
				WorkSource one = workSource(1, "org.example.one");
				WorkSource two = workSource(2, "org.example.two");
				Parcel parcel = Parcel.obtain();
				parcel.writeInt(3);
				parcel.writeInt(1);
				one.writeToParcel(parcel, 0);
				parcel.writeInt(0);
				parcel.writeInt(77);
				two.writeToParcel(parcel, 0);
				parcel.writeInt(0x5eed);
				parcel.setDataPosition(0);
				WorkSource[] back = parcel.createTypedArray(WorkSource.CREATOR);
				int tail = parcel.readInt();
				String detail = "len=" + (back == null ? -1 : back.length) + " tail=0x" + Integer.toHexString(tail);
				boolean ok = back != null && back.length == 3 && one.equals(back[0]) && back[1] == null
				             && two.equals(back[2]) && tail == 0x5eed;
				return ok ? detail : "FAIL:" + detail;
			}
		});

		a.check("parcel_typed_object", new ProbeActivity.Check() {
			public String run() throws Throwable {
				WorkSource one = workSource(5, "org.example.five");
				Parcel parcel = Parcel.obtain();
				parcel.writeTypedObject(one, 0);
				parcel.writeTypedObject((WorkSource) null, 0);
				parcel.writeInt(0x5eed);
				parcel.setDataPosition(0);
				WorkSource a1 = parcel.readTypedObject(WorkSource.CREATOR);
				WorkSource a2 = parcel.readTypedObject(WorkSource.CREATOR);
				int tail = parcel.readInt();
				boolean ok = one.equals(a1) && a2 == null && tail == 0x5eed;
				String detail = a1 + " " + a2 + " tail=0x" + Integer.toHexString(tail);
				return ok ? detail : "FAIL:" + detail;
			}
		});

		a.check("parcel_pending_intent", new ProbeActivity.Check() {
			public String run() throws Throwable {
				PendingIntent pi = PendingIntent.getBroadcast(a, 7, new Intent("org.oniirainbow.atlprobe.PARCEL"),
				                                              PendingIntent.FLAG_IMMUTABLE);
				Parcel parcel = Parcel.obtain();
				pi.writeToParcel(parcel, 0);
				PendingIntent.writePendingIntentOrNullToParcel(null, parcel);
				parcel.writeInt(0x5eed);
				parcel.setDataPosition(0);
				PendingIntent back = PendingIntent.CREATOR.createFromParcel(parcel);
				PendingIntent none = PendingIntent.readPendingIntentOrNullFromParcel(parcel);
				int tail = parcel.readInt();
				boolean ok = pi.equals(back) && none == null && tail == 0x5eed;
				String detail = back + " null=" + (none == null) + " tail=0x" + Integer.toHexString(tail);
				return ok ? detail : "FAIL:" + detail;
			}
		});

		a.check("binder_liveness", new ProbeActivity.Check() {
			public String run() throws Throwable {
				IBinder b = new Binder();
				IBinder.DeathRecipient r = new IBinder.DeathRecipient() {
					public void binderDied() {}
				};
				b.linkToDeath(r, 0);
				boolean ok = b.pingBinder() && b.isBinderAlive() && b.unlinkToDeath(r, 0);
				return ok ? "ping, alive, link and unlink" : "FAIL:ping=" + b.pingBinder() + " alive=" + b.isBinderAlive();
			}
		});
	}
}
