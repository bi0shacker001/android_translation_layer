package android.content.pm;

import android.atl.ATLPaths;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.util.JsonWriter;
import android.util.TypedValue;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Describes an APK file for the Android apps manager (tracker #1011, screen B) without
 * running any of its code: what it is, whether it can run here, who signed it, and how
 * it compares with an installed copy. Called by the CLI ({@code --inspect FILE}).
 * The output format is specified in doc/PackageState.md.
 */
final class ApkInspector {
	private ApkInspector() {}

	private static final String[] PLAY_CLIENTS = {
		"Lcom/google/android/play/core/integrity/",
		"Lcom/google/android/gms/safetynet/",
	};
	private static final long MAX_ICON_BYTES = 2 * 1024 * 1024;

	/** The ABI name of this machine, as Android names it, or null when ATL runs no native code here. */
	static String nativeAbi() {
		String arch = System.getProperty("os.arch");
		if ("x86_64".equals(arch))
			return "x86_64";
		if ("aarch64".equals(arch))
			return "arm64-v8a";
		return null;
	}

	static String label(PackageInfo info, String path) {
		ApplicationInfo app = info.applicationInfo;
		if (app.nonLocalizedLabel != null)
			return app.nonLocalizedLabel.toString();
		if (app.labelRes != 0) {
			AssetManager assets = new AssetManager();
			try {
				assets.addAssetPath(path);
				DisplayMetrics metrics = new DisplayMetrics();
				metrics.setToDefaults();
				return new Resources(assets, metrics, null).getString(app.labelRes);
			} catch (RuntimeException ignored) {
				// Use the package name when a localized label is unavailable.
			} finally {
				assets.close();
			}
		}
		return info.packageName;
	}

	/** Raster icon file inside the APK (PNG, WebP or JPEG) for the densest screen, or null. */
	private static String iconEntry(PackageInfo info, String path) {
		int icon = info.applicationInfo.icon;
		if (icon == 0)
			return null;
		AssetManager assets = new AssetManager();
		try {
			assets.addAssetPath(path);
			DisplayMetrics metrics = new DisplayMetrics();
			metrics.setToDefaults();
			metrics.densityDpi = DisplayMetrics.DENSITY_XXXHIGH;
			metrics.density = metrics.densityDpi / (float)DisplayMetrics.DENSITY_DEFAULT;
			TypedValue value = new TypedValue();
			new Resources(assets, metrics, null).getValue(icon, value, true);
			if (value.string == null)
				return null;
			String file = value.string.toString();
			String lower = file.toLowerCase();
			if (lower.endsWith(".png") || lower.endsWith(".webp") || lower.endsWith(".jpg"))
				return file;
		} catch (RuntimeException ignored) {
			// adaptive and vector icons are drawn by ATL at install time
		} finally {
			assets.close();
		}
		return null;
	}

	private static byte[] read(InputStream in, long limit) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		byte[] buffer = new byte[65536];
		int n;
		while ((n = in.read(buffer)) > 0) {
			out.write(buffer, 0, n);
			if (out.size() > limit)
				return null;
		}
		return out.toByteArray();
	}

	/** Whether any dex file names a Play Integrity or SafetyNet client class. */
	private static boolean hasPlayIntegrityClient(ZipFile zip) throws IOException {
		byte[][] needles = new byte[PLAY_CLIENTS.length][];
		int longest = 0;
		for (int i = 0; i < needles.length; i++) {
			needles[i] = PLAY_CLIENTS[i].getBytes("UTF-8");
			longest = Math.max(longest, needles[i].length);
		}
		Enumeration<? extends ZipEntry> entries = zip.entries();
		while (entries.hasMoreElements()) {
			ZipEntry entry = entries.nextElement();
			String name = entry.getName();
			if (!name.startsWith("classes") || !name.endsWith(".dex") || name.indexOf('/') >= 0)
				continue;
			try (InputStream in = zip.getInputStream(entry)) {
				byte[] window = new byte[65536 + longest];
				int kept = 0, n;
				while ((n = in.read(window, kept, window.length - kept)) > 0) {
					int end = kept + n;
					for (byte[] needle : needles)
						if (indexOf(window, end, needle))
							return true;
					kept = Math.min(longest - 1, end);
					System.arraycopy(window, end - kept, window, 0, kept);
				}
			}
		}
		return false;
	}

	private static boolean indexOf(byte[] data, int end, byte[] needle) {
		outer:
		for (int i = 0; i + needle.length <= end; i++) {
			for (int j = 0; j < needle.length; j++)
				if (data[i + j] != needle[j])
					continue outer;
			return true;
		}
		return false;
	}

	static List<String> signers(PackageInfo info) throws Exception {
		TreeSet<String> result = new TreeSet<>();
		if (info.signatures != null) {
			for (Signature signature : info.signatures) {
				byte[] digest = MessageDigest.getInstance("SHA-256").digest(signature.toByteArray());
				StringBuilder hex = new StringBuilder();
				for (byte b : digest)
					hex.append(String.format("%02x", b & 0xff));
				result.add(hex.toString());
			}
		}
		return new ArrayList<>(result);
	}

	static List<String> abis(ZipFile zip) {
		TreeSet<String> result = new TreeSet<>();
		Enumeration<? extends ZipEntry> entries = zip.entries();
		while (entries.hasMoreElements()) {
			String name = entries.nextElement().getName();
			if (!name.startsWith("lib/") || !name.endsWith(".so"))
				continue;
			int slash = name.indexOf('/', 4);
			if (slash > 4)
				result.add(name.substring(4, slash));
		}
		return new ArrayList<>(result);
	}

	// Called by the CLI without loading an application or running APK code.
	static byte[] manifestId(String path) throws Exception {
		PackageInfo info = PackageManager.readArchive(path, 0);
		if (info == null || info.packageName == null)
			throw new IOException("No package in " + path);
		return info.packageName.getBytes("UTF-8");
	}

	static byte[] inspect(String path) throws Exception {
		File file = new File(path);
		if (!file.isFile())
			throw new IOException("Not a file: " + path);
		if (!ApkBundle.isBundle(file))
			return inspect(path, file, null);
		// An app bundle (doc/PackageState.md, "App bundles"): describe its base APK, with the
		// native code of the splits that would be installed. OBB files are listed, not unpacked.
		File tmp = File.createTempFile("atl-inspect-", "");
		if (!tmp.delete() || !tmp.mkdir())
			throw new IOException("Cannot make a temporary directory");
		try {
			ApkBundle.Unpacked bundle = ApkBundle.unpack(file, tmp, false);
			return inspect(bundle.apks.get(0).getPath(), file, bundle);
		} finally {
			deleteTree(tmp);
		}
	}

	private static void deleteTree(File file) {
		File[] children = file.listFiles();
		if (children != null)
			for (File child : children)
				deleteTree(child);
		file.delete();
	}

	private static byte[] inspect(String path, File file, ApkBundle.Unpacked bundle) throws Exception {
		PackageInfo info = PackageManager.readArchive(path, PackageManager.GET_SIGNATURES | PackageManager.GET_PERMISSIONS);
		if (info == null)
			throw new IOException("Not an Android app: " + path);

		List<String> abis, signers = signers(info);
		boolean playIntegrity;
		String iconType = null, icon = null;
		try (ZipFile zip = new ZipFile(path)) {
			abis = abis(zip);
			playIntegrity = hasPlayIntegrityClient(zip);
			if (bundle != null) {
				TreeSet<String> all = new TreeSet<>(abis);
				for (int i = 1; i < bundle.apks.size(); i++)
					try (ZipFile split = new ZipFile(bundle.apks.get(i))) {
						all.addAll(abis(split));
						playIntegrity |= hasPlayIntegrityClient(split);
					}
				abis = new ArrayList<>(all);
			}
			String entryName = iconEntry(info, path);
			ZipEntry entry = entryName != null ? zip.getEntry(entryName) : null;
			if (entry != null) {
				try (InputStream in = zip.getInputStream(entry)) {
					byte[] bytes = read(in, MAX_ICON_BYTES);
					if (bytes != null) {
						String lower = entryName.toLowerCase();
						iconType = lower.endsWith(".png") ? "png" : lower.endsWith(".webp") ? "webp" : "jpeg";
						icon = Base64.encodeToString(bytes, Base64.NO_WRAP);
					}
				}
			}
		}
		String abi = nativeAbi();
		String cannotRun = null;
		if (!abis.isEmpty() && (abi == null || !abis.contains(abi)))
			cannotRun = "It only contains code for " + android.text.TextUtils.join(", ", abis) + ".";

		// Compare with an installed copy of the same package.
		PackageInfo installed = null;
		File installedApk = new File(ATLPaths.installed_apks_dir, info.packageName + ".apk");
		if (installedApk.isFile() && !installedApk.getCanonicalFile().equals(file.getCanonicalFile()))
			installed = PackageManager.readArchive(installedApk.getPath(), PackageManager.GET_SIGNATURES);
		else if (installedApk.isFile())
			installed = info;
		String verdict;
		List<String> installedSigners = installed != null ? signers(installed) : null;
		if (cannotRun != null)
			verdict = "cannot-run";
		else if (installed == null)
			verdict = "install";
		else if (signers.isEmpty() || !signers.equals(installedSigners))
			verdict = "signer-mismatch";
		else if (info.versionCode < installed.versionCode)
			verdict = "downgrade";
		else if (info.versionCode == installed.versionCode)
			verdict = "reinstall";
		else
			verdict = "update";

		StringWriter out = new StringWriter();
		try (JsonWriter json = new JsonWriter(out)) {
			json.beginObject();
			json.name("version").value(1);
			json.name("path").value(file.getAbsolutePath());
			json.name("packageName").value(info.packageName);
			json.name("label").value(label(info, path));
			json.name("versionName").value(info.versionName);
			json.name("versionCode").value(info.versionCode);
			json.name("minSdk").value(android.atl.EarlyPackageParser.parseMinSdkInt(new File(path), 1));
			json.name("targetSdk").value(info.applicationInfo.targetSdkVersion);
			json.name("size").value(file.length());
			json.name("permissions").beginArray();
			if (info.requestedPermissions != null)
				for (String permission : info.requestedPermissions)
					json.value(permission);
			json.endArray();
			json.name("abis").beginArray();
			for (String a : abis)
				json.value(a);
			json.endArray();
			json.name("nativeAbi").value(abi);
			json.name("cannotRun").value(cannotRun);
			json.name("signers").beginArray();
			for (String s : signers)
				json.value(s);
			json.endArray();
			json.name("playIntegrity").value(playIntegrity);
			if (icon != null) {
				json.name("iconType").value(iconType);
				json.name("icon").value(icon);
			}
			if (installed != null) {
				json.name("installed").beginObject();
				json.name("versionName").value(installed.versionName);
				json.name("versionCode").value(installed.versionCode);
				json.name("signers").beginArray();
				for (String s : installedSigners)
					json.value(s);
				json.endArray();
				json.endObject();
			}
			if (bundle == null) {
				// One APK on its own: a split, or a base that needs splits, is not installable alone
				// (the runtime service refuses both; doc/PackageState.md, "App bundles").
				ApkBundle.SplitFacts facts = ApkBundle.splitFacts(file);
				if (facts.split != null)
					json.name("split").value(facts.split);
				if (facts.splitRequired || !facts.requiredTypes.isEmpty())
					json.name("needsSplits").value(true);
			}
			if (bundle != null) {
				json.name("bundle").beginObject();
				json.name("kind").value(bundle.kind);
				json.name("base").value(bundle.apks.get(0).getName());
				json.name("consistentVersions").value(bundle.consistentVersions);
				json.name("splits").beginArray();
				for (int i = 1; i < bundle.apks.size(); i++)
					json.value(bundle.apks.get(i).getName());
				json.endArray();
				json.name("dropped").beginArray();
				for (String name : bundle.dropped)
					json.value(name);
				json.endArray();
				json.name("obb").beginArray();
				for (String name : bundle.obbNames)
					json.value(name);
				json.endArray();
				json.endObject();
			}
			json.name("verdict").value(verdict);
			json.endObject();
		}
		return out.toString().getBytes("UTF-8");
	}
}
