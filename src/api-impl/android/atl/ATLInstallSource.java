package android.atl;

import android.util.JsonReader;
import android.util.JsonToken;
import android.util.Slog;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.regex.Pattern;

/**
 * Read-only view of this profile's package registry for installs (doc/PackageState.md,
 * {@code _registry_/<package>.json}). The runtime service is the only writer; nothing here
 * writes, and nothing is read from outside this profile's own base directory.
 */
public final class ATLInstallSource {
	private static final String TAG = "ATLInstallSource";
	private static final Pattern PACKAGE = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");

	private ATLInstallSource() {}

	public static boolean validPackage(String name) {
		return name != null && name.length() <= 247 && PACKAGE.matcher(name).matches();
	}

	/**
	 * The package that installed {@code packageName} in this profile, from the registry's
	 * {@code source} ("app:&lt;package&gt;"), or null: not installed here, no record, or an install from a
	 * file, a link or a catalog, which Android calls an unknown installer.
	 */
	public static String installerOf(String packageName) {
		String source = recordString(packageName, "source");
		if (source == null || !source.startsWith("app:"))
			return null;
		String installer = source.substring(4);
		return validPackage(installer) ? installer : null;
	}

	/** A string field of the registry record of an app installed in this profile, or null. */
	public static String recordString(String packageName, String key) {
		if (!validPackage(packageName))
			return null;
		File apk = new File(ATLPaths.installed_apks_dir, packageName + ".apk");
		File file = new File(new File(ATLPaths.app_data_dir_base, "_registry_"), packageName + ".json");
		if (Files.isSymbolicLink(apk.toPath()) || !apk.isFile() || Files.isSymbolicLink(file.getParentFile().toPath()) ||
		    Files.isSymbolicLink(file.toPath()) || !file.isFile())
			return null;
		String found = null;
		String recordName = null;
		try (JsonReader r = new JsonReader(new InputStreamReader(new FileInputStream(file), "UTF-8"))) {
			r.beginObject();
			while (r.hasNext()) {
				String name = r.nextName();
				if (r.peek() != JsonToken.STRING) {
					r.skipValue();
				} else if (name.equals("packageName")) {
					recordName = r.nextString();
				} else if (name.equals(key)) {
					found = r.nextString();
				} else {
					r.skipValue();
				}
			}
			r.endObject();
		} catch (IOException | RuntimeException e) {
			Slog.w(TAG, "unreadable package record " + file + ": " + e);
			return null;
		}
		// A file counts only when it names this package (not another package's .settings.json).
		return packageName.equals(recordName) ? found : null;
	}

	/** The installed APK of {@code packageName} in this profile, or null. */
	public static File installedApk(String packageName) {
		if (!validPackage(packageName))
			return null;
		File apk = new File(ATLPaths.installed_apks_dir, packageName + ".apk");
		return !Files.isSymbolicLink(apk.toPath()) && apk.isFile() ? apk : null;
	}

	/** Lower-case hex SHA-256 of a file's bytes. */
	public static String sha256(File file) throws IOException {
		try (InputStream in = new FileInputStream(file)) {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] buffer = new byte[1 << 16];
			int n;
			while ((n = in.read(buffer)) > 0)
				digest.update(buffer, 0, n);
			StringBuilder hex = new StringBuilder();
			for (byte b : digest.digest())
				hex.append(String.format("%02x", b & 0xff));
			return hex.toString();
		} catch (java.security.NoSuchAlgorithmException e) {
			throw new IOException(e);
		}
	}
}
