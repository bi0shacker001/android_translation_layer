/**
 * Copyright (c) 2010, The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package android.content;

import android.atl.ATLLoadedApp;
import android.atl.ATLStorage;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Slog;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The clipboard, backed by the desktop's clipboard (GDK). Carries text, HTML, images
 * and URIs in both directions. Paste across Android profiles, or from the host into a
 * profile, goes through the runtime service's rules (doc/Profiles.md "Clipboard";
 * tracker#1019 sections 3.3 and 4.6).
 */
public class ClipboardManager extends android.text.ClipboardManager {
	private static final String TAG = "ClipboardManager";

	/** Names the Android profile a clip was copied in. Value: the profile id. */
	static final String MIME_PROFILE = "application/x-rainbow-android-profile";
	/** The whole clip, for clips copied in a profile other than personal (see doc/Profiles.md). */
	static final String MIME_PRIVATE = "application/x-rainbow-android-clip";

	static final String[] TEXT_MIMES = {"text/plain;charset=utf-8", "text/plain", "UTF8_STRING", "STRING", "TEXT"};
	static final int MAX_CLIP_BYTES = 64 << 20;
	static final int READ_TIMEOUT_MS = 3000;

	static final int MSG_REPORT_PRIMARY_CLIP_CHANGED = 1;

	public interface OnPrimaryClipChangedListener {
		void onPrimaryClipChanged();
	}

	private static final ArrayList<OnPrimaryClipChangedListener> listeners = new ArrayList<>();
	private static boolean nativeReady;
	private static ClipData localClip; // what this process copied last
	private static long generation;    // bumped on every clipboard change
	private static long cachedGeneration = -1;
	private static ClipData cachedClip;
	private static int fileCounter;

	/** {@hide} */
	public ClipboardManager(Context context, Handler handler) {
		this();
	}

	public ClipboardManager() {
		ensureNative();
	}

	private static final Object initLock = new Object();

	private static void ensureNative() {
		// The native side waits for the main thread, so it is never called holding a lock.
		synchronized (initLock) {
			if (nativeReady)
				return;
			nativeReady = true;
		}
		try {
			native_init();
		} catch (Throwable t) {
			Slog.w(TAG, "clipboard unavailable: " + t);
		}
	}

	// ---- copy ----

	public void setPrimaryClip(ClipData clip) {
		if (clip == null)
			throw new NullPointerException("clip is null");
		List<String> mimes = new ArrayList<>();
		List<byte[]> data = new ArrayList<>();
		buildRepresentations(clip, mimes, data);
		String profile = ATLStorage.profileId();
		List<String> offerMimes = new ArrayList<>();
		List<byte[]> offerData = new ArrayList<>();
		offerMimes.add(MIME_PROFILE);
		offerData.add(profile.getBytes(StandardCharsets.UTF_8));
		if (ATLStorage.PERSONAL.equals(profile)) {
			offerMimes.addAll(mimes);
			offerData.addAll(data);
		} else {
			// Outside personal, host apps get no readable form; ATL apps in other profiles
			// read the private form after the rules allow the paste.
			offerMimes.add(MIME_PRIVATE);
			offerData.add(pack(mimes, data));
		}
		synchronized (ClipboardManager.class) {
			localClip = new ClipData(clip);
			generation++;
		}
		native_set(offerMimes.toArray(new String[0]), offerData.toArray(new byte[0][]));
		// The GDK "changed" signal reports this change to the listeners.
	}

	public void clearPrimaryClip() {
		synchronized (ClipboardManager.class) {
			localClip = null;
			generation++;
		}
		native_clear();
	}

	/** Text, HTML, URI lists and the bytes behind content URIs, best form first. */
	private static void buildRepresentations(ClipData clip, List<String> mimes, List<byte[]> data) {
		StringBuilder text = new StringBuilder();
		StringBuilder html = new StringBuilder();
		StringBuilder uriList = new StringBuilder();
		boolean haveHtml = false;
		ContentResolver resolver = new ContentResolver();
		for (int i = 0; i < clip.getItemCount(); i++) {
			ClipData.Item item = clip.getItemAt(i);
			if (item.getHtmlText() != null) {
				haveHtml = true;
				html.append(item.getHtmlText());
			}
			if (item.getText() != null) {
				if (text.length() > 0)
					text.append('\n');
				text.append(item.getText());
			}
			Uri uri = item.getUri();
			if (uri == null)
				continue;
			String scheme = uri.getScheme();
			if ("file".equals(scheme) || "http".equals(scheme) || "https".equals(scheme)) {
				uriList.append(uri.toString()).append("\r\n");
				if (item.getText() == null && !"file".equals(scheme)) {
					if (text.length() > 0)
						text.append('\n');
					text.append(uri.toString());
				}
			}
			if ("content".equals(scheme) || "file".equals(scheme)) {
				String type = null;
				try {
					type = "file".equals(scheme) ? ATLStorage.mimeTypeFor(uri.getPath()) : resolver.getType(uri);
				} catch (Exception e) {
					type = null;
				}
				if (type == null || type.startsWith("vnd.android.cursor."))
					continue;
				byte[] bytes = readAll(resolver, uri);
				if (bytes == null)
					continue;
				addOnce(mimes, data, type, bytes);
				if (type.startsWith("image/") && !type.equals("image/png")) {
					byte[] png = toPng(bytes);
					if (png != null)
						addOnce(mimes, data, "image/png", png);
				}
				if (type.startsWith("text/") && item.getText() == null) {
					if (text.length() > 0)
						text.append('\n');
					text.append(new String(bytes, StandardCharsets.UTF_8));
				}
			}
		}
		if (haveHtml)
			addOnce(mimes, data, "text/html", html.toString().getBytes(StandardCharsets.UTF_8));
		if (uriList.length() > 0)
			addOnce(mimes, data, "text/uri-list", uriList.toString().getBytes(StandardCharsets.UTF_8));
		if (text.length() > 0) {
			byte[] t = text.toString().getBytes(StandardCharsets.UTF_8);
			addOnce(mimes, data, "text/plain;charset=utf-8", t);
			addOnce(mimes, data, "text/plain", t);
		}
	}

	private static void addOnce(List<String> mimes, List<byte[]> data, String mime, byte[] bytes) {
		if (mimes.contains(mime))
			return;
		mimes.add(mime);
		data.add(bytes);
	}

	private static byte[] readAll(ContentResolver resolver, Uri uri) {
		try (InputStream in = resolver.openInputStream(uri)) {
			if (in == null)
				return null;
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			byte[] buf = new byte[65536];
			int n;
			while ((n = in.read(buf)) > 0) {
				out.write(buf, 0, n);
				if (out.size() > MAX_CLIP_BYTES) {
					Slog.w(TAG, "clip too large, not copied: " + uri);
					return null;
				}
			}
			return out.toByteArray();
		} catch (Exception e) {
			Slog.w(TAG, "cannot read " + uri + ": " + e);
			return null;
		}
	}

	private static byte[] toPng(byte[] image) {
		try {
			Bitmap bitmap = BitmapFactory.decodeByteArray(image, 0, image.length);
			if (bitmap == null)
				return null;
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
				return null;
			return out.toByteArray();
		} catch (Throwable t) {
			return null;
		}
	}

	/** Private form: repeated (UTF mime, int length, bytes). */
	static byte[] pack(List<String> mimes, List<byte[]> data) {
		try {
			ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			DataOutputStream out = new DataOutputStream(bytes);
			out.writeInt(1); // version
			out.writeInt(mimes.size());
			for (int i = 0; i < mimes.size(); i++) {
				out.writeUTF(mimes.get(i));
				out.writeInt(data.get(i).length);
				out.write(data.get(i));
			}
			out.flush();
			return bytes.toByteArray();
		} catch (IOException e) {
			return new byte[0];
		}
	}

	static boolean unpack(byte[] packed, List<String> mimes, List<byte[]> data) {
		try {
			DataInputStream in = new DataInputStream(new java.io.ByteArrayInputStream(packed));
			if (in.readInt() != 1)
				return false;
			int n = in.readInt();
			if (n < 0 || n > 64)
				return false;
			for (int i = 0; i < n; i++) {
				String mime = in.readUTF();
				int len = in.readInt();
				if (len < 0 || len > MAX_CLIP_BYTES)
					return false;
				byte[] b = new byte[len];
				in.readFully(b);
				mimes.add(mime);
				data.add(b);
			}
			return true;
		} catch (IOException e) {
			return false;
		}
	}

	// ---- paste ----

	public ClipData getPrimaryClip() {
		// Native calls may wait for the main thread, so never make them while holding the lock.
		boolean isLocal = native_is_local();
		long gen;
		synchronized (ClipboardManager.class) {
			if (localClip != null && isLocal)
				return new ClipData(localClip);
			if (cachedGeneration == generation)
				return cachedClip == null ? null : new ClipData(cachedClip);
			gen = generation;
		}
		ClipData clip = readForeignClip();
		synchronized (ClipboardManager.class) {
			if (gen == generation) {
				cachedGeneration = gen;
				cachedClip = clip;
			}
		}
		return clip == null ? null : new ClipData(clip);
	}

	private ClipData readForeignClip() {
		String[] formats = native_formats();
		if (formats == null || formats.length == 0)
			return null;
		boolean hasPrivate = contains(formats, MIME_PRIVATE);
		String source = "host";
		if (contains(formats, MIME_PROFILE)) {
			byte[] p = native_read(new String[] {MIME_PROFILE}, 64, READ_TIMEOUT_MS);
			String id = p == null ? null : new String(p, StandardCharsets.UTF_8).trim();
			if (ATLStorage.isValidProfileId(id))
				source = id;
		}
		String preferred = preferredMime(formats);
		if (!pasteAllowed(source, preferred)) {
			Slog.i(TAG, "paste from " + source + " not allowed by the profile's rules");
			return null;
		}

		List<String> mimes = new ArrayList<>();
		List<byte[]> data = new ArrayList<>();
		if (hasPrivate) {
			byte[] packed = native_read(new String[] {MIME_PRIVATE}, MAX_CLIP_BYTES + (1 << 20), READ_TIMEOUT_MS);
			if (packed == null || !unpack(packed, mimes, data))
				return null;
		} else {
			String image = bestImageMime(formats);
			if (image != null) {
				byte[] b = native_read(new String[] {image}, MAX_CLIP_BYTES, READ_TIMEOUT_MS);
				if (b != null) {
					mimes.add(image);
					data.add(b);
				}
			}
			if (contains(formats, "text/uri-list")) {
				byte[] b = native_read(new String[] {"text/uri-list"}, 1 << 20, READ_TIMEOUT_MS);
				if (b != null) {
					mimes.add("text/uri-list");
					data.add(b);
				}
			}
			if (contains(formats, "text/html")) {
				byte[] b = native_read(new String[] {"text/html"}, 8 << 20, READ_TIMEOUT_MS);
				if (b != null) {
					mimes.add("text/html");
					data.add(b);
				}
			}
			for (String t : TEXT_MIMES) {
				if (contains(formats, t)) {
					byte[] b = native_read(TEXT_MIMES, 8 << 20, READ_TIMEOUT_MS);
					if (b != null) {
						mimes.add("text/plain");
						data.add(b);
					}
					break;
				}
			}
		}
		return toClipData(mimes, data);
	}

	private static ClipData toClipData(List<String> mimes, List<byte[]> data) {
		String text = null, html = null, uriList = null;
		String imageMime = null;
		byte[] image = null;
		for (int i = 0; i < mimes.size(); i++) {
			String m = mimes.get(i);
			if (m.startsWith("text/plain") && text == null)
				text = new String(data.get(i), StandardCharsets.UTF_8);
			else if (m.equals("text/html") && html == null)
				html = new String(data.get(i), StandardCharsets.UTF_8);
			else if (m.equals("text/uri-list") && uriList == null)
				uriList = new String(data.get(i), StandardCharsets.UTF_8);
			else if (m.startsWith("image/") && (image == null || m.equals("image/png") && !"image/png".equals(imageMime))) {
				imageMime = m;
				image = data.get(i);
			}
		}
		ArrayList<ClipData.Item> items = new ArrayList<>();
		List<String> types = new ArrayList<>();
		if (image != null) {
			File f = saveClipFile(image, imageMime);
			if (f != null) {
				items.add(new ClipData.Item(Uri.fromFile(f)));
				types.add(imageMime);
			}
		}
		if (uriList != null) {
			for (String line : uriList.split("\r?\n")) {
				line = line.trim();
				if (line.isEmpty() || line.startsWith("#"))
					continue;
				items.add(new ClipData.Item(Uri.parse(line)));
				if (!types.contains(ClipDescription.MIMETYPE_TEXT_URILIST))
					types.add(ClipDescription.MIMETYPE_TEXT_URILIST);
			}
		}
		if (text != null || html != null) {
			if (text == null)
				text = html.replaceAll("<[^>]*>", "");
			items.add(0, html != null ? new ClipData.Item(text, html) : new ClipData.Item(text));
			types.add(0, html != null ? ClipDescription.MIMETYPE_TEXT_HTML : ClipDescription.MIMETYPE_TEXT_PLAIN);
		}
		if (items.isEmpty())
			return null;
		ClipData clip = new ClipData("clipboard", types.toArray(new String[0]), items.get(0));
		for (int i = 1; i < items.size(); i++)
			clip.addItem(items.get(i));
		return clip;
	}

	private static File saveClipFile(byte[] bytes, String mime) {
		try {
			File dir = new File(cacheDir(), "clipboard");
			if (!dir.isDirectory() && !dir.mkdirs())
				return null;
			File[] old = dir.listFiles();
			if (old != null && old.length > 8) // keep the last few pastes readable
				for (File o : old)
					if (o.lastModified() < System.currentTimeMillis() - 10 * 60 * 1000)
						o.delete();
			String ext = ATLStorage.extensionFor(mime);
			File f;
			synchronized (ClipboardManager.class) {
				f = new File(dir, "clip-" + System.currentTimeMillis() + "-" + (fileCounter++) + (ext != null ? "." + ext : ""));
			}
			try (FileOutputStream out = new FileOutputStream(f)) {
				out.write(bytes);
			}
			return f;
		} catch (IOException e) {
			Slog.w(TAG, "cannot save pasted image: " + e);
			return null;
		}
	}

	private static File cacheDir() {
		try {
			ATLLoadedApp app = ATLLoadedApp.getPrimaryApplication();
			if (app != null && app.getApplication() != null)
				return app.getApplication().getCacheDir();
		} catch (Throwable t) {
			// fall through
		}
		return new File(System.getProperty("java.io.tmpdir", "/tmp"));
	}

	/**
	 * Same profile: allowed. Personal pasting from the host: allowed (ATL's behaviour
	 * before profiles, and what every shipped rule set allows). Anything else crossing a
	 * boundary asks the runtime service (atl.clipboard.paste); no service means refused.
	 * This can wait for the person's answer, which the service asks in its own window.
	 */
	static boolean pasteAllowed(String source, String mime) {
		String own = ATLStorage.profileId();
		if (own.equals(source))
			return true;
		boolean host = "host".equals(source);
		if (host && ATLStorage.PERSONAL.equals(own))
			return true;
		String decision = host
		    ? android.atl.ATLProfile.request("atl.clipboard.paste", null, null, true, "mime", mime == null ? "" : mime)
		    : android.atl.ATLProfile.request("atl.clipboard.paste", source, null, false, "mime", mime == null ? "" : mime);
		return "allow".equals(decision);
	}

	private static String preferredMime(String[] formats) {
		String image = bestImageMime(formats);
		if (image != null)
			return image;
		for (String t : TEXT_MIMES)
			if (contains(formats, t))
				return "text/plain";
		for (String f : formats)
			if (!f.equals(MIME_PROFILE) && !f.equals(MIME_PRIVATE))
				return f;
		return null;
	}

	private static String bestImageMime(String[] formats) {
		if (contains(formats, "image/png"))
			return "image/png";
		for (String f : formats)
			if (f.startsWith("image/"))
				return f;
		return null;
	}

	private static boolean contains(String[] arr, String s) {
		for (String a : arr)
			if (a.equals(s))
				return true;
		return false;
	}

	public ClipDescription getPrimaryClipDescription() {
		boolean isLocal = native_is_local();
		synchronized (ClipboardManager.class) {
			if (localClip != null && isLocal)
				return localClip.getDescription();
		}
		String[] formats = native_formats();
		if (formats == null || formats.length == 0)
			return null;
		List<String> types = new ArrayList<>();
		for (String f : formats) {
			if (f.equals(MIME_PROFILE) || f.equals(MIME_PRIVATE))
				continue;
			String t = f.startsWith("text/plain") || f.equals("UTF8_STRING") || f.equals("STRING") || f.equals("TEXT") ? ClipDescription.MIMETYPE_TEXT_PLAIN : f;
			if (!types.contains(t))
				types.add(t);
		}
		if (contains(formats, MIME_PRIVATE) && types.isEmpty())
			types.add(ClipDescription.MIMETYPE_UNKNOWN);
		return new ClipDescription("clipboard", types.toArray(new String[0]));
	}

	public boolean hasPrimaryClip() {
		String[] formats = native_formats();
		if (formats == null)
			return false;
		for (String f : formats)
			if (!f.equals(MIME_PROFILE))
				return true;
		return false;
	}

	public void addPrimaryClipChangedListener(OnPrimaryClipChangedListener what) {
		synchronized (listeners) {
			listeners.add(what);
		}
	}

	public void removePrimaryClipChangedListener(OnPrimaryClipChangedListener what) {
		synchronized (listeners) {
			listeners.remove(what);
		}
	}

	/** @deprecated Use {@link #getPrimaryClip()} instead. */
	public CharSequence getText() {
		ClipData clip = getPrimaryClip();
		if (clip != null && clip.getItemCount() > 0)
			return clip.getItemAt(0).coerceToText(null);
		return null;
	}

	/** @deprecated Use {@link #setPrimaryClip(ClipData)} instead. */
	public void setText(CharSequence text) {
		setPrimaryClip(ClipData.newPlainText(null, text == null ? "" : text));
	}

	/** @deprecated Use {@link #hasPrimaryClip()} instead. */
	public boolean hasText() {
		String[] formats = native_formats();
		if (formats == null)
			return false;
		if (contains(formats, MIME_PRIVATE))
			return true;
		for (String t : TEXT_MIMES)
			if (contains(formats, t))
				return true;
		return false;
	}

	void reportPrimaryClipChanged() {
		final ArrayList<OnPrimaryClipChangedListener> copy;
		synchronized (listeners) {
			copy = new ArrayList<>(listeners);
		}
		for (OnPrimaryClipChangedListener l : copy) {
			try {
				l.onPrimaryClipChanged();
			} catch (Throwable t) {
				Slog.w(TAG, "clip listener failed: " + t);
			}
		}
	}

	/** Called by the native side, on the main thread, when the desktop clipboard changes. */
	static void onNativeClipboardChanged(boolean local) {
		synchronized (ClipboardManager.class) {
			if (!local) {
				generation++;
				localClip = null;
			}
			cachedGeneration = -1;
			cachedClip = null;
		}
		final ClipboardManager cm = new ClipboardManager();
		if (Looper.myLooper() == Looper.getMainLooper()) {
			cm.reportPrimaryClipChanged();
		} else {
			new Handler(Looper.getMainLooper()).post(new Runnable() {
				@Override
				public void run() {
					cm.reportPrimaryClipChanged();
				}
			});
		}
	}

	private static native void native_init();
	private static native void native_set(String[] mimes, byte[][] data);
	private static native void native_clear();
	private static native boolean native_is_local();
	private static native String[] native_formats();
	private static native byte[] native_read(String[] mimes, int maxBytes, int timeoutMs);
}
