// SPDX-License-Identifier: GPL-3.0-only
// Tracker #1019 P20 spike client. Throwaway, lives only on spike/p20-microg.
package org.oniirainbow.gmsspike;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.widget.TextView;
import java.lang.reflect.Method;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class SpikeActivity extends Activity {
	private static final String GMS = "com.google.android.gms";
	private final StringBuilder shown = new StringBuilder();
	private TextView view;

	private void out(String id, String status, String detail) {
		String line = "GMSSPIKE " + id + " " + status + " " + (detail == null ? "" : detail.replace('\n', ' '));
		System.out.println(line);
		synchronized (shown) {
			shown.append(id).append(' ').append(status).append('\n');
		}
	}

	private static String err(Throwable t) {
		StringBuilder b = new StringBuilder(t.getClass().getName() + ": " + t.getMessage());
		StackTraceElement[] st = t.getStackTrace();
		for (int i = 0; i < Math.min(4, st.length); i++)
			b.append(" @ ").append(st[i]);
		if (t.getCause() != null && t.getCause() != t)
			b.append(" | cause ").append(t.getCause().getClass().getName()).append(": ").append(t.getCause().getMessage());
		return b.toString();
	}

	@Override
	protected void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		view = new TextView(this);
		view.setText("GMS spike running");
		setContentView(view);
		Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
			@Override
			public void uncaughtException(Thread th, Throwable e) {
				System.out.println("GMSSPIKE uncaught FAIL " + th.getName() + ": " + err(e));
			}
		});
		new Thread(new Runnable() {
			@Override
			public void run() {
				runAll();
			}
		}, "gmsspike").start();
	}

	private static String rss() {
		try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/self/status"))) {
			for (String l; (l = r.readLine()) != null;)
				if (l.startsWith("VmRSS:"))
					return l.substring(6).trim();
		} catch (Throwable t) {
		}
		return "?";
	}

	private void runAll() {
		out("rss_start", "INFO", rss());
		step("pm_gms", new Check() { public void run() throws Throwable { pmGms(); } });
		step("pm_meta", new Check() { public void run() throws Throwable { pmMeta(); } });
		step("pm_others", new Check() { public void run() throws Throwable { pmOthers(); } });
		step("ibinder_api", new Check() { public void run() throws Throwable { ibinderApi(); } });
		final IBinder[] adid = new IBinder[1];
		step("bind_broker", new Check() { public void run() throws Throwable { bind("bind_broker", "com.google.android.gms.common.service.START"); } });
		step("bind_adid", new Check() { public void run() throws Throwable { adid[0] = bind("bind_adid", "com.google.android.gms.ads.identifier.service.START"); } });
		step("call_adid", new Check() { public void run() throws Throwable { callAdid(adid[0]); } });
		step("bind_location", new Check() { public void run() throws Throwable { bind("bind_location", "com.google.android.location.internal.GoogleLocationManagerService.START"); } });
		step("bind_auth", new Check() { public void run() throws Throwable { bind("bind_auth", "com.google.android.gms.auth.service.START"); } });
		step("bind_safetynet", new Check() { public void run() throws Throwable { bind("bind_safetynet", "com.google.android.gms.safetynet.service.START"); } });
		step("gservices", new Check() { public void run() throws Throwable { gservices(); } });
		out("rss_end", "INFO", rss());
		System.out.println("GMSSPIKE DONE");
		runOnUiThread(new Runnable() {
			@Override
			public void run() {
				synchronized (shown) {
					view.setText(shown.toString());
				}
			}
		});
	}

	private interface Check {
		void run() throws Throwable;
	}

	private void step(String id, Check c) {
		try {
			c.run();
		} catch (Throwable t) {
			out(id, "FAIL", err(t));
		}
	}

	private void pmGms() throws Throwable {
		PackageInfo pi = getPackageManager().getPackageInfo(GMS, PackageManager.GET_SIGNATURES);
		String src = pi.applicationInfo != null ? pi.applicationInfo.sourceDir : null;
		String provider = src == null ? "unknown" : (src.endsWith("gstub.jar") ? "gstub" : "apk");
		String sig = "none";
		if (pi.signatures != null && pi.signatures.length > 0) {
			byte[] d = MessageDigest.getInstance("SHA-1").digest(pi.signatures[0].toByteArray());
			StringBuilder h = new StringBuilder();
			for (byte b : d)
				h.append(String.format("%02x", b));
			sig = h + " (" + pi.signatures.length + " signer(s))";
		}
		out("pm_gms", "PASS", "provider=" + provider + " version=" + pi.versionName + " code=" + pi.versionCode
		    + " source=" + src + " sha1=" + sig);
	}

	private void pmMeta() throws Throwable {
		ApplicationInfo ai = getPackageManager().getApplicationInfo(GMS, PackageManager.GET_META_DATA);
		int v = ai.metaData == null ? -1 : ai.metaData.getInt("com.google.android.gms.version", -1);
		out("pm_meta", v > 0 ? "PASS" : "FAIL", "com.google.android.gms.version=" + v + " app class=" + ai.className
		    + " flags=0x" + Integer.toHexString(ai.flags));
	}

	private void pmOthers() {
		StringBuilder b = new StringBuilder();
		for (String p : new String[] {"com.android.vending", "com.google.android.gsf"}) {
			try {
				PackageInfo pi = getPackageManager().getPackageInfo(p, 0);
				b.append(p).append('=').append(pi.versionName).append(' ');
			} catch (Throwable t) {
				b.append(p).append("=absent(").append(t.getClass().getSimpleName()).append(") ");
			}
		}
		out("pm_others", "INFO", b.toString().trim());
	}

	// Google's client libraries call these on the service binder; ATL's IBinder declares few of them.
	private void ibinderApi() {
		List<String> have = new ArrayList<>();
		List<String> missing = new ArrayList<>();
		for (String name : new String[] {"linkToDeath", "unlinkToDeath", "pingBinder", "isBinderAlive",
		                                 "transact", "queryLocalInterface", "getInterfaceDescriptor", "dump"}) {
			boolean found = false;
			for (Method m : IBinder.class.getMethods())
				if (m.getName().equals(name))
					found = true;
			(found ? have : missing).add(name);
		}
		out("ibinder_api", missing.isEmpty() ? "PASS" : "FAIL", "have=" + have + " missing=" + missing);
	}

	private IBinder bind(String id, String action) throws Throwable {
		final CountDownLatch latch = new CountDownLatch(1);
		final IBinder[] got = new IBinder[1];
		final ComponentName[] comp = new ComponentName[1];
		ServiceConnection conn = new ServiceConnection() {
			@Override
			public void onServiceConnected(ComponentName name, IBinder service) {
				comp[0] = name;
				got[0] = service;
				latch.countDown();
			}

			@Override
			public void onServiceDisconnected(ComponentName name) {}
		};
		Intent i = new Intent(action).setPackage(GMS);
		long t0 = System.nanoTime();
		boolean ok = bindService(i, conn, BIND_AUTO_CREATE);
		if (!ok) {
			out(id, "FAIL", "bindService returned false for " + action);
			return null;
		}
		if (!latch.await(15, TimeUnit.SECONDS)) {
			out(id, "FAIL", "bindService true but no onServiceConnected in 15 s");
			return null;
		}
		long ms = (System.nanoTime() - t0) / 1000000;
		IBinder b = got[0];
		String desc;
		try {
			desc = b == null ? null : b.getInterfaceDescriptor();
		} catch (Throwable t) {
			desc = "error " + t.getClass().getSimpleName();
		}
		out(id, b != null ? "PASS" : "FAIL", "binder=" + (b == null ? "null" : b.getClass().getName())
		    + " descriptor=" + desc + " component=" + comp[0] + " ms=" + ms);
		return b;
	}

	private void callAdid(IBinder b) throws Throwable {
		if (b == null) {
			out("call_adid", "SKIP", "no binder");
			return;
		}
		String token = "com.google.android.gms.ads.identifier.internal.IAdvertisingIdService";
		Parcel data = Parcel.obtain();
		Parcel reply = Parcel.obtain();
		data.writeInterfaceToken(token);
		boolean handled = b.transact(1, data, reply, 0);
		reply.readException();
		String id = reply.readString();
		Parcel data2 = Parcel.obtain();
		Parcel reply2 = Parcel.obtain();
		data2.writeInterfaceToken(token);
		data2.writeInt(1);
		b.transact(2, data2, reply2, 0);
		reply2.readException();
		int limited = reply2.readInt();
		String shownId = id == null ? "null" : (id.length() > 8 ? id.substring(0, 8) + "…(" + id.length() + " chars)" : id);
		out("call_adid", handled && id != null ? "PASS" : "FAIL", "handled=" + handled + " id=" + shownId + " limitTracking=" + limited);
	}

	private void gservices() {
		try {
			Cursor c = getContentResolver().query(Uri.parse("content://com.google.android.gsf.gservices"), null, null,
			                                      new String[] {"android_id"}, null);
			if (c == null) {
				out("gservices", "FAIL", "query returned null (no provider for the authority)");
				return;
			}
			String v = null;
			if (c.moveToFirst() && c.getColumnCount() > 1)
				v = c.getString(1);
			out("gservices", "PASS", "rows=" + c.getCount() + " android_id " + (v == null ? "absent" : "present"));
			c.close();
		} catch (Throwable t) {
			out("gservices", "FAIL", err(t));
		}
	}
}
