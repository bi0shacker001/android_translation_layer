// SPDX-License-Identifier: GPL-3.0-only
package android.atl;

import android.util.JsonReader;
import android.util.JsonToken;
import android.util.Slog;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Where the running app's Android profile keeps its shared storage, and which host
 * folders this app was granted. Spec: doc/Profiles.md ("Shared storage", "Folder
 * grants"); design: mytop-project/tracker#1019 section 4.6.
 *
 * ATL only reads the grant file. The Android apps window writes it after a document
 * portal folder grant; the runtime service's sandbox binds the granted paths.
 */
public final class ATLStorage {
	private static final String TAG = "ATLStorage";

	public static final String PERSONAL = ATLProfile.PERSONAL;

	/** One granted host folder. */
	public static final class Grant {
		/** Name shown to the app and used as the bucket name. */
		public final String name;
		/** Resolved path on this system (a document portal path in normal use). */
		public final File path;
		public final String documentId;
		public final boolean writable;

		Grant(String name, File path, String documentId, boolean writable) {
			this.name = name;
			this.path = path;
			this.documentId = documentId;
			this.writable = writable;
		}
	}

	private static List<Grant> grants = Collections.emptyList();
	private static long grantsStamp = Long.MIN_VALUE;
	private static String grantsPackage;

	private ATLStorage() {}

	/** True when id is a valid profile id (doc/Profiles.md "Identity"). */
	public static boolean isValidProfileId(String id) {
		if (id == null || id.isEmpty() || id.length() > 32)
			return false;
		char first = id.charAt(0);
		if (first < 'a' || first > 'z')
			return false;
		for (int i = 0; i < id.length(); i++) {
			char c = id.charAt(i);
			if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-'))
				return false;
		}
		return true;
	}

	/** The profile this process runs in (ATLProfile, tracker#1019 P1). */
	public static String profileId() {
		return ATLProfile.id();
	}

	/**
	 * The profile base. The main executable points the data base at it for every profile
	 * (P1), so it is ATL's data base.
	 */
	public static File profileBase() {
		return ATLPaths.app_data_dir_base;
	}

	/** The profile's shared storage, &lt;profile base&gt;/storage/, created on first use. */
	public static File sharedStorageDir() {
		File dir = new File(profileBase(), "storage");
		if (!dir.isDirectory() && !dir.mkdirs())
			Slog.w(TAG, "cannot create shared storage " + dir);
		return dir;
	}

	/** A standard folder (Pictures, Download, ...) inside the shared storage, created on use. */
	public static File sharedStorageDir(String relativePath) {
		File dir = sharedStorageDir();
		if (relativePath != null) {
			String clean = cleanRelativePath(relativePath);
			if (!clean.isEmpty())
				dir = new File(dir, clean);
		}
		if (!dir.isDirectory() && !dir.mkdirs())
			Slog.w(TAG, "cannot create " + dir);
		return dir;
	}

	/**
	 * Turns an app-supplied relative path ("Pictures/MyApp/") into a safe one: no leading
	 * or trailing slash, no "." or ".." parts, no empty parts.
	 */
	public static String cleanRelativePath(String relativePath) {
		StringBuilder out = new StringBuilder();
		for (String part : relativePath.split("/")) {
			if (part.isEmpty() || part.equals(".") || part.equals(".."))
				continue;
			if (out.length() > 0)
				out.append('/');
			out.append(part);
		}
		return out.toString();
	}

	private static File grantsFile(String packageName) {
		return new File(new File(profileBase(), "_registry_"), packageName + ".folders.json");
	}

	/**
	 * This app's folder grants, re-read when the file changes. Unreadable or malformed
	 * files mean no grants. Entries whose path is not an existing directory are skipped.
	 */
	public static synchronized List<Grant> grants(String packageName) {
		if (packageName == null)
			return Collections.emptyList();
		File file = grantsFile(packageName);
		long stamp = file.isFile() ? file.lastModified() ^ (file.length() << 32) : -1;
		if (stamp == grantsStamp && packageName.equals(grantsPackage))
			return grants;
		grantsStamp = stamp;
		grantsPackage = packageName;
		grants = stamp == -1 ? Collections.<Grant>emptyList() : readGrants(file);
		return grants;
	}

	private static List<Grant> readGrants(File file) {
		List<Grant> out = new ArrayList<>();
		if (Files.isSymbolicLink(file.toPath())) {
			Slog.w(TAG, "ignoring symbolic link " + file);
			return out;
		}
		int version = 0;
		try (JsonReader r = new JsonReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
			r.beginObject();
			while (r.hasNext()) {
				String key = r.nextName();
				if ("version".equals(key) && r.peek() == JsonToken.NUMBER) {
					version = r.nextInt();
				} else if ("folders".equals(key) && r.peek() == JsonToken.BEGIN_ARRAY) {
					r.beginArray();
					while (r.hasNext()) {
						Grant g = readGrant(r);
						if (g != null)
							out.add(g);
					}
					r.endArray();
				} else {
					r.skipValue();
				}
			}
			r.endObject();
		} catch (Exception e) {
			Slog.w(TAG, "cannot read " + file + ": " + e);
			out.clear();
			return out;
		}
		if (version != 1) {
			Slog.w(TAG, file + ": unsupported version " + version);
			out.clear();
		}
		return out;
	}

	private static Grant readGrant(JsonReader r) throws IOException {
		if (r.peek() != JsonToken.BEGIN_OBJECT) {
			r.skipValue();
			return null;
		}
		String name = "";
		String path = "";
		String documentId = null;
		boolean writable = false;
		r.beginObject();
		while (r.hasNext()) {
			String key = r.nextName();
			JsonToken t = r.peek();
			if ("name".equals(key) && t == JsonToken.STRING)
				name = r.nextString();
			else if ("path".equals(key) && t == JsonToken.STRING)
				path = r.nextString();
			else if ("documentId".equals(key) && t == JsonToken.STRING)
				documentId = r.nextString();
			else if ("writable".equals(key) && t == JsonToken.BOOLEAN)
				writable = r.nextBoolean();
			else
				r.skipValue();
		}
		r.endObject();
		if (!path.startsWith("/"))
			return null;
		File dir = new File(path);
		if (!dir.isDirectory()) {
			Slog.i(TAG, "granted folder not present: " + path);
			return null;
		}
		if (name.isEmpty() || name.contains("/"))
			name = dir.getName();
		return new Grant(name, dir, documentId, writable);
	}

	/** The running app's package name, or null before the app is loaded. */
	public static String packageName() {
		try {
			ATLLoadedApp app = ATLLoadedApp.getPrimaryApplication();
			return app != null && app.getApplication() != null ? app.getApplication().getPackageName() : null;
		} catch (Throwable t) {
			return null;
		}
	}

	/**
	 * The roots MediaStore indexes for this app: the profile's shared storage first, then
	 * each granted folder. A grant inside the shared storage, or the same folder granted
	 * twice, is listed once.
	 */
	public static List<File> mediaRoots(String packageName) {
		List<File> roots = new ArrayList<>();
		roots.add(sharedStorageDir());
		for (Grant g : grants(packageName))
			addRoot(roots, g.path);
		return roots;
	}

	private static void addRoot(List<File> roots, File dir) {
		String c = canonical(dir);
		for (File r : roots) {
			String rc = canonical(r);
			if (c.equals(rc) || c.startsWith(rc + "/"))
				return;
		}
		roots.add(dir);
	}

	/** The grant that contains file, or null (then it is in shared storage or unknown). */
	public static Grant grantFor(String packageName, File file) {
		String c = canonical(file);
		for (Grant g : grants(packageName)) {
			String gc = canonical(g.path);
			if (c.equals(gc) || c.startsWith(gc + "/"))
				return g;
		}
		return null;
	}

	/** True when file is inside the profile's shared storage. */
	public static boolean inSharedStorage(File file) {
		String c = canonical(file);
		String s = canonical(sharedStorageDir());
		return c.equals(s) || c.startsWith(s + "/");
	}

	/**
	 * True when this app may change or delete file: anything in the profile's shared
	 * storage, or inside a grant marked writable.
	 */
	public static boolean mayWrite(String packageName, File file) {
		if (inSharedStorage(file))
			return true;
		Grant g = grantFor(packageName, file);
		return g != null && g.writable;
	}

	/** True when file is in shared storage or a grant of this app. */
	public static boolean mayRead(String packageName, File file) {
		return inSharedStorage(file) || grantFor(packageName, file) != null;
	}

	static String canonical(File f) {
		try {
			return f.getCanonicalPath();
		} catch (IOException e) {
			return f.getAbsolutePath();
		}
	}

	/** MIME type from a file name's extension; application/octet-stream if unknown. */
	public static String mimeTypeFor(String name) {
		int dot = name.lastIndexOf('.');
		String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
		switch (ext) {
			case "jpg":
			case "jpeg":
				return "image/jpeg";
			case "png":
				return "image/png";
			case "gif":
				return "image/gif";
			case "webp":
				return "image/webp";
			case "bmp":
				return "image/bmp";
			case "heic":
				return "image/heic";
			case "heif":
				return "image/heif";
			case "avif":
				return "image/avif";
			case "svg":
				return "image/svg+xml";
			case "mp4":
			case "m4v":
				return "video/mp4";
			case "webm":
				return "video/webm";
			case "mkv":
				return "video/x-matroska";
			case "mov":
				return "video/quicktime";
			case "3gp":
				return "video/3gpp";
			case "avi":
				return "video/x-msvideo";
			case "mp3":
				return "audio/mpeg";
			case "m4a":
			case "aac":
				return "audio/mp4";
			case "ogg":
			case "oga":
				return "audio/ogg";
			case "opus":
				return "audio/opus";
			case "flac":
				return "audio/flac";
			case "wav":
				return "audio/x-wav";
			case "mid":
			case "midi":
				return "audio/midi";
			case "txt":
				return "text/plain";
			case "html":
			case "htm":
				return "text/html";
			case "pdf":
				return "application/pdf";
			case "zip":
				return "application/zip";
			case "apk":
				return "application/vnd.android.package-archive";
			case "json":
				return "application/json";
			default:
				return "application/octet-stream";
		}
	}

	/** Extension (without dot) for a MIME type, or null. */
	public static String extensionFor(String mime) {
		if (mime == null)
			return null;
		switch (mime) {
			case "image/jpeg":
				return "jpg";
			case "image/png":
				return "png";
			case "image/gif":
				return "gif";
			case "image/webp":
				return "webp";
			case "video/mp4":
				return "mp4";
			case "video/webm":
				return "webm";
			case "video/3gpp":
				return "3gp";
			case "audio/mpeg":
				return "mp3";
			case "audio/mp4":
				return "m4a";
			case "audio/ogg":
				return "ogg";
			case "audio/flac":
				return "flac";
			case "text/plain":
				return "txt";
			case "application/pdf":
				return "pdf";
			default:
				return null;
		}
	}
}
