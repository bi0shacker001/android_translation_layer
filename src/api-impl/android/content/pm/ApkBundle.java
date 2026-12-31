package android.content.pm;

import android.content.res.AssetManager;
import android.content.res.XmlResourceParser;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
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
		boolean consistentVersions = true;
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

	private static final int IS_SPLIT_REQUIRED = 0x01010591; // android.R.attr.isSplitRequired

	/**
	 * What an APK's manifest says about splits, as Android's installer reads it: the
	 * {@code split} attribute of {@code <manifest>} (absent on the base APK),
	 * {@code android:splitTypes} and {@code android:requiredSplitTypes} on {@code <manifest>},
	 * and {@code android:isSplitRequired} on {@code <application>}.
	 */
	static final class SplitFacts {
		String split;
		boolean splitRequired;
		final Set<String> types = new HashSet<>();
		final Set<String> requiredTypes = new HashSet<>();
	}

	private static void addTypes(Set<String> into, String list) {
		if (list == null)
			return;
		for (String type : list.split(",")) {
			type = type.trim();
			if (!type.isEmpty())
				into.add(type);
		}
	}

	static SplitFacts splitFacts(File apk) throws IOException {
		SplitFacts facts = new SplitFacts();
		AssetManager assets = new AssetManager();
		XmlResourceParser parser = null;
		try {
			assets.addAssetPath(apk.getPath());
			parser = assets.openXmlResourceParser(1, "AndroidManifest.xml");
			int type;
			while ((type = parser.next()) != XmlResourceParser.END_DOCUMENT) {
				if (type != XmlResourceParser.START_TAG)
					continue;
				// Attributes are told apart by name (and android:isSplitRequired also by its
				// resource id): ATL's XML parser has no namespace lookup, and the framework has
				// no android:split, so the bare name is unambiguous.
				if (parser.getDepth() == 1 && "manifest".equals(parser.getName())) {
					for (int i = 0; i < parser.getAttributeCount(); i++) {
						String name = parser.getAttributeName(i);
						if ("split".equals(name))
							facts.split = parser.getAttributeValue(i);
						else if ("splitTypes".equals(name))
							addTypes(facts.types, parser.getAttributeValue(i));
						else if ("requiredSplitTypes".equals(name))
							addTypes(facts.requiredTypes, parser.getAttributeValue(i));
					}
				} else if (parser.getDepth() == 2 && "application".equals(parser.getName())) {
					for (int i = 0; i < parser.getAttributeCount(); i++)
						if (parser.getAttributeNameResource(i) == IS_SPLIT_REQUIRED || "isSplitRequired".equals(parser.getAttributeName(i)))
							facts.splitRequired = parser.getAttributeBooleanValue(i, false);
					break;
				}
			}
		} catch (Exception | LinkageError e) {
			throw new IOException("Cannot read the manifest of " + apk.getName() + " (it may be encrypted)");
		} finally {
			if (parser != null)
				parser.close();
			assets.close();
		}
		if (facts.split != null && facts.split.isEmpty())
			facts.split = null;
		return facts;
	}

	/**
	 * Unpack a bundle into dest (which must exist and be empty). Splits whose native code
	 * is only for other CPUs are left out. withObb false lists OBB files without writing them.
	 */
	static Unpacked unpack(File bundle, File dest, boolean withObb) throws Exception {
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

		// The base APK is the one whose manifest names no split, as on Android; there must be
		// exactly one, and every split needs its own name. (File names prove nothing: a store's
		// "base.apk" can be a split, and a second full APK must not ride along as a "split".)
		File base = null;
		Set<String> splitNames = new HashSet<>();
		java.util.Map<File, SplitFacts> facts = new java.util.HashMap<>();
		for (File apk : extracted) {
			SplitFacts f = splitFacts(apk);
			facts.put(apk, f);
			if (f.split == null) {
				if (base != null)
					throw new IOException("Two base APKs in " + bundle.getName() + ": " + base.getName() + " and " + apk.getName());
				base = apk;
			} else if (!splitNames.add(f.split)) {
				throw new IOException("Two APKs are split \"" + f.split + "\" in " + bundle.getName());
			}
		}
		if (base == null)
			throw new IOException("No base APK in " + bundle.getName());

		PackageInfo baseInfo = PackageManager.readArchive(base.getPath(), PackageManager.GET_SIGNATURES);
		if (baseInfo == null)
			throw new IOException("The base APK in " + bundle.getName() + " is not an Android app (it may be encrypted)");
		List<String> baseSigners = ApkInspector.signers(baseInfo);
		String abi = ApkInspector.nativeAbi();

		result.apks.add(base);
		for (File apk : extracted) {
			if (apk.equals(base))
				continue;
			PackageInfo info = PackageManager.readArchive(apk.getPath(), PackageManager.GET_SIGNATURES);
			if (info == null)
				throw new IOException(apk.getName() + " in " + bundle.getName() + " is not an Android app (it may be encrypted)");
			if (baseInfo.getLongVersionCode() != info.getLongVersionCode())
				result.consistentVersions = false;
			if (!baseInfo.packageName.equals(info.packageName))
				throw new IOException(apk.getName() + " belongs to " + info.packageName + ", not " + baseInfo.packageName);
			if (baseSigners.isEmpty() || !baseSigners.equals(ApkInspector.signers(info)))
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

		// An incomplete set is refused, as Android refuses it: a base that requires splits gets
		// at least one, and every split type any kept APK requires is provided by a kept split.
		SplitFacts baseFacts = facts.get(base);
		if (baseFacts.splitRequired && result.apks.size() == 1)
			throw new IOException(base.getName() + " needs its split APKs, and " + bundle.getName() + " has none for this device");
		Set<String> provided = new HashSet<>(), required = new HashSet<>();
		for (File apk : result.apks) {
			SplitFacts f = facts.get(apk);
			required.addAll(f.requiredTypes);
			if (f.split != null)
				provided.addAll(f.types);
		}
		required.removeAll(provided);
		if (!required.isEmpty())
			throw new IOException(bundle.getName() + " is missing split APKs of type " + new java.util.TreeSet<>(required));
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
