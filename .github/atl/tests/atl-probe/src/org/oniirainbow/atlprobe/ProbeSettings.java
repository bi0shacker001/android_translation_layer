// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.content.pm.PackageManager;
import android.os.Build;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;

/**
 * Per-app device settings (tracker#1019 piece P12). The harness seeds
 * `_registry_/org.oniirainbow.atlprobe.settings.json` with a TV device, model
 * "ATL Probe TV", manufacturer "Onii Rainbow" and su allowed; without that file every
 * check here is SKIP.
 */
final class ProbeSettings {
	static final String MODEL = "ATL Probe TV";
	static final String MANUFACTURER = "Onii Rainbow";
	static final String DEVICE = "atl_probe_tv";

	private ProbeSettings() {}

	static void run(final ProbeActivity a) {
		final File seeded = settingsFile(a);

		a.check("settings_identity", new ProbeActivity.Check() {
			public String run() {
				if (seeded == null)
					return "SKIP:no settings file seeded";
				String got = "MODEL=" + Build.MODEL + " MANUFACTURER=" + Build.MANUFACTURER +
				    " DEVICE=" + Build.DEVICE + " PRODUCT=" + Build.PRODUCT;
				boolean ok = MODEL.equals(Build.MODEL) && MANUFACTURER.equals(Build.MANUFACTURER) &&
				    DEVICE.equals(Build.DEVICE) && DEVICE.equals(Build.PRODUCT);
				return ok ? got : "FAIL:" + got;
			}
		});

		a.check("settings_tv_mode", new ProbeActivity.Check() {
			public String run() {
				if (seeded == null)
					return "SKIP:no settings file seeded";
				PackageManager pm = a.getPackageManager();
				boolean leanback = pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK);
				boolean tv = pm.hasSystemFeature("android.hardware.type.television");
				String got = "leanback=" + leanback + " television=" + tv;
				return (leanback && tv) ? got : "FAIL:" + got;
			}
		});

		a.check("settings_su", new ProbeActivity.Check() {
			public String run() throws Throwable {
				if (seeded == null)
					return "SKIP:no settings file seeded";
				Process p = new ProcessBuilder("su", "-c", "echo ATLSU uid=$(id -u)").redirectErrorStream(true).start();
				String out = readWithTimeout(p, 10000);
				if (out == null)
					return "FAIL:su did not finish in 10 s";
				int code = p.exitValue();
				out = out.trim();
				if (code != 0 || !out.contains("ATLSU"))
					return "FAIL:exit " + code + ": " + out;
				return out.substring(out.indexOf("ATLSU") + 6);
			}
		});
	}

	/** The seeded settings file, or null. Layout: doc/PackageState.md. */
	private static File settingsFile(ProbeActivity a) {
		String name = a.getPackageName() + ".settings.json";
		String base = System.getenv("ANDROID_APP_DATA_DIR");
		if (base != null && !base.isEmpty()) {
			File f = new File(new File(base, "_registry_"), name);
			if (f.isFile())
				return f;
		}
		File data = new File(a.getApplicationInfo().dataDir); // <profile base>/<package>_
		File parent = data.getParentFile();
		if (parent != null) {
			File f = new File(new File(parent, "_registry_"), name);
			if (f.isFile())
				return f;
		}
		return null;
	}

	/** All output, or null when the process is still running after the timeout (it is then killed). */
	private static String readWithTimeout(final Process p, long millis) throws InterruptedException {
		final ByteArrayOutputStream buf = new ByteArrayOutputStream();
		Thread reader = new Thread(new Runnable() {
			public void run() {
				try {
					InputStream in = p.getInputStream();
					byte[] b = new byte[4096];
					int n;
					while ((n = in.read(b)) > 0)
						buf.write(b, 0, n);
				} catch (Exception e) {
					// process went away
				}
			}
		});
		reader.start();
		long deadline = SystemClock.uptimeMillis() + millis;
		while (SystemClock.uptimeMillis() < deadline) {
			try {
				p.exitValue();
				reader.join(2000);
				return buf.toString();
			} catch (IllegalThreadStateException running) {
				Thread.sleep(100);
			}
		}
		p.destroy();
		return null;
	}
}
