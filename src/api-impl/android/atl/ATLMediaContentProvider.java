package android.atl;

import android.atl.annotation.Export;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.Slog;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * content://media/ for ATL apps. Answers from the Android profile's shared storage
 * (&lt;profile base&gt;/storage/) and the folders the person granted this app
 * (doc/Profiles.md "Folder grants"; tracker#1019 section 4.6). When nothing is
 * indexed, a collection query falls back to the host file chooser, as before.
 */
public class ATLMediaContentProvider extends ContentProvider {
	private static final String TAG = "ATLMediaProvider";

	static final int KIND_NONE = 0;
	static final int KIND_IMAGE = 1;
	static final int KIND_AUDIO = 2;
	static final int KIND_VIDEO = 3;
	static final int KIND_FILE = 10;
	static final int KIND_DOWNLOAD = 11;

	private static final long RESCAN_MS = 2000;
	private static final int MAX_FILES = 50000;
	private static final int MAX_DEPTH = 12;

	static final String[] DEFAULT_COLUMNS = {
		"_id", "_data", "_size", "_display_name", "title", "date_added", "date_modified", "datetaken",
		"mime_type", "media_type", "width", "height", "orientation", "duration", "bucket_id",
		"bucket_display_name", "relative_path", "volume_name", "is_pending", "is_trashed",
		"is_favorite", "is_download", "owner_package_name"
	};

	/** One indexed file. */
	static final class Item {
		long id;
		File file;
		String mime;
		int mediaType;
		String relativePath; // "Pictures/Sub/"
		String bucketName;
		long bucketId;
		boolean nomedia;
		boolean pending;
		boolean picked; // chosen by the person in the file chooser
		int width = -2, height = -2; // -2: not read yet
	}

	/** Parsed content://media/ URI. */
	static final class Target {
		String volume;
		int kind;
		long id = -1;
		boolean unsupported;
	}

	private final Map<Long, Item> index = new LinkedHashMap<>();
	private final Map<Long, Item> picked = new HashMap<>();
	private final Set<Long> pendingIds = new HashSet<>();
	private long scannedAt = 0;
	private int scanCount = 0;

	// File chooser fallback (the behaviour before shared storage existed)
	boolean waitingForFileChooser = false;
	File selectedFile = null;
	long timestamp = 0;

	@Export
	void setSelectedFile(String selectedFile) {
		this.selectedFile = selectedFile == null ? null : new File(selectedFile);
		this.waitingForFileChooser = false;
		this.timestamp = System.currentTimeMillis();
		synchronized (this) {
			notifyAll();
		}
	}

	private void openFileChooser() {
		if (Looper.myLooper() == Looper.getMainLooper()) {
			// Waiting here would block the loop that runs the chooser.
			return;
		}
		if (!waitingForFileChooser) {
			waitingForFileChooser = true;
			new Handler(Looper.getMainLooper()).post(new Runnable() {
				@Override
				public void run() {
					native_open_media_folder();
				}
			});
		}
		synchronized (this) {
			try {
				while (waitingForFileChooser) {
					wait();
				}
			} catch (InterruptedException e) {
				e.printStackTrace();
			}
		}
	}

	@Override
	public boolean onCreate() {
		return true;
	}

	// ---- URIs ----

	static Target parse(Uri uri) {
		Target t = new Target();
		List<String> s = uri.getPathSegments();
		if (s.isEmpty()) {
			t.unsupported = true;
			return t;
		}
		t.volume = s.get(0);
		int rest = 1;
		if ("files".equals(t.volume) && s.size() >= 2) { // old ATL form content://media/files/<volume>
			t.volume = s.get(1);
			t.kind = KIND_FILE;
			rest = 2;
		} else if (s.size() >= 3 && "images".equals(s.get(1)) && "media".equals(s.get(2))) {
			t.kind = KIND_IMAGE;
			rest = 3;
		} else if (s.size() >= 3 && "video".equals(s.get(1)) && "media".equals(s.get(2))) {
			t.kind = KIND_VIDEO;
			rest = 3;
		} else if (s.size() >= 3 && "audio".equals(s.get(1)) && "media".equals(s.get(2))) {
			t.kind = KIND_AUDIO;
			rest = 3;
		} else if (s.size() >= 2 && "file".equals(s.get(1))) {
			t.kind = KIND_FILE;
			rest = 2;
		} else if (s.size() >= 2 && "downloads".equals(s.get(1))) {
			t.kind = KIND_DOWNLOAD;
			rest = 2;
		} else {
			t.unsupported = true; // artists, albums, genres, playlists, thumbnails tables
			return t;
		}
		if (s.size() > rest) {
			try {
				t.id = Long.parseLong(s.get(rest));
			} catch (NumberFormatException e) {
				t.unsupported = true;
			}
		}
		if ("internal".equals(t.volume) || "none".equals(t.volume))
			t.unsupported = true;
		return t;
	}

	static String collectionPath(int kind) {
		switch (kind) {
			case KIND_IMAGE:
				return "images/media";
			case KIND_VIDEO:
				return "video/media";
			case KIND_AUDIO:
				return "audio/media";
			case KIND_DOWNLOAD:
				return "downloads";
			default:
				return "file";
		}
	}

	static Uri itemUri(String volume, int kind, long id) {
		return Uri.parse("content://media/" + (volume == null ? "external" : volume) + "/" + collectionPath(kind) + "/" + id);
	}

	// ---- index ----

	static long idFor(String canonicalPath) {
		long h = 0xcbf29ce484222325L;
		for (byte b : canonicalPath.getBytes(StandardCharsets.UTF_8)) {
			h ^= (b & 0xff);
			h *= 0x100000001b3L;
		}
		h &= 0x1FFFFFFFFFFFFFL;
		return h == 0 ? 1 : h;
	}

	static int mediaTypeFor(String mime) {
		if (mime.startsWith("image/"))
			return 1;
		if (mime.startsWith("audio/"))
			return 2;
		if (mime.startsWith("video/"))
			return 3;
		return 0;
	}

	private static String pkg() {
		return ATLStorage.packageName();
	}

	private synchronized void rescanIfStale(boolean force) {
		long now = System.currentTimeMillis();
		if (!force && now - scannedAt < RESCAN_MS)
			return;
		scannedAt = now;
		Map<Long, Item> fresh = new LinkedHashMap<>();
		scanCount = 0;
		String packageName = pkg();
		File storage = ATLStorage.sharedStorageDir();
		for (File root : ATLStorage.mediaRoots(packageName)) {
			String rootName;
			if (root.equals(storage)) {
				rootName = "";
			} else {
				ATLStorage.Grant g = ATLStorage.grantFor(packageName, root);
				rootName = (g != null ? g.name : root.getName()) + "/";
			}
			walk(fresh, root, rootName, 0, false, root.equals(storage));
		}
		for (Long id : pendingIds) {
			Item old = index.get(id);
			Item now2 = fresh.get(id);
			if (now2 != null)
				now2.pending = true;
			else if (old != null && old.file.exists())
				fresh.put(id, old);
		}
		index.clear();
		index.putAll(fresh);
	}

	private void walk(Map<Long, Item> out, File dir, String relative, int depth, boolean nomedia, boolean isStorage) {
		if (depth > MAX_DEPTH || scanCount >= MAX_FILES)
			return;
		File[] children = dir.listFiles();
		if (children == null)
			return;
		if (!nomedia && new File(dir, ".nomedia").exists())
			nomedia = true;
		for (File f : children) {
			String name = f.getName();
			if (name.startsWith("."))
				continue;
			if (java.nio.file.Files.isSymbolicLink(f.toPath()))
				continue; // never leave the granted roots through a link
			if (f.isDirectory()) {
				String rel = relative + name + "/";
				if (isStorage && depth == 1 && relative.equals("Android/") && (name.equals("data") || name.equals("obb")))
					continue;
				walk(out, f, rel, depth + 1, nomedia, isStorage);
			} else if (f.isFile()) {
				if (++scanCount > MAX_FILES)
					return;
				Item it = new Item();
				String c = ATLStorage.canonical(f);
				it.id = idFor(c);
				it.file = f;
				it.mime = ATLStorage.mimeTypeFor(name);
				it.mediaType = mediaTypeFor(it.mime);
				it.relativePath = relative;
				it.bucketName = relative.isEmpty() ? "storage" : dir.getName();
				it.bucketId = ATLStorage.canonical(dir).toLowerCase(Locale.ROOT).hashCode();
				it.nomedia = nomedia;
				Item old = index.get(it.id);
				if (old != null && old.file.equals(f) && old.file.lastModified() == f.lastModified()) {
					it.width = old.width;
					it.height = old.height;
				}
				out.put(it.id, it);
			}
		}
	}

	private synchronized Item lookup(long id) {
		Item it = picked.get(id);
		if (it != null)
			return it;
		it = index.get(id);
		if (it == null || !it.file.exists()) {
			rescanIfStale(true);
			it = index.get(id);
		}
		return it;
	}

	static boolean matchesKind(Item it, int kind) {
		switch (kind) {
			case KIND_IMAGE:
			case KIND_AUDIO:
			case KIND_VIDEO:
				return it.mediaType == kind && !it.nomedia;
			case KIND_DOWNLOAD:
				return it.relativePath.startsWith("Download/") || it.relativePath.startsWith("Downloads/");
			default:
				return true;
		}
	}

	// ---- columns ----

	private Object column(Item it, String col) {
		switch (col) {
			case "_id":
				return it.id;
			case "_data":
				return it.file.getAbsolutePath();
			case "_size":
				return it.file.length();
			case "_display_name":
				return it.file.getName();
			case "title": {
				String n = it.file.getName();
				int dot = n.lastIndexOf('.');
				return dot > 0 ? n.substring(0, dot) : n;
			}
			case "date_added":
			case "date_modified":
				return it.file.lastModified() / 1000;
			case "datetaken":
				return it.file.lastModified();
			case "mime_type":
				return it.mime;
			case "media_type":
				return it.mediaType;
			case "width":
				readSize(it);
				return it.width < 0 ? null : (Object)it.width;
			case "height":
				readSize(it);
				return it.height < 0 ? null : (Object)it.height;
			case "orientation":
				return 0;
			case "duration":
				return null;
			case "bucket_id":
				return it.bucketId;
			case "bucket_display_name":
				return it.bucketName;
			case "relative_path":
				return it.relativePath;
			case "volume_name":
				return "external_primary";
			case "is_pending":
				return it.pending ? 1 : 0;
			case "is_trashed":
			case "is_favorite":
				return 0;
			case "is_download":
				return matchesKind(it, KIND_DOWNLOAD) ? 1 : 0;
			case "owner_package_name":
			case "document_id":
				return null;
			case "parent":
				return (long)it.bucketId;
			case "_count":
				return null;
			default:
				return null;
		}
	}

	private static void readSize(Item it) {
		if (it.width != -2)
			return;
		it.width = it.height = -1;
		if (it.mediaType != 1)
			return;
		try {
			BitmapFactory.Options o = new BitmapFactory.Options();
			o.inJustDecodeBounds = true;
			BitmapFactory.decodeFile(it.file.getAbsolutePath(), o);
			if (o.outWidth > 0) {
				it.width = o.outWidth;
				it.height = o.outHeight;
			}
		} catch (Throwable t) {
			// size stays unknown
		}
	}

	private MediaSelection.Row rowOf(final Item it) {
		return new MediaSelection.Row() {
			@Override
			public Object get(String name) {
				return column(it, name);
			}
		};
	}

	// ---- ContentProvider ----

	@Override
	public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
		if (projection == null)
			projection = DEFAULT_COLUMNS;
		MatrixCursor cursor = new MatrixCursor(projection);
		Target t = parse(uri);
		if (t.unsupported)
			return cursor;

		List<Item> rows = new ArrayList<>();
		if (t.id >= 0) {
			Item it = lookup(t.id);
			if (it != null && (it.picked || matchesKind(it, t.kind)))
				rows.add(it);
		} else {
			synchronized (this) {
				rescanIfStale(false);
				for (Item it : index.values())
					if (!it.pending && matchesKind(it, t.kind))
						rows.add(it);
			}
			if (selection != null && !selection.trim().isEmpty()) {
				MediaSelection filter = MediaSelection.parse(selection, selectionArgs);
				List<Item> kept = new ArrayList<>();
				for (Item it : rows)
					if (filter.matches(rowOf(it)))
						kept.add(it);
				rows = kept;
			}
			if (rows.isEmpty() && t.kind != KIND_DOWNLOAD && ATLStorage.grants(pkg()).isEmpty()) {
				Item p = chooserFallback(selectionArgs);
				if (p != null)
					rows.add(p);
			}
			int[] limit = sort(rows, sortOrder, uri.getQueryParameter("limit"));
			if (limit[0] > 0 || limit[1] >= 0) {
				int from = Math.min(Math.max(limit[0], 0), rows.size());
				int to = limit[1] < 0 ? rows.size() : Math.min(rows.size(), from + limit[1]);
				rows = new ArrayList<>(rows.subList(from, to));
			}
		}

		if (uri.getQueryParameter("distinct") != null) {
			Map<Long, Item> buckets = new LinkedHashMap<>();
			for (Item it : rows)
				if (!buckets.containsKey(it.bucketId))
					buckets.put(it.bucketId, it);
			rows = new ArrayList<>(buckets.values());
		}

		for (Item it : rows) {
			Object[] row = new Object[projection.length];
			for (int i = 0; i < projection.length; i++)
				row[i] = column(it, projection[i]);
			cursor.addRow(row);
		}
		return cursor;
	}

	/** The person picks a file in the host chooser; it becomes a readable item. */
	private Item chooserFallback(String[] selectionArgs) {
		if (selectionArgs != null && selectionArgs.length > 0 && selectedFile != null) {
			// The app is asking about the file it already got; don't open a new chooser.
			timestamp = System.currentTimeMillis();
		}
		if (timestamp + 1000 < System.currentTimeMillis())
			openFileChooser();
		File f = selectedFile;
		if (f == null || !f.isFile())
			return null;
		Item it = new Item();
		it.id = idFor(ATLStorage.canonical(f));
		it.file = f;
		it.mime = ATLStorage.mimeTypeFor(f.getName());
		it.mediaType = mediaTypeFor(it.mime);
		it.relativePath = "";
		it.bucketName = "files";
		it.bucketId = 0;
		it.picked = true;
		synchronized (this) {
			picked.put(it.id, it);
		}
		return it;
	}

	/** Sorts rows in place; returns {offset, count} from a trailing LIMIT (count -1: none). */
	private int[] sort(List<Item> rows, String sortOrder, String limitParam) {
		int[] limit = {0, -1};
		if (limitParam != null) {
			try {
				limit[1] = Integer.parseInt(limitParam.trim());
			} catch (NumberFormatException e) {
				// ignored
			}
		}
		if (sortOrder == null || sortOrder.trim().isEmpty())
			return limit;
		String order = sortOrder.trim();
		String upper = order.toUpperCase(Locale.ROOT);
		int li = upper.lastIndexOf(" LIMIT ");
		if (li < 0 && upper.startsWith("LIMIT "))
			li = 0;
		if (li >= 0) {
			String lim = order.substring(li + (li == 0 ? 6 : 7)).trim();
			order = order.substring(0, li).trim();
			try {
				String l = lim.toUpperCase(Locale.ROOT);
				int off = l.indexOf(" OFFSET ");
				if (off >= 0) {
					limit[1] = Integer.parseInt(lim.substring(0, off).trim());
					limit[0] = Integer.parseInt(lim.substring(off + 8).trim());
				} else if (lim.contains(",")) {
					String[] p = lim.split(",");
					limit[0] = Integer.parseInt(p[0].trim());
					limit[1] = Integer.parseInt(p[1].trim());
				} else {
					limit[1] = Integer.parseInt(lim);
				}
			} catch (NumberFormatException e) {
				Slog.w(TAG, "ignoring LIMIT in sort order: " + sortOrder);
			}
		}
		if (order.isEmpty())
			return limit;
		final List<String> cols = new ArrayList<>();
		final List<Boolean> desc = new ArrayList<>();
		for (String part : order.split(",")) {
			String[] w = part.trim().split("\\s+");
			if (w.length == 0 || w[0].isEmpty())
				continue;
			cols.add(w[0]);
			desc.add(w[w.length - 1].equalsIgnoreCase("DESC"));
		}
		Collections.sort(rows, new Comparator<Item>() {
			@Override
			public int compare(Item a, Item b) {
				for (int i = 0; i < cols.size(); i++) {
					int c = MediaSelection.compareValues(column(a, cols.get(i)), column(b, cols.get(i)));
					if (c != 0)
						return desc.get(i) ? -c : c;
				}
				return 0;
			}
		});
		return limit;
	}

	@Override
	public String getType(Uri uri) {
		Target t = parse(uri);
		if (t.id >= 0) {
			Item it = lookup(t.id);
			if (it != null)
				return it.mime;
			if (selectedFile != null)
				return ATLStorage.mimeTypeFor(selectedFile.getName());
			return null;
		}
		switch (t.kind) {
			case KIND_IMAGE:
				return "vnd.android.cursor.dir/image";
			case KIND_VIDEO:
				return "vnd.android.cursor.dir/video";
			case KIND_AUDIO:
				return "vnd.android.cursor.dir/audio";
			case KIND_DOWNLOAD:
				return "vnd.android.cursor.dir/download";
			default:
				return "vnd.android.cursor.dir/file";
		}
	}

	@Override
	public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
		Target t = parse(uri);
		Item it = t.id >= 0 ? lookup(t.id) : null;
		if (it == null) {
			// Apps that got a URI before the index existed (chooser path) keep working.
			if (t.id == 0 && selectedFile != null)
				return ParcelFileDescriptor.open(selectedFile, ParcelFileDescriptor.parseMode("r"));
			throw new FileNotFoundException("no media item for " + uri);
		}
		boolean write = mode != null && (mode.contains("w") || mode.contains("a") || mode.contains("t"));
		if (write && !it.picked && !ATLStorage.mayWrite(pkg(), it.file))
			throw new FileNotFoundException(uri + " is read-only");
		if (write && it.picked)
			throw new FileNotFoundException(uri + " is read-only");
		return ParcelFileDescriptor.open(it.file, ParcelFileDescriptor.parseMode(mode == null ? "r" : mode));
	}

	@Override
	public Uri insert(Uri uri, ContentValues values) {
		Target t = parse(uri);
		if (t.unsupported || t.id >= 0)
			return null;
		if (values == null)
			values = new ContentValues();
		String name = values.getAsString("_display_name");
		String mime = values.getAsString("mime_type");
		String data = values.getAsString("_data");
		File target;
		String packageName = pkg();
		if (data != null && data.startsWith("/") && ATLStorage.mayWrite(packageName, new File(data))) {
			target = new File(data);
			File parent = target.getParentFile();
			if (parent != null && !parent.isDirectory())
				parent.mkdirs();
		} else {
			if (name == null || name.isEmpty())
				name = "file";
			name = name.replace('/', '_');
			if (mime == null)
				mime = ATLStorage.mimeTypeFor(name);
			String ext = ATLStorage.extensionFor(mime);
			if (ext != null && name.indexOf('.') < 0)
				name = name + "." + ext;
			String relative = values.getAsString("relative_path");
			if (relative == null || ATLStorage.cleanRelativePath(relative).isEmpty())
				relative = defaultRelativePath(t.kind, mime);
			File dir = directoryFor(packageName, ATLStorage.cleanRelativePath(relative));
			if (dir == null)
				return null;
			target = unique(dir, name);
		}
		try {
			if (!target.exists() && !target.createNewFile())
				return null;
		} catch (IOException e) {
			Slog.w(TAG, "insert failed for " + target + ": " + e);
			return null;
		}
		long id = idFor(ATLStorage.canonical(target));
		Integer pendingValue = values.getAsInteger("is_pending");
		synchronized (this) {
			rescanIfStale(true);
			Item it = index.get(id);
			if (it != null && pendingValue != null && pendingValue != 0) {
				it.pending = true;
				pendingIds.add(id);
			}
		}
		return itemUri(t.volume, t.kind == KIND_FILE ? KIND_FILE : t.kind, id);
	}

	static String defaultRelativePath(int kind, String mime) {
		switch (kind) {
			case KIND_IMAGE:
				return "Pictures/";
			case KIND_VIDEO:
				return "Movies/";
			case KIND_AUDIO:
				return "Music/";
			case KIND_DOWNLOAD:
				return "Download/";
			default:
				if (mime != null && mime.startsWith("image/"))
					return "Pictures/";
				if (mime != null && mime.startsWith("video/"))
					return "Movies/";
				if (mime != null && mime.startsWith("audio/"))
					return "Music/";
				return "Documents/";
		}
	}

	/**
	 * Where a new item goes: into a writable grant when the first part of the relative
	 * path names one (so "Pictures/" lands in the person's granted Pictures folder),
	 * else into the profile's shared storage.
	 */
	private static File directoryFor(String packageName, String relative) {
		int slash = relative.indexOf('/');
		String first = slash < 0 ? relative : relative.substring(0, slash);
		for (ATLStorage.Grant g : ATLStorage.grants(packageName)) {
			if (g.writable && g.name.equalsIgnoreCase(first)) {
				File dir = slash < 0 ? g.path : new File(g.path, relative.substring(slash + 1));
				if (!dir.isDirectory() && !dir.mkdirs())
					return null;
				return dir;
			}
		}
		return ATLStorage.sharedStorageDir(relative);
	}

	private static File unique(File dir, String name) {
		File f = new File(dir, name);
		if (!f.exists())
			return f;
		int dot = name.lastIndexOf('.');
		String base = dot > 0 ? name.substring(0, dot) : name;
		String ext = dot > 0 ? name.substring(dot) : "";
		for (int i = 1; i < 10000; i++) {
			f = new File(dir, base + " (" + i + ")" + ext);
			if (!f.exists())
				return f;
		}
		return new File(dir, base + " (" + System.nanoTime() + ")" + ext);
	}

	@Override
	public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
		Target t = parse(uri);
		if (t.unsupported || t.id < 0 || values == null)
			return 0;
		Item it = lookup(t.id);
		if (it == null || it.picked || !ATLStorage.mayWrite(pkg(), it.file))
			return 0;
		synchronized (this) {
			Integer pendingValue = values.getAsInteger("is_pending");
			if (pendingValue != null) {
				it.pending = pendingValue != 0;
				if (it.pending)
					pendingIds.add(it.id);
				else
					pendingIds.remove(it.id);
			}
			String newName = values.getAsString("_display_name");
			String newRelative = values.getAsString("relative_path");
			if (newName != null || newRelative != null) {
				File dir = newRelative != null ? directoryFor(pkg(), ATLStorage.cleanRelativePath(newRelative)) : it.file.getParentFile();
				String n = newName != null ? newName.replace('/', '_') : it.file.getName();
				if (dir == null)
					return 0;
				File dest = new File(dir, n);
				if (!dest.equals(it.file)) {
					if (dest.exists() || !ATLStorage.mayWrite(pkg(), dest) || !it.file.renameTo(dest))
						return 0;
					boolean wasPending = pendingIds.remove(it.id);
					rescanIfStale(true);
					long newId = idFor(ATLStorage.canonical(dest));
					Item moved = index.get(newId);
					if (moved != null && wasPending && it.pending) {
						moved.pending = true;
						pendingIds.add(newId);
					}
				}
			}
		}
		return 1;
	}

	@Override
	public int delete(Uri uri, String selection, String[] selectionArgs) {
		Target t = parse(uri);
		if (t.unsupported)
			return 0;
		List<Item> victims = new ArrayList<>();
		if (t.id >= 0) {
			Item it = lookup(t.id);
			if (it != null)
				victims.add(it);
		} else if (selection != null && !selection.trim().isEmpty()) {
			MediaSelection filter = MediaSelection.parse(selection, selectionArgs);
			if (!filter.isComplete())
				return 0; // never delete on a selection we could not read in full
			synchronized (this) {
				rescanIfStale(true);
				for (Item it : index.values())
					if (matchesKind(it, t.kind) && filter.matches(rowOf(it)))
						victims.add(it);
			}
		}
		int n = 0;
		String packageName = pkg();
		for (Item it : victims) {
			if (it.picked || !ATLStorage.mayWrite(packageName, it.file))
				continue;
			if (it.file.delete()) {
				n++;
				synchronized (this) {
					index.remove(it.id);
					pendingIds.remove(it.id);
				}
			}
		}
		return n;
	}

	/**
	 * A small reader for the SQL selections apps pass to MediaStore: AND, OR, NOT,
	 * parentheses, = == != &lt;&gt; &lt; &lt;= &gt; &gt;=, LIKE, IN, BETWEEN, IS [NOT] NULL, with ?
	 * arguments, numbers and 'strings'. A comparison it cannot read counts as true (the
	 * result is a superset); isComplete() is then false, and delete refuses to act on it.
	 */
	static final class MediaSelection {
		interface Row {
			Object get(String column);
		}

		private interface Node {
			boolean eval(Row row);
		}

		private final Node root;
		private final boolean complete;

		private MediaSelection(Node root, boolean complete) {
			this.root = root;
			this.complete = complete;
		}

		boolean matches(Row row) {
			return root == null || root.eval(row);
		}

		boolean isComplete() {
			return complete;
		}

		static MediaSelection parse(String selection, String[] args) {
			Parser p = new Parser(selection, args);
			try {
				Node n = p.expr();
				if (p.pos < p.tokens.size())
					throw new IllegalArgumentException("trailing " + p.tokens.get(p.pos));
				return new MediaSelection(n, p.complete);
			} catch (RuntimeException e) {
				Slog.w(TAG, "cannot read selection \"" + selection + "\": " + e.getMessage());
				return new MediaSelection(null, false);
			}
		}

		static int compareValues(Object a, Object b) {
			if (a == null || b == null)
				return a == null ? (b == null ? 0 : -1) : 1;
			Double da = number(a), db = number(b);
			if (da != null && db != null)
				return Double.compare(da, db);
			return a.toString().compareToIgnoreCase(b.toString());
		}

		static Double number(Object o) {
			if (o instanceof Number)
				return ((Number)o).doubleValue();
			if (o instanceof Boolean)
				return ((Boolean)o) ? 1.0 : 0.0;
			try {
				return Double.valueOf(o.toString().trim());
			} catch (NumberFormatException e) {
				return null;
			}
		}

		static boolean like(String value, String pattern) {
			StringBuilder re = new StringBuilder();
			for (char c : pattern.toCharArray()) {
				if (c == '%')
					re.append(".*");
				else if (c == '_')
					re.append('.');
				else
					re.append(java.util.regex.Pattern.quote(String.valueOf(c)));
			}
			return java.util.regex.Pattern.compile(re.toString(), java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL).matcher(value).matches();
		}

		private static final class Value {
			final boolean column;
			final Object literal;
			final String name;

			Value(String name) {
				this.column = true;
				this.name = name;
				this.literal = null;
			}

			Value(Object literal, boolean isLiteral) {
				this.column = false;
				this.name = null;
				this.literal = literal;
			}

			Object get(Row row) {
				return column ? row.get(name) : literal;
			}
		}

		private static final class Parser {
			final List<String> tokens = new ArrayList<>();
			final String[] args;
			int pos = 0;
			int argIndex = 0;
			boolean complete = true;

			Parser(String s, String[] args) {
				this.args = args == null ? new String[0] : args;
				int i = 0;
				while (i < s.length()) {
					char c = s.charAt(i);
					if (Character.isWhitespace(c)) {
						i++;
					} else if (c == '\'' || c == '"') {
						StringBuilder b = new StringBuilder();
						b.append(c);
						i++;
						while (i < s.length()) {
							char d = s.charAt(i);
							if (d == c) {
								if (i + 1 < s.length() && s.charAt(i + 1) == c) {
									b.append(c);
									i += 2;
									continue;
								}
								i++;
								break;
							}
							b.append(d);
							i++;
						}
						tokens.add(b.toString());
					} else if ("()?,".indexOf(c) >= 0) {
						tokens.add(String.valueOf(c));
						i++;
					} else if ("=!<>".indexOf(c) >= 0) {
						int j = i + 1;
						while (j < s.length() && "=<>".indexOf(s.charAt(j)) >= 0)
							j++;
						tokens.add(s.substring(i, j));
						i = j;
					} else {
						int j = i;
						while (j < s.length() && !Character.isWhitespace(s.charAt(j)) && "()?,=!<>'\"".indexOf(s.charAt(j)) < 0)
							j++;
						if (j == i)
							j++;
						tokens.add(s.substring(i, j));
						i = j;
					}
				}
			}

			String peek() {
				return pos < tokens.size() ? tokens.get(pos) : null;
			}

			boolean accept(String word) {
				String t = peek();
				if (t != null && t.equalsIgnoreCase(word)) {
					pos++;
					return true;
				}
				return false;
			}

			String next() {
				if (pos >= tokens.size())
					throw new IllegalArgumentException("unexpected end");
				return tokens.get(pos++);
			}

			Node expr() {
				final Node left = term();
				if (accept("OR")) {
					final Node right = expr();
					return new Node() {
						public boolean eval(Row r) {
							return left.eval(r) || right.eval(r);
						}
					};
				}
				return left;
			}

			Node term() {
				final Node left = factor();
				if (accept("AND")) {
					final Node right = term();
					return new Node() {
						public boolean eval(Row r) {
							return left.eval(r) && right.eval(r);
						}
					};
				}
				return left;
			}

			Node factor() {
				if (accept("NOT")) {
					final Node inner = factor();
					return new Node() {
						public boolean eval(Row r) {
							return !inner.eval(r);
						}
					};
				}
				if (accept("(")) {
					Node inner = expr();
					if (!accept(")"))
						throw new IllegalArgumentException("missing )");
					return inner;
				}
				return comparison();
			}

			Value value() {
				String t = next();
				if (t.equals("?"))
					return new Value(argIndex < args.length ? args[argIndex++] : null, true);
				if (t.startsWith("'"))
					return new Value(t.substring(1), true);
				if (t.startsWith("\""))
					return new Value(t.substring(1));
				if (t.equalsIgnoreCase("NULL"))
					return new Value(null, true);
				if (Character.isDigit(t.charAt(0)) || (t.charAt(0) == '-' && t.length() > 1)) {
					Double d = number(t);
					if (d != null)
						return new Value(d, true);
				}
				return new Value(t); // a column name
			}

			Node comparison() {
				final Value left = value();
				String op = peek();
				if (op == null)
					throw new IllegalArgumentException("missing operator");
				if (accept("IS")) {
					final boolean not = accept("NOT");
					if (!accept("NULL"))
						throw new IllegalArgumentException("IS without NULL");
					return new Node() {
						public boolean eval(Row r) {
							return (left.get(r) == null) != not;
						}
					};
				}
				final boolean not = accept("NOT");
				if (accept("LIKE") || accept("GLOB")) {
					final Value pattern = value();
					if (accept("ESCAPE"))
						value();
					return new Node() {
						public boolean eval(Row r) {
							Object v = left.get(r), p = pattern.get(r);
							return v != null && p != null && like(v.toString(), p.toString()) != not;
						}
					};
				}
				if (accept("IN")) {
					if (!accept("("))
						throw new IllegalArgumentException("IN without (");
					final List<Value> list = new ArrayList<>();
					if (peek() != null && peek().equalsIgnoreCase("SELECT")) {
						complete = false; // sub-select: unsupported
						int depth = 1;
						while (depth > 0) {
							String t = next();
							if (t.equals("("))
								depth++;
							else if (t.equals(")"))
								depth--;
						}
						return new Node() {
							public boolean eval(Row r) {
								return true;
							}
						};
					}
					while (!accept(")")) {
						list.add(value());
						accept(",");
					}
					return new Node() {
						public boolean eval(Row r) {
							Object v = left.get(r);
							boolean found = false;
							for (Value x : list)
								if (compareValues(v, x.get(r)) == 0 && v != null)
									found = true;
							return found != not;
						}
					};
				}
				if (accept("BETWEEN")) {
					final Value lo = value();
					if (!accept("AND"))
						throw new IllegalArgumentException("BETWEEN without AND");
					final Value hi = value();
					return new Node() {
						public boolean eval(Row r) {
							Object v = left.get(r);
							boolean in = v != null && compareValues(v, lo.get(r)) >= 0 && compareValues(v, hi.get(r)) <= 0;
							return in != not;
						}
					};
				}
				if (not)
					throw new IllegalArgumentException("NOT before " + op);
				final String o = next();
				if (!o.equals("=") && !o.equals("==") && !o.equals("!=") && !o.equals("<>") && !o.equals("<") && !o.equals("<=") && !o.equals(">") && !o.equals(">=")) {
					// Something we can't read (a function call, arithmetic): treat as true.
					complete = false;
					pos--;
					skipComparison();
					return new Node() {
						public boolean eval(Row r) {
							return true;
						}
					};
				}
				final Value right = value();
				return new Node() {
					public boolean eval(Row r) {
						Object a = left.get(r), b = right.get(r);
						if (a == null || b == null)
							return false;
						int c = compareValues(a, b);
						switch (o) {
							case "=":
							case "==":
								return c == 0;
							case "!=":
							case "<>":
								return c != 0;
							case "<":
								return c < 0;
							case "<=":
								return c <= 0;
							case ">":
								return c > 0;
							default:
								return c >= 0;
						}
					}
				};
			}

			/** Skips to the end of the current comparison: the next AND, OR or unmatched ). */
			void skipComparison() {
				int depth = 0;
				while (pos < tokens.size()) {
					String t = tokens.get(pos);
					if (depth == 0 && (t.equalsIgnoreCase("AND") || t.equalsIgnoreCase("OR") || t.equals(")")))
						return;
					if (t.equals("?"))
						argIndex++;
					if (t.equals("("))
						depth++;
					else if (t.equals(")"))
						depth--;
					pos++;
				}
			}
		}
	}

	private native void native_open_media_folder();
}
