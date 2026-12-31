package org.atl.fixtures.packageinstaller;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.os.Bundle;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Exercises ATL's single-APK PackageInstaller from an app that declares
 * REQUEST_INSTALL_PACKAGES, and prints one marker per checked behavior. The committed file is
 * deliberately not an APK, so the host service refuses it before any question is shown and the
 * run needs no person: the point is that the status is terminal and is never a success.
 */
public class InstallerFixture extends Activity {
	private static final String TAG = "ATL_PKGINSTALLER";
	private static final String ACTION = "org.atl.fixtures.packageinstaller.STATUS";

	private final CountDownLatch statusSeen = new CountDownLatch(1);
	private volatile int status = Integer.MIN_VALUE;
	private volatile String message;
	private volatile int statusSession = -1;

	@Override
	protected void onCreate(Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		new Thread(new Runnable() {
			@Override public void run() { InstallerFixture.this.run(); }
		}, "fixture").start();
	}

	private void marker(String name) {
		Log.i(TAG, "ATL_PKGINSTALLER_" + name);
	}

	// Exercise the same public single-APK session path as an Android store.
	private void installFromStore(String target, java.io.File apk) throws Exception {
		if (!getPackageManager().canRequestPackageInstalls())
			throw new IllegalStateException("No install route");
		android.content.pm.PackageInfo candidate = getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
		if (candidate == null || !target.equals(candidate.packageName))
			throw new IllegalArgumentException("Unexpected APK");
		if (candidate.versionCode == 8 && getPackageManager().getPackageInfo(target, 0).versionCode != 7)
			throw new IllegalStateException("Missing previous version");
		PackageInstaller installer = getPackageManager().getPackageInstaller();
		PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
		params.setAppPackageName(target);
		int id = installer.createSession(params);
		try (PackageInstaller.Session session = installer.openSession(id)) {
			try (InputStream in = new java.io.FileInputStream(apk);
			     OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
				byte[] buffer = new byte[32768];
				int n;
				while ((n = in.read(buffer)) != -1)
					out.write(buffer, 0, n);
				session.fsync(out);
			}
			registerReceiver(new BroadcastReceiver() {
				@Override public void onReceive(Context context, Intent intent) {
					status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Integer.MIN_VALUE);
					message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
					statusSession = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
					statusSeen.countDown();
				}
			}, new IntentFilter(ACTION));
			PendingIntent receiver = PendingIntent.getBroadcast(this, id, new Intent(ACTION).setPackage(getPackageName()), 1 << 25);
			session.commit(receiver.getIntentSender());
			if (!statusSeen.await(75, TimeUnit.SECONDS) || statusSession != id || status != PackageInstaller.STATUS_SUCCESS)
				throw new IllegalStateException("Install failed: " + status + " " + message);
		}
		if (getPackageManager().getPackageInfo(target, 0).versionCode != candidate.versionCode ||
		    !getPackageName().equals(getPackageManager().getInstallerPackageName(target)))
			throw new IllegalStateException("Installed metadata does not match the session");
		marker("STORE_VERSION_" + candidate.versionCode);
	}

	/**
	 * APK sets through one session each, as a store would stage a split app (owner's item 25):
	 * every file is written under its own name and the set is committed once. Prints
	 * STORE_CASE_<name>_STATUS_<status> and STORE_CASE_<name>_CLEAN (the staged files are gone).
	 * Cases: "name|path,path,...;name|...", run in order.
	 */
	private void installSets(String cases) throws Exception {
		if (!getPackageManager().canRequestPackageInstalls())
			throw new IllegalStateException("No install route");
		PackageInstaller installer = getPackageManager().getPackageInstaller();
		int round = 0;
		for (String spec : cases.split(";")) {
			String[] parts = spec.split("\\|");
			String name = parts[0];
			int id = installer.createSession(new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL));
			java.io.File staged = new java.io.File(new java.io.File(getCacheDir(), "atl-package-installer"), "session-" + id);
			final CountDownLatch seen = new CountDownLatch(1);
			final int[] result = {Integer.MIN_VALUE, -1};
			String action = ACTION + ".SET" + (round++);
			try (PackageInstaller.Session session = installer.openSession(id)) {
				for (String path : parts[1].split(",")) {
					java.io.File apk = new java.io.File(path);
					try (InputStream in = new java.io.FileInputStream(apk);
					     OutputStream out = session.openWrite(apk.getName(), 0, apk.length())) {
						byte[] buffer = new byte[32768];
						int n;
						while ((n = in.read(buffer)) != -1)
							out.write(buffer, 0, n);
						session.fsync(out);
					}
				}
				registerReceiver(new BroadcastReceiver() {
					@Override public void onReceive(Context context, Intent intent) {
						result[0] = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Integer.MIN_VALUE);
						result[1] = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
						Log.i(TAG, "set " + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
						seen.countDown();
					}
				}, new IntentFilter(action));
				PendingIntent receiver = PendingIntent.getBroadcast(this, 100 + id, new Intent(action).setPackage(getPackageName()), 1 << 25);
				session.commit(receiver.getIntentSender());
			}
			if (!seen.await(90, TimeUnit.SECONDS) || result[1] != id) {
				marker("STORE_CASE_" + name + "_STATUS_NEVER_DELIVERED");
				continue;
			}
			marker("STORE_CASE_" + name + "_STATUS_" + result[0]);
			marker("STORE_CASE_" + name + (staged.exists() ? "_LEFTOVER" : "_CLEAN"));
		}
	}

	private void run() {
		try {
			String target = "org.oniirainbow.atlprobe";
			String sets = System.getenv("ATL_FIXTURE_STORE_SETS");
			if (sets != null) {
				installSets(sets);
				marker("COMPLETE");
				return;
			}
			String apk = System.getenv("ATL_FIXTURE_STORE_APK");
			if (apk != null) {
				installFromStore(target, new java.io.File(apk));
				marker("COMPLETE");
				return;
			}
			android.content.pm.PackageInfo direct = getPackageManager().getPackageInfo(target, 0);
			android.content.pm.ApplicationInfo app = getPackageManager().getApplicationInfo(target, 0);
			for (android.content.pm.PackageInfo entry : getPackageManager().getInstalledPackages(0)) {
				if (target.equals(entry.packageName) && direct.versionCode == entry.versionCode
				    && app.sourceDir.equals(entry.applicationInfo.sourceDir)
				    && new java.io.File(app.sourceDir).isFile()
				    && app.dataDir.equals(new java.io.File(System.getenv("ANDROID_APP_DATA_DIR"), target + "_").getAbsolutePath()))
					marker("PROFILE_INVENTORY_OK");
			}
			if ("/etc/pki/java/cacerts".equals(System.getProperty("javax.net.ssl.trustStore"))) {
				javax.net.ssl.TrustManagerFactory tm = javax.net.ssl.TrustManagerFactory.getInstance(
				    javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
				tm.init((java.security.KeyStore)null);
				for (javax.net.ssl.TrustManager manager : tm.getTrustManagers())
					if (manager instanceof javax.net.ssl.X509TrustManager &&
					    ((javax.net.ssl.X509TrustManager)manager).getAcceptedIssuers().length > 0)
						marker("SYSTEM_CA_OK");
			}
			marker("CAN_REQUEST_" + getPackageManager().canRequestPackageInstalls());
			marker("INSTALLER_" + getPackageManager().getInstallerPackageName(getPackageName()));
			PackageInstaller installer = getPackageManager().getPackageInstaller();

			try {
				installer.createSession(new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_INHERIT_EXISTING));
				marker("INHERIT_ACCEPTED_UNEXPECTEDLY");
			} catch (IllegalArgumentException expected) {
				marker("INHERIT_REJECTED");
			}

			int id = installer.createSession(new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL));
			boolean listed = false;
			for (PackageInstaller.SessionInfo info : installer.getMySessions())
				listed |= info.getSessionId() == id;
			marker(listed ? "SESSION_LISTED" : "SESSION_NOT_LISTED");

			PackageInstaller.Session session = installer.openSession(id);
			try (OutputStream out = session.openWrite("base.apk", 0, -1)) {
				out.write("ABCD".getBytes("US-ASCII"));
				session.fsync(out);
			}
			try (OutputStream out = session.openWrite("base.apk", 2, -1)) {
				out.write("XY".getBytes("US-ASCII"));
			}
			byte[] back = new byte[8];
			int n;
			try (InputStream in = session.openRead("base.apk")) {
				n = in.read(back);
			}
			marker(n == 4 && new String(back, 0, n, "US-ASCII").equals("ABXY") ? "OFFSET_WRITE_OK" : "OFFSET_WRITE_WRONG");
			try (OutputStream split = session.openWrite("split.apk", 0, 1)) {
				split.write(42);
			}
			try (InputStream split = session.openRead("split.apk"); InputStream base = session.openRead("base.apk")) {
				marker(split.read() == 42 && base.read() == 'A' && session.getNames().length == 2
				       ? "SPLIT_STAGED" : "SPLIT_WRONG");
			}

			int abandoned = installer.createSession(new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL));
			installer.openSession(abandoned).abandon();
			boolean stillListed = false;
			for (PackageInstaller.SessionInfo info : installer.getMySessions())
				stillListed |= info.getSessionId() == abandoned;
			marker(stillListed ? "ABANDON_STILL_LISTED" : "ABANDON_OK");

			registerReceiver(new BroadcastReceiver() {
				@Override
				public void onReceive(Context context, Intent intent) {
					status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Integer.MIN_VALUE);
					message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
					statusSession = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
					statusSeen.countDown();
				}
			}, new IntentFilter(ACTION));
			PendingIntent receiver = PendingIntent.getBroadcast(this, 0, new Intent(ACTION).setPackage(getPackageName()), 1 << 25);
			session.commit(receiver.getIntentSender());
			if (!statusSeen.await(60, TimeUnit.SECONDS)) {
				marker("STATUS_NEVER_DELIVERED");
				return;
			}
			marker("STATUS_SESSION_" + (statusSession == id ? "MATCHES" : "WRONG"));
			// Terminal and never a success for bytes that are not an APK; -1 would be a pending status with no activity.
			boolean terminal = status != PackageInstaller.STATUS_SUCCESS && status != PackageInstaller.STATUS_PENDING_USER_ACTION;
			marker((terminal ? "STATUS_TERMINAL_" : "STATUS_NOT_TERMINAL_") + status);
			Log.i(TAG, "status message: " + message);
			marker("COMPLETE");
		} catch (Throwable t) {
			Log.e(TAG, "fixture failed", t);
			marker("FAILED");
		}
	}
}
