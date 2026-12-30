package android.atl;

import android.os.UserHandle;
import android.util.JsonReader;
import android.util.JsonToken;
import android.util.Slog;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The Android profile this ATL process runs in (doc/Profiles.md, tracker #1019 piece P1).
 *
 * The main executable chooses the profile at start-up ("--profile", else ATL_PROFILE, else
 * personal), checks it, points ANDROID_APP_DATA_DIR at the profile base, and leaves the id in
 * ATL_PROFILE. This class reads the rest from the profile record. It never writes profile
 * files: the runtime service (doc/RuntimeService.md) is their only writer.
 *
 * Anything that crosses a profile boundary goes through {@link #request}, which asks the
 * runtime service and treats every answer other than "allow" (including no service) as a
 * refusal.
 */
public final class ATLProfile {
	private static final String TAG = "ATLProfile";
	public static final String PERSONAL = "personal";

	public static final class Record {
		public final String id;
		public final int userId;
		public final String name;
		public final String kind;
		public final String color;
		public final String state;

		Record(String id, int userId, String name, String kind, String color, String state) {
			this.id = id;
			this.userId = userId;
			this.name = name;
			this.kind = kind;
			this.color = color;
			this.state = state;
		}
	}

	private static Record self;

	private ATLProfile() {}

	/** The profile id of this process. */
	public static String id() {
		String id = System.getenv("ATL_PROFILE");
		return id == null || id.isEmpty() ? PERSONAL : id;
	}

	public static boolean isPersonal() {
		return PERSONAL.equals(id());
	}

	/** The profile record of this process; personal has fixed defaults when its file is absent. */
	public static synchronized Record self() {
		if (self == null) {
			Record r = readRecord(id());
			if (r == null)
				r = isPersonal() ? personalDefaults() : new Record(id(), UserHandle.USER_NULL, id(), "custom", null, "active");
			self = r;
		}
		return self;
	}

	/** The Android user id apps in this profile see: 0 in personal, the record's userId elsewhere. */
	public static int userId() {
		return isPersonal() ? UserHandle.USER_OWNER : self().userId;
	}

	public static String kind() {
		return isPersonal() ? PERSONAL : self().kind;
	}

	public static String name() {
		return self().name;
	}

	/** GApplication and window id of a package in this profile (doc/Profiles.md). */
	public static String appId(String packageName) {
		if (isPersonal())
			return packageName;
		return packageName + ".p_" + id().replace('-', '_');
	}

	/**
	 * The data root: the personal profile base, which holds _profiles_/ and profiles/.
	 */
	public static File dataRoot() {
		File base = ATLPaths.app_data_dir_base;
		return isPersonal() ? base : base.getParentFile().getParentFile();
	}

	/** The record of another profile, by its Android user id, or null. */
	public static Record recordForUser(int userId) {
		if (userId == userId())
			return self();
		if (userId == UserHandle.USER_OWNER)
			return readRecordOrDefaults(PERSONAL);
		File dir = new File(dataRoot(), "_profiles_");
		if (Files.isSymbolicLink(dir.toPath()))
			return null;
		String[] names = dir.list();
		if (names == null)
			return null;
		for (String name : names) {
			if (!name.endsWith(".json"))
				continue;
			Record r = readRecord(name.substring(0, name.length() - 5));
			if (r != null && r.userId == userId)
				return r;
		}
		return null;
	}

	/**
	 * The profiles this app may start itself in, besides its own (UserManager.getUserProfiles,
	 * CrossProfileApps). Only the runtime service can answer that under the rules, and its
	 * interface has no question for it yet, so the answer is none: the app sees its own
	 * profile only, which is what a refusal would give it anyway.
	 */
	public static List<UserHandle> startableProfiles() {
		return Collections.emptyList();
	}

	/**
	 * Sends a cross-profile request (doc/Profiles.md service names) to the runtime service.
	 * Exactly one of hostTarget or targetProfile is used. payload holds key, value pairs of
	 * strings (uri, intent_json, mime). Returns "allow", "deny" or "cancelled".
	 * May block until the person answers a question, so never call it on the UI thread.
	 */
	public static String request(String service, String targetProfile, String targetPackage, boolean hostTarget, String... payload) {
		int n = payload.length / 2;
		String[] keys = new String[n];
		String[] values = new String[n];
		for (int i = 0; i < n; i++) {
			keys[i] = payload[2 * i];
			values[i] = payload[2 * i + 1];
		}
		try {
			String decision = nativeRequest(service, targetProfile, targetPackage, hostTarget, keys, values);
			return decision == null ? "deny" : decision;
		} catch (Throwable t) {
			Slog.w(TAG, "request " + service + " refused: " + t);
			return "deny";
		}
	}

	/** The runtime service's answer to an install request (doc/RuntimeService.md, {@code atl.install}). */
	public static final class InstallResult {
		/** "allow" (installed), "cancelled" (the person said no) or "deny". */
		public final String decision;
		/** With "deny": the service's error name (SignerMismatch, Downgrade, CannotRun, Invalid, NotAllowed, ...). */
		public final String error;
		public final String message;
		/** With "allow": the package that is now installed. */
		public final String packageName;

		InstallResult(String decision, String error, String message, String packageName) {
			this.decision = decision;
			this.error = error;
			this.message = message;
			this.packageName = packageName;
		}
	}

	/**
	 * Asks the runtime service to install the APK at {@code path} into this process's own profile
	 * after the person confirmed it in the host's native dialog. The service decides who the caller
	 * is from the scope it started this process in; only the file and an optional package name are
	 * sent. Blocks until the install ended or was refused, so never call it on the UI thread.
	 * Without the native bridge or the service the answer is a "deny" that says so.
	 */
	public static InstallResult requestInstall(String path, String expectedPackage) {
		try {
			String[] r = nativeInstall(id(), path, expectedPackage);
			if (r != null && r.length == 4 && r[0] != null)
				return new InstallResult(r[0], r[1], r[2], r[3]);
		} catch (Throwable t) {
			Slog.w(TAG, "install request refused: " + t);
			return new InstallResult("deny", "Unavailable", "The host install service is not available to this app", null);
		}
		return new InstallResult("deny", "Failed", "The host install service gave no answer", null);
	}

	/** Whether this exact running app has a native installation request route. */
	public static boolean installServiceAvailable() {
		try {
			return nativeServiceAvailable();
		} catch (Throwable t) {
			return false;
		}
	}

	private static Record personalDefaults() {
		return new Record(PERSONAL, UserHandle.USER_OWNER, "Personal", PERSONAL, null, "active");
	}

	private static Record readRecordOrDefaults(String id) {
		Record r = readRecord(id);
		return r == null && PERSONAL.equals(id) ? personalDefaults() : r;
	}

	private static Record readRecord(String id) {
		File dir = new File(dataRoot(), "_profiles_");
		File file = new File(dir, id + ".json");
		if (Files.isSymbolicLink(dir.toPath()) || Files.isSymbolicLink(file.toPath()) || !file.isFile())
			return null;
		String recordId = id, name = null, kind = null, color = null, state = "active";
		int userId = UserHandle.USER_NULL;
		try (JsonReader r = new JsonReader(new InputStreamReader(new FileInputStream(file), "UTF-8"))) {
			r.beginObject();
			while (r.hasNext()) {
				String key = r.nextName();
				JsonToken t = r.peek();
				if (key.equals("userId") && t == JsonToken.NUMBER)
					userId = r.nextInt();
				else if (t != JsonToken.STRING) {
					r.skipValue();
					continue;
				} else if (key.equals("id"))
					recordId = r.nextString();
				else if (key.equals("name"))
					name = r.nextString();
				else if (key.equals("kind"))
					kind = r.nextString();
				else if (key.equals("color"))
					color = r.nextString();
				else if (key.equals("state"))
					state = r.nextString();
				else
					r.skipValue();
			}
			r.endObject();
		} catch (IOException | RuntimeException e) {
			Slog.w(TAG, "unreadable profile record " + file + ": " + e);
			return null;
		}
		if (!id.equals(recordId))
			return null;
		if (PERSONAL.equals(id))
			userId = UserHandle.USER_OWNER;
		return new Record(id, userId, name == null || name.isEmpty() ? id : name,
		                  kind == null ? (PERSONAL.equals(id) ? PERSONAL : "custom") : kind, color, state);
	}

	private static native String[] nativeInstall(String targetProfile, String apkPath, String expectedPackage);

	private static native boolean nativeServiceAvailable();

	private static native String nativeRequest(String service, String targetProfile, String targetPackage, boolean host,
	                                           String[] keys, String[] values);
}
