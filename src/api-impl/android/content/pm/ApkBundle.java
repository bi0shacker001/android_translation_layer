package android.content.pm;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * App bundles: one app shipped as several APKs, as XAPK, APKM or APKS files (a zip of
 * a base APK, split APKs and, for XAPK, OBB files). Specification: doc/PackageState.md,
 * "App bundles". Tracked in mytop-project/tracker#1019 (P15).
 *
 * Called by the CLI in a framework-only VM; never runs APK code.
 */
public final class ApkBundle {
	private ApkBundle() {}

	private static final long MAX_ENTRIES = 512;

	/** What a bundle unpacked to. The base APK comes first in {@link #apks}. */
	static final class Unpacked {
		String kind;
		final List<File> apks = new ArrayList<>();
		final List<File> obbs = new ArrayList<>();
		final List<String> obbNames = new ArrayList<>();
		final List<String> dropped = new ArrayList<>();
	}

	/** A zip with no AndroidManifest.xml at its root and at least one APK inside. */
	static boolean isBundle(File file) {
		try (ZipFile zip = new ZipFile(file)) {
			if (zip.getEntry("AndroidManifest.xml") != null)
				return false;
			Enumeration<? extends ZipEntry> entries = zip.entries();
			while (entries.hasMoreElements()) {
				ZipEntry entry = entries.nextElement();
				if (!entry.isDirectory() && entry.getName().toLowerCase().endsWith(".apk"))
					return true;
			}
		} catch (IOException e) {
			// not a zip
		}
		return false;
	}

	private static String baseName(String entryName) {
		String name = entryName.substring(entryName.lastIndexOf('/') + 1);
		if (name.isEmpty() || name.equals(".") || name.equals("..") || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0)
			return null;
		return name;
	}

	private static void copy(ZipFile zip, ZipEntry entry, File target) throws IOException {
		try (InputStream in = zip.getInputStream(entry); OutputStream out = new FileOutputStream(target)) {
			byte[] buffer = new byte[65536];
			int n;
			while ((n = in.read(buffer)) > 0)
				out.write(buffer, 0, n);
		}
	}

	private static boolean hasDex(File apk) throws IOException {
		try (ZipFile zip = new ZipFile(apk)) {
			return zip.getEntry("classes.dex") != null;
		}
	}

	private static List<String> signersOf(PackageInfo info) throws IOException {
		try {
			return ApkInspector.signers(info);
		} catch (IOException e) {
			throw e;
		} catch (Exception e) {
			throw new IOException(e);
		}
	}

	private static boolean isBaseName(String name) {
		String lower = name.toLowerCase();
		return lower.equals("base.apk") || lower.equals("base-master.apk");
	}

	/**
	 * Unpack a bundle into dest (which must exist and be empty). Splits whose native code
	 * is only for other CPUs are left out. withObb false lists OBB files without writing them.
	 */
	static Unpacked unpack(File bundle, File dest, boolean withObb) throws IOException {
		Unpacked result = new Unpacked();
		String lower = bundle.getName().toLowerCase();
		result.kind = lower.endsWith(".xapk") ? "xapk" : lower.endsWith(".apkm") ? "apkm" : lower.endsWith(".apks") ? "apks" : "bundle";
		File apkDir = new File(dest, "apk");
		File obbDir = new File(dest, "obb");
		if (!apkDir.mkdir() || (withObb && !obbDir.mkdir()))
			throw new IOException("Cannot write to " + dest);

		List<File> extracted = new ArrayList<>();
		try (ZipFile zip = new ZipFile(bundle)) {
			int count = 0;
			Enumeration<? extends ZipEntry> entries = zip.entries();
			while (entries.hasMoreElements()) {
				ZipEntry entry = entries.nextElement();
				if (entry.isDirectory())
					continue;
				if (++count > MAX_ENTRIES)
					throw new IOException("Too many files in " + bundle.getName());
				String name = baseName(entry.getName());
				if (name == null)
					continue;
				String l = name.toLowerCase();
				if (l.endsWith(".apk")) {
					File target = new File(apkDir, name);
					if (target.exists())
						throw new IOException("Two APKs named " + name + " in " + bundle.getName());
					copy(zip, entry, target);
					extracted.add(target);
				} else if (l.endsWith(".obb")) {
					result.obbNames.add(name);
					if (withObb) {
						File target = new File(obbDir, name);
						if (target.exists())
							throw new IOException("Two OBB files named " + name + " in " + bundle.getName());
						copy(zip, entry, target);
						result.obbs.add(target);
					}
				}
			}
		}
		if (extracted.isEmpty())
			throw new IOException("No APK in " + bundle.getName());
		Collections.sort(extracted);

		// The base APK: by its usual name, else the only APK with code.
		File base = null;
		for (File apk : extracted)
			if (isBaseName(apk.getName()))
				base = apk;
		if (base == null) {
			for (File apk : extracted) {
				if (!hasDex(apk))
					continue;
				if (base != null)
					throw new IOException("Cannot tell which APK is the base in " + bundle.getName());
				base = apk;
			}
		}
		if (base == null)
			throw new IOException("No base APK in " + bundle.getName());

		PackageInfo baseInfo = PackageManager.readArchive(base.getPath(), PackageManager.GET_SIGNATURES);
		if (baseInfo == null)
			throw new IOException("The base APK in " + bundle.getName() + " is not an Android app (it may be encrypted)");
		List<String> baseSigners = signersOf(baseInfo);
		String abi = ApkInspector.nativeAbi();

		result.apks.add(base);
		for (File apk : extracted) {
			if (apk.equals(base))
				continue;
			PackageInfo info = PackageManager.readArchive(apk.getPath(), PackageManager.GET_SIGNATURES);
			if (info == null)
				throw new IOException(apk.getName() + " in " + bundle.getName() + " is not an Android app (it may be encrypted)");
			if (!baseInfo.packageName.equals(info.packageName))
				throw new IOException(apk.getName() + " belongs to " + info.packageName + ", not " + baseInfo.packageName);
			if (baseSigners.isEmpty() || !baseSigners.equals(signersOf(info)))
				throw new IOException(apk.getName() + " is not signed by the same key as the base APK");
			List<String> abis;
			try (ZipFile zip = new ZipFile(apk)) {
				abis = ApkInspector.abis(zip);
			}
			if (!abis.isEmpty() && (abi == null || !abis.contains(abi)) && !hasDex(apk)) {
				result.dropped.add(apk.getName());
				if (!apk.delete())
					throw new IOException("Cannot remove " + apk);
				continue;
			}
			result.apks.add(apk);
		}
		return result;
	}

	// Called by the CLI (--unpack-bundle). One line per file: "base PATH", "split PATH", "obb PATH".
	static byte[] unpackCommand(String path, String destination) throws Exception {
		File dest = new File(destination);
		String[] existing = dest.list();
		if (!dest.isDirectory() || existing == null || existing.length != 0)
			throw new IOException("Not an empty directory: " + destination);
		Unpacked unpacked = unpack(new File(path), dest, true);
		StringBuilder out = new StringBuilder();
		for (int i = 0; i < unpacked.apks.size(); i++)
			out.append(i == 0 ? "base " : "split ").append(unpacked.apks.get(i).getAbsolutePath()).append('\n');
		for (File obb : unpacked.obbs)
			out.append("obb ").append(obb.getAbsolutePath()).append('\n');
		for (String name : unpacked.dropped)
			out.append("dropped ").append(name).append('\n');
		if (out.length() > 0)
			out.setLength(out.length() - 1); // the CLI adds the last newline
		return out.toString().getBytes("UTF-8");
	}
}
