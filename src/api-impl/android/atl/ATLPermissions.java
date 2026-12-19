package android.atl;

import android.app.Activity;
import android.atl.annotation.Export;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.system.Os;
import android.system.OsConstants;
import android.util.JsonReader;
import android.util.JsonToken;
import android.util.JsonWriter;
import android.util.Slog;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Runtime permission answers for the running app.
 *
 * requestPermissions always gets an answer: from a permission that needs no prompt,
 * from an earlier answer in `_registry_/<package>.grants.json` (format in
 * doc/PackageState.md), or from a prompt with Allow / Only this time / Don't allow.
 * After two "Don't allow" answers the group is denied without asking.
 */
public final class ATLPermissions {
	private static final String TAG = "ATLPermissions";

	public static final int ALLOW = 0;
	public static final int ONLY_THIS_TIME = 1;
	public static final int DENY = 2;

	/** Prompt groups: the permissions one answer covers, and the words the prompt uses. */
	private static final class Group {
		final String id;
		final String action;
		final String[] permissions;
		final String envSwitch; // existing ATL_UGLY_ENABLE_* switch that counts as Allow, or null

		Group(String id, String action, String envSwitch, String... permissions) {
			this.id = id;
			this.action = action;
			this.envSwitch = envSwitch;
			this.permissions = permissions;
		}
	}

	private static final Group[] GROUPS = {
		new Group("microphone", "use your microphone", "ATL_UGLY_ENABLE_MICROPHONE",
		          "android.permission.RECORD_AUDIO"),
		new Group("location", "use your location", "ATL_UGLY_ENABLE_LOCATION",
		          "android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION",
		          "android.permission.ACCESS_BACKGROUND_LOCATION"),
		new Group("camera", "take photos and record video", null,
		          "android.permission.CAMERA"),
	};

	/** Granted without a prompt, as before, until per-app sandbox profiles exist. */
	private static final Set<String> AUTO_GRANTED = new HashSet<String>();
	static {
		String[] auto = {
			"android.permission.WRITE_EXTERNAL_STORAGE", "android.permission.READ_EXTERNAL_STORAGE",
			"android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO",
			"android.permission.READ_MEDIA_AUDIO", "android.permission.ACCESS_NETWORK_STATE",
			"android.permission.INTERNET", "android.permission.ACCESS_WIFI_STATE",
			"android.permission.POST_NOTIFICATIONS", "android.permission.VIBRATE",
			"android.permission.WAKE_LOCK", "android.permission.FOREGROUND_SERVICE",
			"com.google.android.c2dm.permission.SEND",
		};
		for (String p : auto)
			AUTO_GRANTED.add(p);
	}

	private static final Map<String, Boolean> sessionGrants = new HashMap<String, Boolean>(); // group id -> granted
	private static final Map<Integer, Pending> pendingPrompts = new HashMap<Integer, Pending>();
	private static int nextPromptId = 1;

	private ATLPermissions() {}

	private static Group groupOf(String permission) {
		for (Group g : GROUPS)
			for (String p : g.permissions)
				if (p.equals(permission))
					return g;
		return null;
	}

	// --- grants file ---

	/** lstat-based, so a data base under a symlinked /home (as on Bazzite) still works. */
	private static boolean isSymlink(File f) {
		try {
			return OsConstants.S_ISLNK(Os.lstat(f.getPath()).st_mode);
		} catch (Exception e) {
			return false; // absent
		}
	}

	private static File grantsFile(String packageName) {
		return new File(new File(ATLPaths.app_data_dir_base, "_registry_"), packageName + ".grants.json");
	}

	/** Reads the whole file, keeping unknown keys. Returns an empty map if absent or unreadable. */
	@SuppressWarnings("unchecked")
	private static Map<String, Object> readGrantsFile(String packageName) {
		File f = grantsFile(packageName);
		try {
			if (isSymlink(f.getParentFile()) || isSymlink(f) || !f.isFile())
				return new LinkedHashMap<String, Object>();
			JsonReader r = new JsonReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
			try {
				Object v = readValue(r);
				if (v instanceof Map)
					return (Map<String, Object>)v;
			} finally {
				r.close();
			}
		} catch (Exception e) {
			Slog.w(TAG, "ignoring unreadable " + f + ": " + e);
		}
		return new LinkedHashMap<String, Object>();
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> grantEntry(Map<String, Object> file, String permission) {
		Object grants = file.get("grants");
		if (!(grants instanceof Map))
			return null;
		Object e = ((Map<String, Object>)grants).get(permission);
		return e instanceof Map ? (Map<String, Object>)e : null;
	}

	@SuppressWarnings("unchecked")
	private static void writeAnswer(String packageName, Group group, boolean granted) {
		Map<String, Object> file = readGrantsFile(packageName);
		file.put("version", Long.valueOf(1));
		Object grantsObj = file.get("grants");
		Map<String, Object> grants = grantsObj instanceof Map ? (Map<String, Object>)grantsObj : new LinkedHashMap<String, Object>();
		file.put("grants", grants);
		for (String p : group.permissions) {
			Map<String, Object> e = grantEntry(file, p);
			if (e == null) {
				e = new LinkedHashMap<String, Object>();
				grants.put(p, e);
			}
			e.put("state", granted ? "granted" : "denied");
			if (granted) {
				e.remove("denials");
			} else {
				long denials = e.get("denials") instanceof Number ? ((Number)e.get("denials")).longValue() : 0;
				e.put("denials", Long.valueOf(denials + 1));
			}
		}
		File f = grantsFile(packageName);
		File dir = f.getParentFile();
		try {
			if (isSymlink(dir))
				throw new IOException("refusing redirected " + dir);
			dir.mkdirs();
			File tmp = File.createTempFile(packageName + ".grants.", ".tmp", dir);
			JsonWriter w = new JsonWriter(new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8"));
			try {
				w.setIndent("  ");
				writeValue(w, file);
			} finally {
				w.close();
			}
			if (!tmp.renameTo(f)) {
				tmp.delete();
				throw new IOException("rename to " + f + " failed");
			}
		} catch (IOException e) {
			Slog.w(TAG, "could not save the permission answer: " + e);
		}
	}

	private static Object readValue(JsonReader r) throws IOException {
		JsonToken t = r.peek();
		switch (t) {
			case BEGIN_OBJECT: {
				Map<String, Object> m = new LinkedHashMap<String, Object>();
				r.beginObject();
				while (r.hasNext())
					m.put(r.nextName(), readValue(r));
				r.endObject();
				return m;
			}
			case BEGIN_ARRAY: {
				List<Object> l = new ArrayList<Object>();
				r.beginArray();
				while (r.hasNext())
					l.add(readValue(r));
				r.endArray();
				return l;
			}
			case STRING:
				return r.nextString();
			case NUMBER: {
				String s = r.nextString();
				try {
					return Long.valueOf(s);
				} catch (NumberFormatException e) {
					return Double.valueOf(s);
				}
			}
			case BOOLEAN:
				return Boolean.valueOf(r.nextBoolean());
			default:
				r.nextNull();
				return null;
		}
	}

	@SuppressWarnings("unchecked")
	private static void writeValue(JsonWriter w, Object v) throws IOException {
		if (v instanceof Map) {
			w.beginObject();
			for (Map.Entry<String, Object> e : ((Map<String, Object>)v).entrySet()) {
				w.name(e.getKey());
				writeValue(w, e.getValue());
			}
			w.endObject();
		} else if (v instanceof List) {
			w.beginArray();
			for (Object o : (List<Object>)v)
				writeValue(w, o);
			w.endArray();
		} else if (v instanceof String) {
			w.value((String)v);
		} else if (v instanceof Boolean) {
			w.value(((Boolean)v).booleanValue());
		} else if (v instanceof Long) {
			w.value(((Long)v).longValue());
		} else if (v instanceof Number) {
			w.value((Number)v);
		} else {
			w.nullValue();
		}
	}

	// --- decisions ---

	/** PERMISSION_GRANTED or PERMISSION_DENIED for the current state, never prompts. */
	public static int check(String packageName, String permission) {
		if (permission == null)
			return PackageManager.PERMISSION_DENIED;
		if (permission.endsWith(".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION") || AUTO_GRANTED.contains(permission))
			return PackageManager.PERMISSION_GRANTED;
		Group g = groupOf(permission);
		if (g == null)
			return PackageManager.PERMISSION_DENIED;
		return granted(packageName, g) ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED;
	}

	private static boolean granted(String packageName, Group g) {
		if (g.envSwitch != null && System.getenv(g.envSwitch) != null)
			return true;
		synchronized (sessionGrants) {
			Boolean s = sessionGrants.get(g.id);
			if (s != null)
				return s.booleanValue();
		}
		Map<String, Object> e = grantEntry(readGrantsFile(packageName), g.permissions[0]);
		return e != null && "granted".equals(e.get("state"));
	}

	/** True when the person said "Don't allow" twice, so ATL answers without asking. */
	private static boolean deniedForGood(String packageName, Group g) {
		Map<String, Object> e = grantEntry(readGrantsFile(packageName), g.permissions[0]);
		return e != null && "denied".equals(e.get("state")) && e.get("denials") instanceof Number &&
		    ((Number)e.get("denials")).longValue() >= 2;
	}

	/** Android's rule: true only after the person said "Don't allow" once (not yet for good). */
	public static boolean shouldShowRationale(String packageName, String permission) {
		Group g = groupOf(permission);
		if (g == null || check(packageName, permission) == PackageManager.PERMISSION_GRANTED)
			return false;
		Map<String, Object> e = grantEntry(readGrantsFile(packageName), g.permissions[0]);
		return e != null && "denied".equals(e.get("state")) && e.get("denials") instanceof Number &&
		    ((Number)e.get("denials")).longValue() == 1;
	}

	/** Whether a permission is in effect for the running app; used by the location and audio code. */
	public static boolean isGranted(Context context, String permission) {
		return check(context.getPackageName(), permission) == PackageManager.PERMISSION_GRANTED;
	}

	// --- requestPermissions ---

	private static final class Pending {
		final Activity activity;
		final String[] permissions;
		final int[] results;
		final int requestCode;
		final List<Group> toAsk;

		Pending(Activity activity, String[] permissions, int requestCode, List<Group> toAsk) {
			this.activity = activity;
			this.permissions = permissions;
			this.results = new int[permissions.length];
			this.requestCode = requestCode;
			this.toAsk = toAsk;
		}
	}

	/** Answers asynchronously, like Android: the callback runs on the main thread after this returns. */
	public static void request(final Activity activity, String[] permissions, int requestCode) {
		final String[] perms = permissions == null ? new String[0] : permissions.clone();
		String pkg = activity.getPackageName();
		List<Group> toAsk = new ArrayList<Group>();
		for (String p : perms) {
			Group g = groupOf(p);
			if (g != null && check(pkg, p) != PackageManager.PERMISSION_GRANTED && !deniedForGood(pkg, g) && !toAsk.contains(g))
				toAsk.add(g);
		}
		final Pending pending = new Pending(activity, perms, requestCode, toAsk);
		new Handler(Looper.getMainLooper()).post(new Runnable() {
			@Override
			public void run() {
				askNext(pending);
			}
		});
	}

	private static void askNext(Pending pending) {
		if (pending.toAsk.isEmpty()) {
			deliver(pending);
			return;
		}
		Group g = pending.toAsk.get(0);
		String label = appLabel(pending.activity);
		int id;
		synchronized (pendingPrompts) {
			id = nextPromptId++;
			pendingPrompts.put(Integer.valueOf(id), pending);
		}
		Slog.i(TAG, "asking: " + label + " / " + g.id);
		nativePrompt("Allow " + label + " to " + g.action + "?", label + " is asking for this permission.", id);
	}

	/** Called by the prompt with ALLOW, ONLY_THIS_TIME or DENY (closing the prompt counts as DENY for this run). */
	@Export
	static void onPromptAnswer(int id, int choice, boolean closed) {
		Pending pending;
		synchronized (pendingPrompts) {
			pending = pendingPrompts.remove(Integer.valueOf(id));
		}
		if (pending == null || pending.toAsk.isEmpty())
			return;
		Group g = pending.toAsk.remove(0);
		String pkg = pending.activity.getPackageName();
		Slog.i(TAG, "answer for " + g.id + ": " + choice + (closed ? " (closed)" : ""));
		if (choice == ALLOW) {
			synchronized (sessionGrants) {
				sessionGrants.remove(g.id);
			}
			writeAnswer(pkg, g, true);
		} else if (choice == ONLY_THIS_TIME) {
			synchronized (sessionGrants) {
				sessionGrants.put(g.id, Boolean.TRUE);
			}
		} else if (closed) {
			synchronized (sessionGrants) {
				sessionGrants.put(g.id, Boolean.FALSE);
			}
		} else {
			synchronized (sessionGrants) {
				sessionGrants.remove(g.id);
			}
			writeAnswer(pkg, g, false);
		}
		applyNativeSwitches(pkg);
		askNext(pending);
	}

	private static void deliver(final Pending pending) {
		String pkg = pending.activity.getPackageName();
		for (int i = 0; i < pending.permissions.length; i++)
			pending.results[i] = check(pkg, pending.permissions[i]);
		applyNativeSwitches(pkg);
		new Handler(Looper.getMainLooper()).post(new Runnable() {
			@Override
			public void run() {
				pending.activity.onRequestPermissionsResult(pending.requestCode, pending.permissions, pending.results);
			}
		});
	}

	/**
	 * The audio and location code in C checks the ATL_UGLY_ENABLE_* switches; turn them on
	 * in this process when the person allowed the group, so an answer takes effect at once.
	 */
	public static void applyNativeSwitches(String packageName) {
		for (Group g : GROUPS)
			if (g.envSwitch != null && System.getenv(g.envSwitch) == null && granted(packageName, g))
				nativeEnableSwitch(g.envSwitch);
	}

	private static String appLabel(Context context) {
		try {
			ApplicationInfo info = context.getApplicationInfo();
			if (info.nonLocalizedLabel != null)
				return info.nonLocalizedLabel.toString();
			if (info.labelRes != 0)
				return context.getString(info.labelRes);
		} catch (Exception e) {
			// fall through to the package name
		}
		return context.getPackageName();
	}

	private static native void nativePrompt(String title, String body, int id);
	private static native void nativeEnableSwitch(String name);
}
