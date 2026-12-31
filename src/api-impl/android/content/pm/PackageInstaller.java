package android.content.pm;

import android.app.Application;
import android.atl.ATLInstallSource;
import android.atl.ATLLoadedApp;
import android.atl.ATLProfile;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Slog;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A bounded PackageInstaller: one package per session, {@link SessionParams#MODE_FULL_INSTALL} only.
 *
 * <p>Install confirmation is the host's, not Android's: {@link Session#commit} hands the staged
 * file to the ATL runtime service (doc/RuntimeService.md, {@code atl.install}), which checks it,
 * shows the person its own native question outside the Android app, and installs exactly the
 * bytes approved into this app's own profile. The status intent is sent only after that finished,
 * so it is always terminal: {@link #STATUS_SUCCESS}, a failure, or {@link #STATUS_FAILURE_ABORTED}
 * when the person declined. {@link #STATUS_PENDING_USER_ACTION} is never sent because there is no
 * Android activity to hand the app. {@code MODE_INHERIT_EXISTING} and uninstall are
 * not supported and fail explicitly. A session lives in this process only and its staged file is
 * removed when it ends.
 */
public class PackageInstaller {
	private static final String TAG = "PackageInstaller";

	public static final String EXTRA_STATUS = "android.content.pm.extra.STATUS";
	public static final String EXTRA_STATUS_MESSAGE = "android.content.pm.extra.STATUS_MESSAGE";
	public static final String EXTRA_PACKAGE_NAME = "android.content.pm.extra.PACKAGE_NAME";
	public static final String EXTRA_SESSION_ID = "android.content.pm.extra.SESSION_ID";

	public static final int STATUS_PENDING_USER_ACTION = -1;
	public static final int STATUS_SUCCESS = 0;
	public static final int STATUS_FAILURE = 1;
	public static final int STATUS_FAILURE_BLOCKED = 2;
	public static final int STATUS_FAILURE_ABORTED = 3;
	public static final int STATUS_FAILURE_INVALID = 4;
	public static final int STATUS_FAILURE_CONFLICT = 5;
	public static final int STATUS_FAILURE_STORAGE = 6;
	public static final int STATUS_FAILURE_INCOMPATIBLE = 7;

	/** The service refuses larger files, so a stream cannot fill the disk. */
	static final long MAX_APK_BYTES = 4L << 30;

	private static PackageInstaller instance;

	private final Map<Integer, SessionState> sessions = Collections.synchronizedMap(new LinkedHashMap<>());
	private final List<CallbackHolder> callbacks = new CopyOnWriteArrayList<>();
	private int nextId = 1;
	private boolean staleRemoved;

	PackageInstaller() {}

	/** The one installer of this app (sessions are per process). */
	public static synchronized PackageInstaller get() {
		if (instance == null)
			instance = new PackageInstaller();
		return instance;
	}

	/**
	 * Whether this app may ask to install packages: it declares REQUEST_INSTALL_PACKAGES in its
	 * manifest, and the host confirms this running app has an install request route. The service re-checks the manifest
	 * of the installed app itself and never takes the app's word.
	 */
	public static boolean mayRequestInstalls() {
		Application app = ATLLoadedApp.getPrimaryApplication().getApplication();
		if (app == null || !declaresInstallPermission())
			return false;
		return ATLProfile.installServiceAvailable();
	}

	static boolean declaresInstallPermission() {
		return ATLLoadedApp.getPrimaryApplication().pkg.requestedPermissions.contains("android.permission.REQUEST_INSTALL_PACKAGES");
	}

	// ---- Sessions ----

	/** Creates a session. Only a full install is supported. */
	public int createSession(SessionParams params) throws IOException {
		if (params == null)
			throw new NullPointerException("params");
		if (params.mode != SessionParams.MODE_FULL_INSTALL)
			throw new IllegalArgumentException("Only MODE_FULL_INSTALL is supported; MODE_INHERIT_EXISTING is not");
		if (params.appPackageName != null && !ATLInstallSource.validPackage(params.appPackageName))
			throw new IllegalArgumentException("Not a package name: " + params.appPackageName);
		SessionState state;
		synchronized (this) {
			removeStaleStaging();
			int id = nextId++;
			File dir = new File(stagingRoot(), "session-" + id);
			if (!dir.mkdirs() && !dir.isDirectory())
				throw new IOException("Cannot create the staging folder for the session");
			state = new SessionState(id, params, dir);
			sessions.put(id, state);
		}
		notifyCallbacks(state.id, Event.CREATED, false, 0f);
		return state.id;
	}

	/** Opens a session of this app that has not ended. */
	public Session openSession(int sessionId) throws IOException {
		SessionState state = sessions.get(sessionId);
		if (state == null || state.finished)
			throw new SecurityException("Session " + sessionId + " does not exist or has ended");
		return new Session(this, state);
	}

	public void abandonSession(int sessionId) {
		SessionState state = sessions.get(sessionId);
		if (state == null || state.finished)
			throw new SecurityException("Session " + sessionId + " does not exist or has ended");
		abandon(state);
	}

	public SessionInfo getSessionInfo(int sessionId) {
		SessionState state = sessions.get(sessionId);
		return state == null || state.finished ? null : state.info();
	}

	/** The sessions of this app that have not ended. */
	public List<SessionInfo> getMySessions() {
		List<SessionInfo> list = new ArrayList<>();
		synchronized (sessions) {
			for (SessionState state : sessions.values())
				if (!state.finished)
					list.add(state.info());
		}
		return list;
	}

	public List<SessionInfo> getAllSessions() {
		return getMySessions();
	}

	public void registerSessionCallback(SessionCallback callback) {
		registerSessionCallback(callback, new Handler(Looper.getMainLooper()));
	}

	public void registerSessionCallback(SessionCallback callback, Handler handler) {
		if (callback == null)
			throw new NullPointerException("callback");
		callbacks.add(new CallbackHolder(callback, handler != null ? handler : new Handler(Looper.getMainLooper())));
	}

	public void unregisterSessionCallback(SessionCallback callback) {
		for (CallbackHolder holder : callbacks)
			if (holder.callback == callback)
				callbacks.remove(holder);
	}

	// ---- Internals ----

	private File stagingRoot() {
		Context context = ATLLoadedApp.getPrimaryApplication().getApplication();
		return new File(context.getCacheDir(), "atl-package-installer");
	}

	/** Sessions do not outlive the process, so whatever an earlier process left is removed once. */
	private void removeStaleStaging() {
		if (staleRemoved)
			return;
		staleRemoved = true;
		deleteTree(stagingRoot());
	}

	/** Deletes a staging folder: only plain files and folders below it, links are removed, not followed. */
	static void deleteTree(File file) {
		File[] children = java.nio.file.Files.isSymbolicLink(file.toPath()) ? null : file.listFiles();
		if (children != null)
			for (File child : children)
				deleteTree(child);
		file.delete();
	}

	private void abandon(SessionState state) {
		synchronized (state) {
			if (state.finished || state.committed)
				return; // Once committed, only the person's answer in the host dialog ends the session.
			state.finished = true;
		}
		deleteTree(state.dir);
		sessions.remove(state.id);
		notifyCallbacks(state.id, Event.FINISHED, false, 0f);
	}

	private void commit(SessionState state, IntentSender receiver) {
		if (receiver == null)
			throw new NullPointerException("statusReceiver");
		synchronized (state) {
			if (state.finished || state.committed)
				throw new IllegalStateException("Session " + state.id + " was already committed or abandoned");
			if (state.openStreams > 0)
				throw new IllegalStateException("Close the streams from openWrite before commit");
			state.committed = true;
		}
		notifyCallbacks(state.id, Event.ACTIVE, true, 0f);
		Thread worker = new Thread(new Runnable() {
			@Override
			public void run() {
				runInstall(state, receiver);
			}
		}, "ATL PackageInstaller session " + state.id);
		worker.setDaemon(true);
		worker.start();
	}

	private void runInstall(SessionState state, IntentSender receiver) {
		int status = STATUS_FAILURE;
		String message = "The install did not run";
		String installed = null;
		try {
			String problem = state.problemWithStagedFile();
			if (problem != null) {
				status = STATUS_FAILURE_INVALID;
				message = problem;
			} else {
				File payload = state.payload();
				String staged = ATLInstallSource.sha256(payload);
				ATLProfile.InstallResult result = ATLProfile.requestInstall(payload.getPath(), state.params.appPackageName);
				status = statusFor(result);
				message = messageFor(result);
				if (status == STATUS_SUCCESS) {
					installed = result.packageName;
					String wrong;
					if (state.files.size() == 1) {
						wrong = verifyInstalled(installed, staged);
					} else if (!staged.equals(ATLInstallSource.recordString(installed, "bundleSha256"))) {
						wrong = "The approved APK set was not installed";
					} else {
						String base = ATLInstallSource.recordString(installed, "apkSha256");
						wrong = base == null ? "Missing base APK receipt" : verifyInstalled(installed, base);
					}
					if (wrong != null) {
						status = STATUS_FAILURE;
						message = wrong;
						installed = null;
					}
				}
			}
		} catch (IOException | RuntimeException e) {
			Slog.w(TAG, "install of session " + state.id + " failed: " + e);
			status = STATUS_FAILURE;
			message = "The install could not be carried out: " + e.getMessage();
		}
		finish(state, receiver, status, message, installed);
	}

	/** Null when this profile now has exactly the staged APK installed under that package name. */
	static String verifyInstalled(String packageName, String stagedSha256) throws IOException {
		File apk = ATLInstallSource.installedApk(packageName);
		if (apk == null)
			return "The host reported the install, but the app is not installed in this profile";
		if (!stagedSha256.equals(ATLInstallSource.sha256(apk)) || !stagedSha256.equals(ATLInstallSource.recordString(packageName, "apkSha256")))
			return "The installed app is not the file that was approved";
		return null;
	}

	private void finish(SessionState state, IntentSender receiver, int status, String message, String installed) {
		synchronized (state) {
			state.finished = true;
		}
		deleteTree(state.dir);
		sessions.remove(state.id);
		Intent fill = new Intent();
		fill.putExtra(EXTRA_STATUS, status);
		fill.putExtra(EXTRA_STATUS_MESSAGE, message);
		fill.putExtra(EXTRA_SESSION_ID, state.id);
		if (installed != null)
			fill.putExtra(EXTRA_PACKAGE_NAME, installed);
		else if (state.params.appPackageName != null)
			fill.putExtra(EXTRA_PACKAGE_NAME, state.params.appPackageName);
		new Handler(Looper.getMainLooper()).post(new Runnable() {
			@Override
			public void run() {
				try {
					receiver.sendIntent(ATLLoadedApp.getPrimaryApplication().getApplication(), 0, fill, null, null);
				} catch (IntentSender.SendIntentException e) {
					Slog.w(TAG, "status receiver of session " + state.id + " is gone: " + e);
				}
			}
		});
		notifyCallbacks(state.id, Event.ACTIVE, false, 0f);
		notifyCallbacks(state.id, Event.FINISHED, status == STATUS_SUCCESS, 0f);
	}

	/** The status the service's answer means; never {@link #STATUS_PENDING_USER_ACTION}. */
	static int statusFor(ATLProfile.InstallResult result) {
		if ("allow".equals(result.decision))
			return STATUS_SUCCESS;
		if ("cancelled".equals(result.decision))
			return STATUS_FAILURE_ABORTED;
		String error = result.error == null ? "" : result.error;
		switch (error) {
		case "SignerMismatch":
			return STATUS_FAILURE_CONFLICT;
		case "CannotRun":
			return STATUS_FAILURE_INCOMPATIBLE;
		case "Downgrade":
		case "Invalid":
			return STATUS_FAILURE_INVALID;
		case "NotAllowed":
		case "NoSuchPackage":
		case "Paused":
		case "Locked":
		case "Busy":
			return STATUS_FAILURE_BLOCKED;
		default:
			return STATUS_FAILURE;
		}
	}

	static String messageFor(ATLProfile.InstallResult result) {
		if ("allow".equals(result.decision))
			return "Installed";
		if ("cancelled".equals(result.decision))
			return "The install was declined in the host's confirmation";
		return result.message != null ? result.message : "The install was refused";
	}

	private enum Event { CREATED, ACTIVE, PROGRESS, FINISHED }

	private void notifyCallbacks(int id, Event event, boolean flag, float progress) {
		for (CallbackHolder holder : callbacks) {
			holder.handler.post(new Runnable() {
				@Override
				public void run() {
					switch (event) {
					case CREATED:
						holder.callback.onCreated(id);
						break;
					case ACTIVE:
						holder.callback.onActiveChanged(id, flag);
						break;
					case PROGRESS:
						holder.callback.onProgressChanged(id, progress);
						break;
					case FINISHED:
						holder.callback.onFinished(id, flag);
						break;
					}
				}
			});
		}
	}

	private static final class CallbackHolder {
		final SessionCallback callback;
		final Handler handler;

		CallbackHolder(SessionCallback callback, Handler handler) {
			this.callback = callback;
			this.handler = handler;
		}
	}

	/** What one session knows. Only its own folder below the staging root is ever touched. */
	private static final class SessionState {
		final int id;
		final SessionParams params;
		final File dir;
		final Map<String, File> files = new LinkedHashMap<>();
		final Map<String, Long> lengths = new LinkedHashMap<>();
		int openStreams;
		boolean committed;
		boolean finished;
		float progress;

		SessionState(int id, SessionParams params, File dir) {
			this.id = id;
			this.params = params;
			this.dir = dir;
		}

		// Caller names are logical keys only, never paths or raw archive entries.
		File payload() throws IOException {
			if (files.size() == 1)
				return files.values().iterator().next();
			File archive = new File(dir, "session.apks");
			try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(archive))) {
				zip.setLevel(0);
				byte[] buffer = new byte[65536];
				int index = 0;
				for (Map.Entry<String, File> entry : files.entrySet()) {
					String key = entry.getKey();
					String name = key.equals("base.apk") || key.equals("base-master.apk") ? "base.apk" : "part" + index + ".apk";
					index++;
					zip.putNextEntry(new java.util.zip.ZipEntry(name));
					try (InputStream input = new FileInputStream(entry.getValue())) {
						int n;
						while ((n = input.read(buffer)) > 0)
							zip.write(buffer, 0, n);
					}
					zip.closeEntry();
				}
			}
			if (archive.length() > MAX_APK_BYTES)
				throw new IOException("Install session exceeds the size limit");
			return archive;
		}

		SessionInfo info() {
			SessionInfo info = new SessionInfo();
			info.sessionId = id;
			info.installerPackageName = ATLLoadedApp.getPrimaryApplication().pkg.packageName;
			info.appPackageName = params.appPackageName;
			info.appLabel = params.appLabel;
			info.mode = params.mode;
			info.size = params.size;
			info.progress = progress;
			info.active = committed && !finished;
			return info;
		}

		/** Null if the staged file can be installed, else a sentence for the app's developer. */
		String problemWithStagedFile() {
			if (files.isEmpty())
				return "No APK was written to the session";
			long remaining = MAX_APK_BYTES;
			for (Map.Entry<String, File> entry : files.entrySet()) {
				File file = entry.getValue();
				long size = file.length();
				if (!file.isFile() || size == 0 || size > remaining)
					return "Missing, empty or oversized APK";
				remaining -= size;
				Long expected = lengths.get(entry.getKey());
				if (expected != null && expected.longValue() != size)
					return "The APK has " + size + " bytes, but the session announced " + expected;
			}
			return null;
		}
	}

	// ---- Session ----

	/** A handle on one session of this app. */
	public static class Session implements Closeable {
		private final PackageInstaller installer;
		private final SessionState state;

		Session(PackageInstaller installer, SessionState state) {
			this.installer = installer;
			this.state = state;
		}

		/**
		 * Opens a stream that writes one named APK at {@code offsetBytes}. Nothing is
		 * truncated (as on Android); {@code lengthBytes} is the file's final size or -1 when
		 * unknown, and is checked at commit. Distinct names stage independent APKs.
		 */
		public OutputStream openWrite(String name, long offsetBytes, long lengthBytes) throws IOException {
			if (name == null || name.isEmpty() || name.equals(".") || name.equals("..") || name.indexOf('/') >= 0 || name.indexOf('\0') >= 0)
				throw new IllegalArgumentException("Not a file name: " + name);
			if (offsetBytes < 0 || lengthBytes < -1)
				throw new IllegalArgumentException("Offset and length must not be negative (length -1 means unknown)");
			if (lengthBytes > MAX_APK_BYTES || offsetBytes > MAX_APK_BYTES)
				throw new IOException("The file is larger than any APK this device accepts");
			synchronized (state) {
				if (state.finished || state.committed)
					throw new IllegalStateException("The session was already committed or abandoned");
				File target = state.files.get(name);
				if (target == null) {
					if (state.files.size() >= 512)
						throw new IOException("Too many APKs in this session");
					target = new File(state.dir, "file-" + state.files.size() + ".apk");
				}
				RandomAccessFile file = new RandomAccessFile(target, "rw");
				state.files.put(name, target);
				if (lengthBytes >= 0)
					state.lengths.put(name, lengthBytes);
				try {
					file.seek(offsetBytes);
				} catch (IOException e) {
					file.close();
					throw e;
				}
				state.openStreams++;
				return new StagedStream(state, file, offsetBytes);
			}
		}

		/** Makes what was written to a stream of this session durable. */
		public void fsync(OutputStream out) throws IOException {
			if (!(out instanceof StagedStream))
				throw new IOException("Unrecognized stream");
			((StagedStream)out).sync();
		}

		public InputStream openRead(String name) throws IOException {
			synchronized (state) {
				if (!state.files.containsKey(name))
					throw new FileNotFoundException(name);
				return new FileInputStream(state.files.get(name));
			}
		}

		public String[] getNames() throws IOException {
			synchronized (state) {
				return state.files.keySet().toArray(new String[0]);
			}
		}

		public void removeSplit(String splitName) throws IOException {
			throw new UnsupportedOperationException("Split APKs are not supported");
		}

		public void setStagingProgress(float progress) {
			state.progress = Math.max(0f, Math.min(1f, progress));
			installer.notifyCallbacks(state.id, Event.PROGRESS, false, state.progress);
		}

		/**
		 * Sends the staged APK for installation. The status goes to {@code statusReceiver} once
		 * the host's confirmation was answered and the install ended; see the class description.
		 */
		public void commit(IntentSender statusReceiver) {
			installer.commit(state, statusReceiver);
		}

		/** Ends a session that was not committed and deletes its file. After commit, the person's answer in the host dialog decides. */
		public void abandon() {
			installer.abandon(state);
		}

		public void close() {}
	}

	private static final class StagedStream extends OutputStream {
		private final SessionState state;
		private final RandomAccessFile file;
		private long position;
		private boolean closed;

		StagedStream(SessionState state, RandomAccessFile file, long start) {
			this.state = state;
			this.file = file;
			this.position = start;
		}

		private void check(int more) throws IOException {
			if (closed)
				throw new IOException("Stream closed");
			if (position + more > MAX_APK_BYTES)
				throw new IOException("The file is larger than any APK this device accepts");
		}

		@Override
		public void write(int b) throws IOException {
			check(1);
			file.write(b);
			position++;
		}

		@Override
		public void write(byte[] b, int off, int len) throws IOException {
			check(len);
			file.write(b, off, len);
			position += len;
		}

		void sync() throws IOException {
			if (closed)
				throw new IOException("Stream closed");
			file.getFD().sync();
		}

		@Override
		public void close() throws IOException {
			if (closed)
				return;
			closed = true;
			synchronized (state) {
				state.openStreams--;
			}
			file.close();
		}
	}

	// ---- Parameters and information ----

	public static class SessionParams {
		public static final int MODE_FULL_INSTALL = 1;
		public static final int MODE_INHERIT_EXISTING = 2;
		public static final int USER_ACTION_UNSPECIFIED = 0;
		public static final int USER_ACTION_REQUIRED = 1;
		public static final int USER_ACTION_NOT_REQUIRED = 2;

		final int mode;
		String appPackageName;
		CharSequence appLabel;
		long size = -1;

		public SessionParams(int mode) {
			this.mode = mode;
		}

		public void setAppPackageName(String appPackageName) {
			this.appPackageName = appPackageName;
		}

		public void setAppLabel(CharSequence appLabel) {
			this.appLabel = appLabel;
		}

		public void setSize(long sizeBytes) {
			this.size = sizeBytes;
		}

		// Accepted for compatibility; the host install question has no use for them.
		public void setInstallLocation(int installLocation) {}

		public void setOriginatingUri(Uri originatingUri) {}

		public void setReferrerUri(Uri referrerUri) {}

		public void setInstallReason(int installReason) {}

		/** The host always asks the person; USER_ACTION_NOT_REQUIRED is accepted and not honored. */
		public void setRequireUserAction(int requireUserAction) {}
	}

	public static class SessionInfo {
		int sessionId;
		String installerPackageName;
		String appPackageName;
		CharSequence appLabel;
		int mode;
		long size;
		float progress;
		boolean active;

		SessionInfo() {}

		public int getSessionId() {
			return sessionId;
		}

		public String getInstallerPackageName() {
			return installerPackageName;
		}

		public String getAppPackageName() {
			return appPackageName;
		}

		public CharSequence getAppLabel() {
			return appLabel;
		}

		public int getMode() {
			return mode;
		}

		public long getSize() {
			return size;
		}

		public float getProgress() {
			return progress;
		}

		public boolean isActive() {
			return active;
		}
	}

	public abstract static class SessionCallback {
		public abstract void onActiveChanged(int sessionId, boolean active);

		public abstract void onBadgingChanged(int sessionId);

		public abstract void onCreated(int sessionId);

		public abstract void onFinished(int sessionId, boolean success);

		public abstract void onProgressChanged(int sessionId, float progress);
	}
}
