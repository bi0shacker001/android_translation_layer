// SPDX-License-Identifier: GPL-3.0-only
// Tracker #1019 P20 spike: what an ordinary app using Google's client libraries sees. Throwaway.
package org.oniirainbow.gmslib;

import android.app.Activity;
import android.location.Location;
import android.os.Bundle;
import android.widget.TextView;
import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationAvailability;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import java.util.concurrent.TimeUnit;

public class LibActivity extends Activity {
	private static void out(String id, String status, String detail) {
		System.out.println("GMSLIB " + id + " " + status + " " + (detail == null ? "" : detail.replace('\n', ' ')));
	}

	private static String err(Throwable t) {
		StringBuilder b = new StringBuilder(t.getClass().getName() + ": " + t.getMessage());
		StackTraceElement[] st = t.getStackTrace();
		for (int i = 0; i < Math.min(5, st.length); i++)
			b.append(" @ ").append(st[i]);
		Throwable c = t.getCause();
		if (c != null && c != t) {
			b.append(" | cause ").append(c.getClass().getName()).append(": ").append(c.getMessage());
			StackTraceElement[] cs = c.getStackTrace();
			for (int i = 0; i < Math.min(4, cs.length); i++)
				b.append(" @ ").append(cs[i]);
		}
		return b.toString();
	}

	@Override
	protected void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		TextView v = new TextView(this);
		v.setText("GMS lib spike");
		setContentView(v);
		Thread.setDefaultUncaughtExceptionHandler((th, e) -> System.out.println("GMSLIB uncaught FAIL " + th.getName() + ": " + err(e)));
		new Thread(this::runAll, "gmslib").start();
	}

	private void runAll() {
		try {
			GoogleApiAvailability g = GoogleApiAvailability.getInstance();
			int code = g.isGooglePlayServicesAvailable(this);
			out("availability", code == ConnectionResult.SUCCESS ? "PASS" : "FAIL", "code=" + code + " " + g.getErrorString(code)
			    + " apk=" + GoogleApiAvailability.getInstance().getApkVersion(this));
		} catch (Throwable t) {
			out("availability", "FAIL", err(t));
		}
		FusedLocationProviderClient f = null;
		try {
			f = LocationServices.getFusedLocationProviderClient(this);
			out("fused_client", "PASS", f.getClass().getName());
		} catch (Throwable t) {
			out("fused_client", "FAIL", err(t));
		}
		if (f != null) {
			try {
				Task<LocationAvailability> t = f.getLocationAvailability();
				LocationAvailability a = Tasks.await(t, 30, TimeUnit.SECONDS);
				out("location_availability", "PASS", "available=" + (a == null ? null : a.isLocationAvailable()));
			} catch (Throwable t) {
				out("location_availability", "FAIL", err(t));
			}
			try {
				Location l = Tasks.await(f.getLastLocation(), 30, TimeUnit.SECONDS);
				out("last_location", "PASS", l == null ? "null (no fix; call path works)" : ("fix from " + l.getProvider()));
			} catch (Throwable t) {
				out("last_location", "FAIL", err(t));
			}
		}
		System.out.println("GMSLIB DONE");
	}
}
