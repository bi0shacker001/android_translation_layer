// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Paint;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/** Public Android API 33/34 regression checks, also runnable on stock Android. */
final class ProbeModernServices {
	private ProbeModernServices() {}

	static boolean jobNamespaces(Context context) {
		JobScheduler base = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
		JobScheduler one = base.forNamespace(" atl-probe-one ");
		JobScheduler two = base.forNamespace("atl-probe-two");
		JobScheduler oneAgain = base.forNamespace("atl-probe-one");
		int id = 93047;
		try {
			if (base.getNamespace() != null || !"atl-probe-one".equals(one.getNamespace())
					|| !"atl-probe-two".equals(two.getNamespace()))
				return false;
			try {
				base.forNamespace("   ");
				return false;
			} catch (IllegalArgumentException expected) {}
			JobInfo job1 = new JobInfo.Builder(id, new ComponentName(context, ProbeJobService.class))
					.setMinimumLatency(60000).build();
			JobInfo job2 = new JobInfo.Builder(id, new ComponentName(context, ProbeJobService.class))
					.setMinimumLatency(90000).build();
			if (one.schedule(job1) != JobScheduler.RESULT_SUCCESS
					|| two.schedule(job2) != JobScheduler.RESULT_SUCCESS)
				return false;
			if (base.getPendingJob(id) != null || oneAgain.getPendingJob(id) == null
					|| one.getAllPendingJobs().size() != 1 || two.getAllPendingJobs().size() != 1)
				return false;
			oneAgain.cancelAll();
			return one.getPendingJob(id) == null && two.getPendingJob(id) != null;
		} finally {
			one.cancel(id);
			two.cancel(id);
		}
	}

	static boolean colorLong() {
		int argb = 0x7f224466;
		long packed = Color.pack(argb);
		Paint paint = new Paint();
		paint.setColor(packed);
		return packed == 0x7f22446600000000L && Color.toArgb(packed) == argb
				&& paint.getColor() == argb && paint.getColorLong() == packed;
	}

	static boolean webViewLoader() throws Exception {
		ClassLoader loader = WebView.getWebViewClassLoader();
		return loader != null && loader.loadClass(WebView.class.getName()) == WebView.class
				&& loader.loadClass(WebViewClient.class.getName()) == WebViewClient.class;
	}

	static boolean periodicFlex(Context context) {
		ComponentName service = new ComponentName(context, ProbeJobService.class);
		JobInfo clamped = new JobInfo.Builder(13, service).setPeriodic(120000, 30000).build();
		JobInfo fraction = new JobInfo.Builder(14, service).setPeriodic(7200000, 100).build();
		return JobInfo.getMinPeriodMillis() == 900000 && JobInfo.getMinFlexMillis() == 300000
				&& clamped.isPeriodic() && clamped.getIntervalMillis() == 900000
				&& clamped.getFlexMillis() == 300000 && fraction.getFlexMillis() == 360000;
	}

	static boolean packageFlags(Context context) throws Exception {
		PackageManager manager = context.getPackageManager();
		PackageManager.PackageInfoFlags flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_ACTIVITIES);
		long high = (1L << 40) | PackageManager.GET_SERVICES;
		if (flags.getValue() != PackageManager.GET_ACTIVITIES
				|| PackageManager.PackageInfoFlags.of(high).getValue() != high)
			return false;
		PackageInfo typed = manager.getPackageInfo(context.getPackageName(), flags);
		PackageInfo legacy = manager.getPackageInfo(context.getPackageName(), PackageManager.GET_ACTIVITIES);
		if (!typed.packageName.equals(legacy.packageName) || typed.activities == null
				|| legacy.activities == null || typed.activities.length != legacy.activities.length)
			return false;
		try {
			manager.getPackageInfo("org.oniirainbow.atlprobe.doesnotexist", flags);
			return false;
		} catch (PackageManager.NameNotFoundException expected) {
			return true;
		}
	}
}
