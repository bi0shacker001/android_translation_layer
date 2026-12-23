package android.atl;

import android.system.Os;
import android.system.OsConstants;
import android.util.JsonReader;
import android.util.JsonToken;
import android.util.Slog;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;

/**
 * Per-app device settings: `_registry_/<package>.settings.json` under the app's profile
 * base, format in doc/PackageState.md (tracker#1019 piece P12).
 *
 * Read only: the file is written by a settings page through the runtime service, never by
 * ATL. Every key is optional and a missing or invalid value means ATL's default
 * behaviour. The ATL_IS_TELEVISION, ATL_IS_WATCH and ATL_IS_AUTOMOTIVE environment
 * variables, when any is set, override the file's device type for that run.
 *
 * Other parts of ATL call {@link #current()} for the running app (android.os.Build does,
 * while it initialises), or {@link #forPackage} for any installed package.
 */
public final class ATLAppSettings {
	private static final String TAG = "ATLAppSettings";
	private static final long MAX_FILE_SIZE = 64 * 1024;

	// Configuration.UI_MODE_TYPE_* values, written out so this class never loads Configuration.
	private static final int UI_MODE_TYPE_UNDEFINED = 0x00;
	private static final int UI_MODE_TYPE_NORMAL = 0x01;
	private static final int UI_MODE_TYPE_CAR = 0x03;
	private static final int UI_MODE_TYPE_TELEVISION = 0x04;
	private static final int UI_MODE_TYPE_WATCH = 0x06;

	private static ATLAppSettings current;

	/** The package these settings belong to, or null when the running APK is not installed. */
	public final String packageName;
	/** The profile base the settings file was looked up in, or null. */
	public final File profileBase;

	// Raw values from the file; null or 0 when absent or invalid.
	private String deviceType;
	private String model;
	private String manufacturer;
	private Boolean reportWifi;
	private Boolean mouseAsTouch;
	private int density;
	private int resolutionWidth;
	private int resolutionHeight;
	private String resolutionScale;
	private int frameCap;
	private boolean fpsCounter;
	private boolean eco;
	private boolean su;

	private ATLAppSettings(File profileBase, String packageName) {
		this.profileBase = profileBase;
		this.packageName = packageName;
	}

	// --- lookup ---

	/** The settings file of a package in a profile base (the file may not exist). */
	public static File settingsFile(File profileBase, String packageName) {
		return new File(new File(profileBase, "_registry_"), packageName + ".settings.json");
	}

	/** A fresh read of one package's settings. Never null; defaults when there is no file. */
	public static ATLAppSettings forPackage(File profileBase, String packageName) {
		ATLAppSettings s = new ATLAppSettings(profileBase, packageName);
		if (profileBase != null && isValidPackageName(packageName))
			s.read(settingsFile(profileBase, packageName));
		return s;
	}

	/**
	 * The running app's settings, read once per process. The package and profile come from
	 * the APK path, `<profile base>/_installed_apks_/<package>.apk` (doc/Profiles.md); an APK
	 * run from anywhere else is not installed and gets the defaults.
	 */
	public static synchronized ATLAppSettings current() {
		if (current == null) {
			File apk = runningApk();
			File dir = apk != null ? apk.getParentFile() : null;
			String name = apk != null ? apk.getName() : null;
			if (dir != null && "_installed_apks_".equals(dir.getName()) && name.endsWith(".apk")) {
				current = forPackage(dir.getParentFile(), name.substring(0, name.length() - 4));
			} else {
				current = new ATLAppSettings(null, null);
			}
			current.applyToProcess();
		}
		return current;
	}

	private static File runningApk() {
		String cp = System.getProperty("atl.app.class.path");
		if (cp == null || cp.isEmpty())
			return null;
		int index = cp.indexOf(':');
		return new File(index != -1 ? cp.substring(0, index) : cp).getAbsoluteFile();
	}

	/** Android package names: dot-separated parts of letters, digits and underscores. */
	private static boolean isValidPackageName(String name) {
		if (name == null || name.isEmpty() || name.length() > 255 || name.startsWith(".") || name.endsWith(".") || name.contains(".."))
			return false;
		for (int i = 0; i < name.length(); i++) {
			char c = name.charAt(i);
			if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '.'))
				return false;
		}
		return true;
	}

	// --- reading ---

	/** lstat-based, so a data base under a symlinked /home still works. */
	private static boolean isSymlink(File f) {
		try {
			return OsConstants.S_ISLNK(Os.lstat(f.getPath()).st_mode);
		} catch (Exception e) {
			return false; // absent
		}
	}

	private void read(File f) {
		try {
			if (isSymlink(f.getParentFile()) || isSymlink(f) || !f.isFile())
				return;
			if (f.length() > MAX_FILE_SIZE) {
				Slog.w(TAG, "ignoring oversized " + f);
				return;
			}
			JsonReader r = new JsonReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
			try {
				readTop(r);
			} finally {
				r.close();
			}
			Slog.i(TAG, "per-app settings for " + packageName + ": " + describe());
		} catch (Exception e) {
			// An unreadable file counts as empty, like the grants file.
			Slog.w(TAG, "ignoring unreadable " + f + ": " + e);
			clear();
		}
	}

	private void clear() {
		deviceType = model = manufacturer = resolutionScale = null;
		reportWifi = mouseAsTouch = null;
		density = resolutionWidth = resolutionHeight = frameCap = 0;
		fpsCounter = eco = su = false;
	}

	private void readTop(JsonReader r) throws IOException {
		r.beginObject();
		long version = -1;
		while (r.hasNext()) {
			String key = r.nextName();
			switch (key) {
				case "version":
					version = readLong(r, -1);
					break;
				case "device":
					readDevice(r);
					break;
				case "reportWifi":
					reportWifi = readBoolean(r);
					break;
				case "mouseAsTouch":
					mouseAsTouch = readBoolean(r);
					break;
				case "density":
					density = (int)range(readLong(r, 0), 60, 1000);
					break;
				case "resolution":
					readResolution(r);
					break;
				case "frameCap":
					frameCap = (int)range(readLong(r, 0), 1, 1000);
					break;
				case "fpsCounter":
					fpsCounter = Boolean.TRUE.equals(readBoolean(r));
					break;
				case "eco":
					eco = Boolean.TRUE.equals(readBoolean(r));
					break;
				case "su":
					su = Boolean.TRUE.equals(readBoolean(r));
					break;
				default:
					r.skipValue(); // unknown keys are someone else's
			}
		}
		r.endObject();
		if (version != 1)
			throw new IOException("unsupported version " + version);
	}

	private void readDevice(JsonReader r) throws IOException {
		if (r.peek() != JsonToken.BEGIN_OBJECT) {
			r.skipValue();
			return;
		}
		r.beginObject();
		while (r.hasNext()) {
			String key = r.nextName();
			switch (key) {
				case "type": {
					String t = readString(r);
					if ("phone".equals(t) || "tablet".equals(t) || "tv".equals(t) || "watch".equals(t) || "car".equals(t))
						deviceType = t;
					break;
				}
				case "model":
					model = cleanIdentity(readString(r));
					break;
				case "manufacturer":
					manufacturer = cleanIdentity(readString(r));
					break;
				default:
					r.skipValue();
			}
		}
		r.endObject();
	}

	private void readResolution(JsonReader r) throws IOException {
		if (r.peek() != JsonToken.BEGIN_OBJECT) {
			r.skipValue();
			return;
		}
		int w = 0, h = 0;
		String scale = null;
		r.beginObject();
		while (r.hasNext()) {
			String key = r.nextName();
			switch (key) {
				case "width":
					w = (int)range(readLong(r, 0), 1, 16384);
					break;
				case "height":
					h = (int)range(readLong(r, 0), 1, 16384);
					break;
				case "scale": {
					String s = readString(r);
					if ("fit".equals(s) || "fill".equals(s))
						scale = s;
					break;
				}
				default:
					r.skipValue();
			}
		}
		r.endObject();
		if (w > 0 && h > 0) { // a resolution needs both sides
			resolutionWidth = w;
			resolutionHeight = h;
			resolutionScale = scale;
		}
	}

	private static String readString(JsonReader r) throws IOException {
		if (r.peek() != JsonToken.STRING) {
			r.skipValue();
			return null;
		}
		return r.nextString();
	}

	private static Boolean readBoolean(JsonReader r) throws IOException {
		if (r.peek() != JsonToken.BOOLEAN) {
			r.skipValue();
			return null;
		}
		return Boolean.valueOf(r.nextBoolean());
	}

	private static long readLong(JsonReader r, long def) throws IOException {
		if (r.peek() != JsonToken.NUMBER) {
			r.skipValue();
			return def;
		}
		String s = r.nextString();
		try {
			return Long.parseLong(s);
		} catch (NumberFormatException e) {
			return def; // fractions and huge numbers are not valid here
		}
	}

	/** 0 when outside [min, max]; 0 already means "not set" for every number. */
	private static long range(long v, long min, long max) {
		return (v >= min && v <= max) ? v : 0;
	}

	/**
	 * Model and manufacturer strings end up in Build.FINGERPRINT, user agents and logs, so
	 * only short printable text is taken.
	 */
	private static String cleanIdentity(String s) {
		if (s == null)
			return null;
		s = s.trim();
		if (s.isEmpty() || s.length() > 64)
			return null;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c < 0x20 || c == 0x7f || c == '/')
				return null;
		}
		return s;
	}

	// --- device identity ---

	private static boolean env(String name) {
		return System.getenv(name) != null;
	}

	private static boolean anyDeviceEnv() {
		return env("ATL_IS_TELEVISION") || env("ATL_IS_WATCH") || env("ATL_IS_AUTOMOTIVE");
	}

	/** `device.type` from the file (`phone`, `tablet`, `tv`, `watch`, `car`), or null. */
	public String deviceType() {
		return deviceType;
	}

	public boolean isTelevision() {
		return anyDeviceEnv() ? env("ATL_IS_TELEVISION") : "tv".equals(deviceType);
	}

	public boolean isWatch() {
		return anyDeviceEnv() ? env("ATL_IS_WATCH") : "watch".equals(deviceType);
	}

	public boolean isAutomotive() {
		return anyDeviceEnv() ? env("ATL_IS_AUTOMOTIVE") : "car".equals(deviceType);
	}

	public boolean isTablet() {
		return !anyDeviceEnv() && "tablet".equals(deviceType);
	}

	/**
	 * The Configuration.uiMode type bits for the device type, or 0 (UI_MODE_TYPE_UNDEFINED)
	 * when neither the file nor the environment sets one, so callers keep today's value.
	 */
	public int uiModeType() {
		if (isAutomotive())
			return UI_MODE_TYPE_CAR;
		if (isTelevision())
			return UI_MODE_TYPE_TELEVISION;
		if (isWatch())
			return UI_MODE_TYPE_WATCH;
		if ("phone".equals(deviceType) || "tablet".equals(deviceType))
			return UI_MODE_TYPE_NORMAL;
		return UI_MODE_TYPE_UNDEFINED;
	}

	/** Build.MODEL: the file's `device.model`, else the given default. */
	public String model(String def) {
		return model != null ? model : def;
	}

	/** Build.MANUFACTURER: the file's `device.manufacturer`, else the given default. */
	public String manufacturer(String def) {
		return manufacturer != null ? manufacturer : def;
	}

	/** Build.DEVICE and Build.PRODUCT: the model lower-cased, spaces as `_`, else the default. */
	public String deviceName(String def) {
		return model != null ? model.toLowerCase(java.util.Locale.ROOT).replace(' ', '_') : def;
	}

	// --- network, input, display ---

	/** True unless the file says false; ATL reports every network as Wi-Fi today. */
	public boolean reportWifi() {
		return reportWifi == null || reportWifi.booleanValue();
	}

	/** True unless the file says false; ATL delivers mouse buttons as touch today. */
	public boolean mouseAsTouch() {
		return mouseAsTouch == null || mouseAsTouch.booleanValue();
	}

	/** Dots per inch for DisplayMetrics, or 0 for the display's own. */
	public int density() {
		return density;
	}

	/** Fixed app resolution, or 0 when not set (width and height are set together). */
	public int resolutionWidth() {
		return resolutionWidth;
	}

	public int resolutionHeight() {
		return resolutionHeight;
	}

	/** `fit` (letterbox, the default) or `fill` (crop); meaningful only with a resolution. */
	public String resolutionScale() {
		return resolutionScale != null ? resolutionScale : "fit";
	}

	/** Highest frames per second, or 0 for the display's rate. */
	public int frameCap() {
		return frameCap;
	}

	public boolean fpsCounter() {
		return fpsCounter;
	}

	public boolean eco() {
		return eco;
	}

	/** Whether the app may use the profile-scoped su shim (tracker#1019 section 4.10). */
	public boolean su() {
		return su;
	}

	private String describe() {
		return "device=" + deviceType + " model=" + model + " manufacturer=" + manufacturer +
		    " density=" + density + " resolution=" + resolutionWidth + "x" + resolutionHeight +
		    " frameCap=" + frameCap + " su=" + su;
	}

	// --- su shim ---

	/** The su shim's folder next to api-impl.jar (installed, or the build directory), or null. */
	static File suShimDir() {
		File jarDir = ATLPaths.api_impl_jar.getParentFile();
		File[] candidates = { new File(jarDir, "su-shim"), new File(jarDir, "onii/su-shim") };
		for (File d : candidates)
			if (new File(d, "su").canExecute())
				return d;
		return null;
	}

	/** The profile id for the profile base, as doc/Profiles.md lays them out. */
	private String profileId() {
		if (profileBase == null)
			return null;
		File parent = profileBase.getParentFile();
		if (parent != null && "profiles".equals(parent.getName()))
			return profileBase.getName();
		return "personal";
	}

	/**
	 * Process-wide effects, once, before the app can start child processes: with `su`
	 * allowed, the shim's folder goes first on PATH so `su` finds it. Nothing changes
	 * otherwise.
	 */
	private void applyToProcess() {
		if (!su)
			return;
		File dir = suShimDir();
		if (dir == null) {
			Slog.w(TAG, packageName + ": su allowed, but the su shim is not installed");
			return;
		}
		try {
			String path = System.getenv("PATH");
			Os.setenv("PATH", dir.getPath() + (path == null || path.isEmpty() ? "" : ":" + path), true);
			Os.setenv("ATL_SU_ALLOWED", "1", true);
			Os.setenv("ATL_SU_PACKAGE", packageName, true);
			Os.setenv("ATL_SU_PROFILE", profileId(), true);
			Slog.i(TAG, packageName + ": su shim enabled from " + dir);
		} catch (Exception e) {
			Slog.w(TAG, "could not enable the su shim: " + e);
		}
	}
}
