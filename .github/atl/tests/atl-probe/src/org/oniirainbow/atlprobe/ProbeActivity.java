// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs each API check once and prints "ATLPROBE <id> PASS|FAIL|SKIP <detail>".
 * The CI harness reads those lines; the window shows the same list for screenshots.
 * Checks must never hang: every wait has a timeout and reports FAIL on expiry.
 */
public class ProbeActivity extends Activity {
	static final String TAG = "ATLPROBE";
	static final String ACTION_PING = "org.oniirainbow.atlprobe.PING";
	static final String ACTION_ALARM = "org.oniirainbow.atlprobe.ALARM";
	static final int REQ_PERMISSION = 41;
	static final int REQ_RESULT = 42;

	static volatile CountDownLatch jobRan;
	static volatile CountDownLatch serviceStarted;

	private final Handler main = new Handler(Looper.getMainLooper());
	private final StringBuilder shown = new StringBuilder();
	private TextView view;
	private final CountDownLatch resumed = new CountDownLatch(1);
	private volatile CountDownLatch permissionAnswered;
	private volatile String permissionAnswer;
	private volatile CountDownLatch activityResult;
	private volatile int activityResultCode;

	@Override
	protected void onCreate(Bundle state) {
		super.onCreate(state);
		ScrollView scroll = new ScrollView(this);
		view = new TextView(this);
		view.setTextSize(14);
		view.setPadding(24, 24, 24, 24);
		scroll.addView(view);
		setContentView(scroll);
		report("lifecycle_create", "PASS", "onCreate ran");
		HandlerThread worker = new HandlerThread("atl-probe");
		worker.start();
		new Handler(worker.getLooper()).post(new Runnable() {
			@Override
			public void run() {
				runAll();
			}
		});
	}

	@Override
	protected void onResume() {
		super.onResume();
		resumed.countDown();
	}

	void report(String id, String status, String detail) {
		final String line = TAG + " " + id + " " + status + " " + detail.replace('\n', ' ');
		System.out.println(line);
		System.out.flush();
		main.post(new Runnable() {
			@Override
			public void run() {
				shown.append(line.substring(TAG.length() + 1)).append('\n');
				view.setText(shown);
			}
		});
	}

	interface Check {
		String run() throws Throwable; // returns detail on success; throw or return "FAIL:..." on failure
	}

	void check(String id, Check check) {
		try {
			String detail = check.run();
			if (detail == null)
				detail = "";
			if (detail.startsWith("FAIL:"))
				report(id, "FAIL", detail.substring(5));
			else if (detail.startsWith("SKIP:"))
				report(id, "SKIP", detail.substring(5));
			else
				report(id, "PASS", detail);
		} catch (Throwable t) {
			report(id, "FAIL", t.getClass().getName() + ": " + t.getMessage());
		}
	}

	void runOnMain(final Runnable r) throws InterruptedException {
		final CountDownLatch done = new CountDownLatch(1);
		main.post(new Runnable() {
			@Override
			public void run() {
				try {
					r.run();
				} finally {
					done.countDown();
				}
			}
		});
		done.await(10, TimeUnit.SECONDS);
	}

	void runAll() {
		try {
			runChecks();
		} catch (Throwable t) {
			report("probe_crash", "FAIL", t.getClass().getName() + ": " + t.getMessage());
		}
		report("done", "INFO", "all checks finished");
		System.out.println(TAG + " DONE");
		System.out.flush();
	}

	void runChecks() {
		final Context ctx = this;
		final PackageManager pm = getPackageManager();

		check("lifecycle_resume", new Check() {
			public String run() throws Throwable {
				return resumed.await(10, TimeUnit.SECONDS) ? "onResume ran" : "FAIL:onResume not reached in 10 s";
			}
		});

		check("abis", new Check() {
			public String run() {
				StringBuilder b = new StringBuilder();
				for (String abi : Build.SUPPORTED_ABIS)
					b.append(abi).append(',');
				return "SDK_INT=" + Build.VERSION.SDK_INT + " abis=" + b;
			}
		});

		check("color_long", new Check() {
			public String run() {
				if (!ProbeModernServices.colorLong())
					return "FAIL:sRGB ColorLong";
				try {
					android.graphics.Color.toArgb(1L);
					return "FAIL:non-sRGB silently converted";
				} catch (UnsupportedOperationException expected) {
					return "sRGB round-trip; unsupported color space explicitly rejected";
				}
			}
		});
		check("webview_loader", new Check() {
			public String run() throws Exception {
				if (!ProbeModernServices.webViewLoader()
						|| android.webkit.WebView.getWebViewClassLoader() != android.webkit.WebView.class.getClassLoader())
					return "FAIL:actual framework WebView provider loader";
				try {
					android.webkit.WebView.getWebViewClassLoader().loadClass("org.chromium.support_lib_glue.SupportLibReflectionUtil");
					return "FAIL:unexpected Chromium provider glue";
				} catch (ClassNotFoundException expected) {
					return "actual framework provider loader; absent Chromium glue fails normally";
				}
			}
		});

		check("periodic_flex", new Check() {
			public String run() {
				return ProbeModernServices.periodicFlex(ProbeActivity.this) ? "periodic minimum and flex" : "FAIL:periodic flex";
			}
		});

		check("job_namespaces", new Check() {
			public String run() {
				return ProbeModernServices.jobNamespaces(ProbeActivity.this) ? "isolated namespaces" : "FAIL:namespace separation";
			}
		});
		check("package_info_flags", new Check() {
			public String run() throws Exception {
				return ProbeModernServices.packageFlags(ProbeActivity.this) ? "typed package flags" : "FAIL:typed flag query";
			}
		});

		check("typed_parcelable", new Check() {
			public String run() {
				return ProbeTypedParcelable.check() ? "typed Bundle and Intent lookup" : "FAIL:typed Parcelable semantics";
			}
		});

		check("public_render_node", new Check() {
			public String run() {
				return ProbePublicRenderNode.check() ? "public display-list recording and lifecycle" : "FAIL:public RenderNode";
			}
		});

		check("render_node_bounds", new Check() {
			public String run() throws Throwable {
				return ProbeRenderNode.check();
			}
		});

		check("display_metrics", new Check() {
			public String run() {
				DisplayMetrics m = getResources().getDisplayMetrics();
				if (m.widthPixels <= 0 || m.heightPixels <= 0)
					return "FAIL:" + m.widthPixels + "x" + m.heightPixels;
				return m.widthPixels + "x" + m.heightPixels + " density=" + m.density;
			}
		});

		check("package_self", new Check() {
			public String run() throws Throwable {
				PackageInfo info = pm.getPackageInfo(getPackageName(), 0);
				if (info == null)
					return "FAIL:null";
				if (info.versionCode != 7)
					return "FAIL:versionCode=" + info.versionCode;
				return info.packageName + " " + info.versionName;
			}
		});

		check("installed_packages", new Check() {
			public String run() {
				List<PackageInfo> list = pm.getInstalledPackages(0);
				if (list == null)
					return "FAIL:null";
				StringBuilder names = new StringBuilder();
				boolean self = false;
				for (PackageInfo p : list) {
					names.append(p.packageName).append(',');
					self |= getPackageName().equals(p.packageName);
				}
				if (!self)
					return "FAIL:own package missing; got " + names;
				if (list.size() < 2)
					return "FAIL:only " + list.size() + " package(s): " + names;
				return list.size() + " packages: " + names;
			}
		});

		check("installed_applications", new Check() {
			public String run() {
				List<ApplicationInfo> list = pm.getInstalledApplications(0);
				if (list == null)
					return "FAIL:null";
				for (ApplicationInfo a : list)
					if (getPackageName().equals(a.packageName))
						return list.size() + " applications";
				return "FAIL:own application missing from " + list.size();
			}
		});

		check("check_signatures_self", new Check() {
			public String run() {
				int r = pm.checkSignatures(getPackageName(), getPackageName());
				return r == PackageManager.SIGNATURE_MATCH ? "match" : "FAIL:result " + r;
			}
		});

		check("check_signatures_peer", new Check() {
			public String run() {
				// The harness installs upstream's AdaptiveIconDemo, signed by someone else.
				int r = pm.checkSignatures(getPackageName(), "com.example.adaptiveicondemo");
				return r == PackageManager.SIGNATURE_NO_MATCH ? "different signers told apart" : "FAIL:result " + r;
			}
		});

		check("check_signatures_v2", new Check() {
			public String run() {
				if (getPackageName().endsWith(".peer"))
					return "SKIP:this is the peer copy";
				// The harness installs a copy of this app signed with the same key, v2 only.
				int r = pm.checkSignatures(getPackageName(), "org.oniirainbow.atlprobe.peer");
				return r == PackageManager.SIGNATURE_MATCH ? "v2-only copy has the same signer" : "FAIL:result " + r;
			}
		});

		check("resource_newer_version_only", new Check() {
			public String run() {
				// Only in drawable-v24; this app's minimum version is 23 and its target 34.
				int id = getResources().getIdentifier("probe_v24_only", "drawable", getPackageName());
				if (id == 0)
					return "FAIL:resource id not found";
				android.graphics.drawable.Drawable d = getResources().getDrawable(id, null);
				return d != null ? "loaded " + d.getClass().getSimpleName() : "FAIL:no drawable";
			}
		});

		check("permission_internet", new Check() {
			public String run() {
				int r = checkSelfPermission(Manifest.permission.INTERNET);
				return r == PackageManager.PERMISSION_GRANTED ? "granted" : "FAIL:denied";
			}
		});

		check("permission_callback", new Check() {
			public String run() throws Throwable {
				permissionAnswered = new CountDownLatch(1);
				runOnMain(new Runnable() {
					public void run() {
						requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA}, REQ_PERMISSION);
					}
				});
				if (!permissionAnswered.await(8, TimeUnit.SECONDS))
					return "FAIL:onRequestPermissionsResult never called";
				return permissionAnswer;
			}
		});

		check("permission_state_after", new Check() {
			public String run() {
				return "RECORD_AUDIO=" + (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED ? "granted" : "denied")
				    + " CAMERA=" + (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED ? "granted" : "denied");
			}
		});

		check("notification_listener_class", new Check() {
			public String run() throws Throwable {
				Class.forName("android.service.notification.NotificationListenerService");
				return "loaded";
			}
		});

		check("notification_channel", new Check() {
			public String run() {
				NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
				nm.createNotificationChannel(new NotificationChannel("probe", "Probe", NotificationManager.IMPORTANCE_DEFAULT));
				NotificationChannel back = nm.getNotificationChannel("probe");
				return back != null ? "kept" : "FAIL:getNotificationChannel returned null";
			}
		});

		check("notification_post", new Check() {
			public String run() {
				NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
				Notification n = new Notification.Builder(ctx, "probe")
				    .setContentTitle("ATL probe")
				    .setContentText("notification check")
				    .setSmallIcon(android.R.drawable.ic_dialog_info)
				    .build();
				nm.notify(7, n);
				nm.cancel(7);
				return "posted and cancelled";
			}
		});

		check("broadcast_in_process", new Check() {
			public String run() throws Throwable {
				final CountDownLatch got = new CountDownLatch(1);
				BroadcastReceiver r = new BroadcastReceiver() {
					public void onReceive(Context c, Intent i) {
						got.countDown();
					}
				};
				registerReceiver(r, new IntentFilter(ACTION_PING));
				sendBroadcast(new Intent(ACTION_PING));
				boolean ok = got.await(5, TimeUnit.SECONDS);
				unregisterReceiver(r);
				return ok ? "received" : "FAIL:not received in 5 s";
			}
		});

		check("alarm_fires", new Check() {
			public String run() throws Throwable {
				return alarm(false);
			}
		});

		check("alarm_cancel", new Check() {
			public String run() throws Throwable {
				return alarm(true);
			}
		});

		check("job_runs", new Check() {
			public String run() throws Throwable {
				return job(false);
			}
		});

		check("job_cancel", new Check() {
			public String run() throws Throwable {
				return job(true);
			}
		});

		check("service_start", new Check() {
			public String run() throws Throwable {
				serviceStarted = new CountDownLatch(1);
				startService(new Intent(ctx, ProbeService.class));
				boolean ok = serviceStarted.await(5, TimeUnit.SECONDS);
				stopService(new Intent(ctx, ProbeService.class));
				return ok ? "onStartCommand ran" : "FAIL:onStartCommand not called in 5 s";
			}
		});

		check("service_bind", new Check() {
			public String run() throws Throwable {
				final CountDownLatch connected = new CountDownLatch(1);
				final ServiceConnection conn = new ServiceConnection() {
					public void onServiceConnected(ComponentName n, IBinder b) {
						connected.countDown();
					}
					public void onServiceDisconnected(ComponentName n) {}
				};
				runOnMain(new Runnable() {
					public void run() {
						bindService(new Intent(ProbeActivity.this, ProbeService.class), conn, BIND_AUTO_CREATE);
					}
				});
				boolean ok = connected.await(5, TimeUnit.SECONDS);
				try {
					unbindService(conn);
				} catch (Throwable ignored) {
				}
				return ok ? "connected" : "FAIL:onServiceConnected not called in 5 s";
			}
		});

		check("provider_query", new Check() {
			public String run() {
				Cursor c = getContentResolver().query(Uri.parse("content://org.oniirainbow.atlprobe.provider/items"), null, null, null, null);
				if (c == null)
					return "FAIL:null cursor";
				try {
					if (!c.moveToFirst())
						return "FAIL:empty cursor";
					return "row: " + c.getString(0);
				} finally {
					c.close();
				}
			}
		});

		check("sqlite", new Check() {
			public String run() {
				SQLiteDatabase db = openOrCreateDatabase("probe.db", MODE_PRIVATE, null);
				try {
					db.execSQL("CREATE TABLE IF NOT EXISTS t (v TEXT)");
					db.execSQL("DELETE FROM t");
					ContentValues v = new ContentValues();
					v.put("v", "hello");
					db.insert("t", null, v);
					Cursor c = db.rawQuery("SELECT v FROM t", null);
					try {
						return c.moveToFirst() && "hello".equals(c.getString(0)) ? "insert and query" : "FAIL:row not read back";
					} finally {
						c.close();
					}
				} finally {
					db.close();
				}
			}
		});

		// Persistence: the harness runs the probe twice; the second run must see the first.
		final int[] runNumber = new int[1];
		check("prefs_persist", new Check() {
			public String run() {
				SharedPreferences p = getSharedPreferences("probe", MODE_PRIVATE);
				int n = p.getInt("runs", 0) + 1;
				p.edit().putInt("runs", n).commit();
				runNumber[0] = n;
				return n == 1 ? "SKIP:first run (count saved)" : "run " + n + " saw earlier runs";
			}
		});

		check("files_persist", new Check() {
			public String run() throws Throwable {
				File f = new File(getFilesDir(), "runs.txt");
				int before = 0;
				if (f.exists()) {
					InputStream in = new FileInputStream(f);
					try {
						byte[] buf = new byte[16];
						int len = in.read(buf);
						before = Integer.parseInt(new String(buf, 0, Math.max(len, 0), "UTF-8").trim());
					} finally {
						in.close();
					}
				}
				OutputStream out = new FileOutputStream(f);
				try {
					out.write(String.valueOf(before + 1).getBytes("UTF-8"));
				} finally {
					out.close();
				}
				if (runNumber[0] > 1 && before == 0)
					return "FAIL:file from the earlier run is missing";
				return before == 0 ? "SKIP:first run (file written)" : "read " + before + " from the earlier run";
			}
		});

		check("loopback_socket", new Check() {
			public String run() throws Throwable {
				final ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
				final AtomicInteger read = new AtomicInteger(-1);
				Thread t = new Thread(new Runnable() {
					public void run() {
						try {
							Socket s = server.accept();
							read.set(s.getInputStream().read());
							s.close();
						} catch (Throwable ignored) {
						}
					}
				});
				t.start();
				Socket c = new Socket("127.0.0.1", server.getLocalPort());
				c.getOutputStream().write(42);
				c.getOutputStream().flush();
				t.join(5000);
				c.close();
				server.close();
				return read.get() == 42 ? "echoed a byte" : "FAIL:read " + read.get();
			}
		});

		check("activity_for_result", new Check() {
			public String run() throws Throwable {
				activityResult = new CountDownLatch(1);
				runOnMain(new Runnable() {
					public void run() {
						startActivityForResult(new Intent(ProbeActivity.this, ResultActivity.class), REQ_RESULT);
					}
				});
				if (!activityResult.await(8, TimeUnit.SECONDS))
					return "FAIL:onActivityResult not called in 8 s";
				return activityResultCode == RESULT_OK ? "RESULT_OK" : "FAIL:result code " + activityResultCode;
			}
		});

		ProbeBundle.run(this); // tracker #1019 P15; SKIP unless installed as the test bundle
		ProbeSettings.run(this); // tracker #1019 P12; SKIP unless the harness seeds settings
		ProbeGamepad.run(this); // tracker #1019 P7; gamepad_device SKIPs without a virtual pad
		ProbeConfig.run(this); // tracker #1019 P9: rotation letterbox and picture-in-picture
		ProbeProfile.run(this);
		ProbeSensors.run(this); // P10 sensors, tracker #1019
		ProbeShare.run(this); // tracker #1019 P11: clipboard round trips, folder grants, MediaStore insert
		ProbeCamera.run(this); // tracker #1019 P8: no-camera and denied paths; frames need a camera
		ProbeGmsCaller.run(this); // tracker #1019 P20a: caller lookup for microG, gstub meta-data
		ProbeParcel.run(this); // tracker #1019 P20a: Android parcel flags, WorkSource, binder liveness
	}

	String alarm(boolean cancel) throws Throwable {
		final CountDownLatch fired = new CountDownLatch(1);
		String action = ACTION_ALARM + (cancel ? ".cancel" : ".fire");
		BroadcastReceiver r = new BroadcastReceiver() {
			public void onReceive(Context c, Intent i) {
				fired.countDown();
			}
		};
		registerReceiver(r, new IntentFilter(action));
		AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
		PendingIntent pi = PendingIntent.getBroadcast(this, cancel ? 2 : 1, new Intent(action), PendingIntent.FLAG_IMMUTABLE);
		am.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + 1000, pi);
		if (cancel)
			am.cancel(pi);
		boolean didFire = fired.await(4, TimeUnit.SECONDS);
		unregisterReceiver(r);
		if (cancel)
			return didFire ? "FAIL:a cancelled alarm still fired" : "cancelled alarm did not fire";
		return didFire ? "fired after 1 s" : "FAIL:alarm did not fire in 4 s";
	}

	String job(boolean cancel) throws Throwable {
		jobRan = new CountDownLatch(1);
		JobScheduler js = (JobScheduler) getSystemService(JOB_SCHEDULER_SERVICE);
		int id = cancel ? 12 : 11;
		JobInfo info = new JobInfo.Builder(id, new ComponentName(this, ProbeJobService.class))
		    .setMinimumLatency(1000)
		    .setOverrideDeadline(1500)
		    .build();
		int r = js.schedule(info);
		if (r != JobScheduler.RESULT_SUCCESS)
			return "FAIL:schedule returned " + r;
		if (cancel)
			js.cancel(id);
		boolean ran = jobRan.await(5, TimeUnit.SECONDS);
		if (cancel)
			return ran ? "FAIL:a cancelled job still ran" : "cancelled job did not run";
		return ran ? "ran after 1 s" : "FAIL:job did not run in 5 s";
	}

	@Override
	public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
		if (code != REQ_PERMISSION)
			return;
		StringBuilder b = new StringBuilder();
		for (int i = 0; i < permissions.length && i < results.length; i++)
			b.append(permissions[i].replace("android.permission.", "")).append('=')
			    .append(results[i] == PackageManager.PERMISSION_GRANTED ? "granted" : "denied").append(' ');
		permissionAnswer = "answered " + b.toString().trim();
		CountDownLatch l = permissionAnswered;
		if (l != null)
			l.countDown();
	}

	@Override
	protected void onActivityResult(int request, int result, Intent data) {
		if (request != REQ_RESULT)
			return;
		activityResultCode = result;
		CountDownLatch l = activityResult;
		if (l != null)
			l.countDown();
	}
}
