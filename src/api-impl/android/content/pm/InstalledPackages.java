package android.content.pm;

import android.atl.ATLPaths;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.util.DisplayMetrics;
import android.util.JsonWriter;
import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipFile;

final class InstalledPackages {
	private InstalledPackages() {}

	// Query the same profile inventory as getInstalledPackages without loading
	// another app's code. Read through on each query so an update is visible.
	static PackageInfo find(String name, int flags) {
		if (android.atl.ATLInstallSource.installedApk(name) == null)
			return null;
		try {
			List<PackageInfo> matches = list(flags, name);
			return matches.isEmpty() ? null : matches.get(0);
		} catch (IOException e) {
			throw new IllegalStateException("Cannot read installed package " + name, e);
		}
	}

	static List<PackageInfo> list(int flags, String target) throws IOException {
		List<PackageInfo> result = new ArrayList<>();
		File dir = ATLPaths.installed_apks_dir;
		if (Files.isSymbolicLink(dir.getParentFile().toPath()) || Files.isSymbolicLink(dir.toPath()))
			throw new IOException("Refusing redirected install directory");
		if (Files.notExists(dir.toPath()))
			return result;
		File[] files = dir.listFiles();
		if (files == null)
			throw new IOException("Cannot read " + dir);
		Arrays.sort(files);
		for (File file : files) {
			String name = file.getName();
			if (!name.endsWith(".apk") || (target != null && !name.equals(target + ".apk")))
				continue;
			if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
				continue;
			try {
				PackageInfo info = PackageManager.readArchive(file.getPath(), flags);
				if (info != null && name.equals(info.packageName + ".apk")) {
					info.applicationInfo.sourceDir = file.getAbsolutePath();
					info.applicationInfo.publicSourceDir = file.getAbsolutePath();
					info.applicationInfo.dataDir = new File(ATLPaths.app_data_dir_base, info.packageName + "_").getAbsolutePath();
					result.add(info);
				} else
					System.err.println("Invalid or mismatched installed APK: " + file);
			} catch (RuntimeException e) {
				System.err.println("Cannot parse " + file + ": " + e);
			}
		}
		return result;
	}

	private static String label(PackageInfo info) {
		ApplicationInfo app = info.applicationInfo;
		if (app.nonLocalizedLabel != null)
			return app.nonLocalizedLabel.toString();
		if (app.labelRes != 0) {
			AssetManager assets = new AssetManager();
			try {
				assets.addAssetPath(new File(ATLPaths.installed_apks_dir, info.packageName + ".apk").getPath());
				DisplayMetrics metrics = new DisplayMetrics();
				metrics.setToDefaults();
				return new Resources(assets, metrics, null).getString(app.labelRes);
			} catch (Resources.NotFoundException ignored) {
				// Use the package name when a localized label is unavailable.
			} finally {
				assets.close();
			}
		}
		return info.packageName;
	}

	// Called by the CLI without loading an application or running APK code.
	static byte[] query(String target) throws IOException {
		List<PackageInfo> packages = list(0, target);
		// For a single package, answer with its label so the CLI can name it.
		if (target != null)
			return packages.isEmpty() ? null : label(packages.get(0)).getBytes("UTF-8");
		StringWriter out = new StringWriter();
		try (JsonWriter json = new JsonWriter(out)) {
			json.beginArray();
			for (PackageInfo info : packages) {
				json.beginObject();
				json.name("packageName").value(info.packageName);
				json.name("label").value(label(info));
				json.name("versionName").value(info.versionName);
				json.name("versionCode").value(info.versionCode);
				// Native-code folders, and whether any of them runs here (doc/PackageState.md).
				List<String> abis;
				try (ZipFile zip = new ZipFile(new File(ATLPaths.installed_apks_dir, info.packageName + ".apk"))) {
					abis = ApkInspector.abis(zip);
				}
				String abi = ApkInspector.nativeAbi();
				json.name("abis").beginArray();
				for (String a : abis)
					json.value(a);
				json.endArray();
				json.name("runsHere").value(abis.isEmpty() || (abi != null && abis.contains(abi)));
				json.endObject();
			}
			json.endArray();
		}
		return out.toString().getBytes("UTF-8");
	}
}
