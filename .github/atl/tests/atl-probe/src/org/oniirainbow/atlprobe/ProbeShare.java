// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Sharing checks (tracker #1019 piece P11, doc/Profiles.md "Shared storage", "Folder
 * grants", "Clipboard"): text and image clipboard round trips through the desktop
 * clipboard, MediaStore answering from a granted folder but not an ungranted one, and
 * saving a new image through MediaStore into the profile's shared storage.
 */
final class ProbeShare {
	private ProbeShare() {}

	static final String PNG_1X1 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==";

	static byte[] png() {
		return Base64.decode(PNG_1X1, Base64.DEFAULT);
	}

	static byte[] readAll(InputStream in) throws Exception {
		try {
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			byte[] buf = new byte[8192];
			int n;
			while ((n = in.read(buf)) > 0)
				out.write(buf, 0, n);
			return out.toByteArray();
		} finally {
			in.close();
		}
	}

	/**
	 * Makes the next paste read back from the desktop clipboard instead of returning the
	 * clip this process holds, so the check covers the GDK side. ATL only.
	 */
	static String forgetLocalClip() {
		try {
			Field f = ClipboardManager.class.getDeclaredField("localClip");
			f.setAccessible(true);
			f.set(null, null);
			return null;
		} catch (Throwable t) {
			return "SKIP:not ATL's ClipboardManager (" + t.getClass().getSimpleName() + ")";
		}
	}

	/** Runs r on its own thread and fails if it takes longer than seconds. */
	static String withTimeout(int seconds, final ProbeActivity.Check r) throws Throwable {
		final AtomicReference<Object> result = new AtomicReference<Object>();
		final CountDownLatch done = new CountDownLatch(1);
		Thread t = new Thread(new Runnable() {
			public void run() {
				try {
					result.set(r.run());
				} catch (Throwable e) {
					result.set(e);
				} finally {
					done.countDown();
				}
			}
		}, "probe-share");
		t.setDaemon(true);
		t.start();
		if (!done.await(seconds, TimeUnit.SECONDS))
			return "FAIL:no answer in " + seconds + " s";
		Object o = result.get();
		if (o instanceof Throwable)
			throw (Throwable) o;
		return (String) o;
	}

	static void run(final ProbeActivity a) {
		final ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
		final ContentResolver resolver = a.getContentResolver();

		a.check("share_clipboard_text", new ProbeActivity.Check() {
			public String run() throws Throwable {
				return withTimeout(10, new ProbeActivity.Check() {
					public String run() throws Throwable {
						String text = "atl-probe clip " + System.currentTimeMillis();
						cm.setPrimaryClip(ClipData.newPlainText("probe", text));
						String skip = forgetLocalClip();
						if (skip != null)
							return skip;
						ClipData clip = cm.getPrimaryClip();
						if (clip == null || clip.getItemCount() == 0)
							return "FAIL:nothing read back from the desktop clipboard";
						CharSequence got = clip.getItemAt(0).coerceToText(a);
						return text.contentEquals(got) ? "text read back through the desktop clipboard" : "FAIL:read back \"" + got + "\"";
					}
				});
			}
		});

		a.check("share_clipboard_image", new ProbeActivity.Check() {
			public String run() throws Throwable {
				return withTimeout(10, new ProbeActivity.Check() {
					public String run() throws Throwable {
						byte[] png = png();
						File f = new File(a.getCacheDir(), "probe-clip.png");
						try (FileOutputStream out = new FileOutputStream(f)) {
							out.write(png);
						}
						cm.setPrimaryClip(ClipData.newUri(resolver, "probe image", Uri.fromFile(f)));
						String skip = forgetLocalClip();
						if (skip != null)
							return skip;
						ClipData clip = cm.getPrimaryClip();
						if (clip == null)
							return "FAIL:nothing read back from the desktop clipboard";
						for (int i = 0; i < clip.getItemCount(); i++) {
							Uri u = clip.getItemAt(i).getUri();
							if (u == null)
								continue;
							byte[] got = readAll(resolver.openInputStream(u));
							if (Arrays.equals(png, got))
								return "image read back through the desktop clipboard (" + got.length + " bytes)";
							return "FAIL:image differs (" + got.length + " bytes, " + u + ")";
						}
						return "FAIL:no image item in " + clip;
					}
				});
			}
		});

		a.check("share_grant_media", new ProbeActivity.Check() {
			public String run() throws Throwable {
				File appData = new File(a.getApplicationInfo().dataDir);
				File base = appData.getParentFile();
				File host = new File(appData, "probe-host");
				File granted = new File(host, "Granted");
				File ungranted = new File(host, "Ungranted");
				granted.mkdirs();
				ungranted.mkdirs();
				final byte[] png = png();
				try (FileOutputStream out = new FileOutputStream(new File(granted, "granted.png"))) {
					out.write(png);
				}
				try (FileOutputStream out = new FileOutputStream(new File(ungranted, "ungranted.png"))) {
					out.write(png);
				}
				File registry = new File(base, "_registry_");
				registry.mkdirs();
				File grants = new File(registry, a.getPackageName() + ".folders.json");
				String json = "{\"version\":1,\"folders\":[{\"name\":\"ProbeGrant\",\"path\":\"" + granted.getAbsolutePath().replace("\\", "\\\\").replace("\"", "\\\"") + "\",\"writable\":false}]}";
				try (FileOutputStream out = new FileOutputStream(grants)) {
					out.write(json.getBytes("UTF-8"));
				}
				Thread.sleep(2100); // past MediaStore's rescan interval
				try {
					return withTimeout(15, new ProbeActivity.Check() {
						public String run() throws Throwable {
							Cursor c = resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
							    new String[] {"_id", "_data", "relative_path", "bucket_display_name"}, null, null, "_display_name ASC");
							if (c == null)
								return "FAIL:query returned null";
							long id = -1;
							String rel = null;
							boolean sawUngranted = false;
							try {
								while (c.moveToNext()) {
									String data = c.getString(1);
									if (data != null && data.endsWith("/Granted/granted.png")) {
										id = c.getLong(0);
										rel = c.getString(2);
									}
									if (data != null && data.contains("/Ungranted/"))
										sawUngranted = true;
								}
							} finally {
								c.close();
							}
							if (sawUngranted)
								return "FAIL:an ungranted folder is visible";
							if (id < 0)
								return "FAIL:granted folder not visible";
							if (!"ProbeGrant/".equals(rel))
								return "FAIL:relative_path=" + rel;
							Uri item = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, String.valueOf(id));
							byte[] got = readAll(resolver.openInputStream(item));
							if (!Arrays.equals(png, got))
								return "FAIL:granted file reads back differently";
							try {
								OutputStream o = resolver.openOutputStream(item);
								if (o != null) {
									o.close();
									return "FAIL:a read-only grant opened for writing";
								}
							} catch (java.io.FileNotFoundException expected) {
								// read-only grant
							}
							return "granted folder visible and read-only, ungranted folder absent";
						}
					});
				} finally {
					grants.delete();
				}
			}
		});

		a.check("share_mediastore_insert", new ProbeActivity.Check() {
			public String run() throws Throwable {
				return withTimeout(15, new ProbeActivity.Check() {
					public String run() throws Throwable {
						ContentValues v = new ContentValues();
						v.put(MediaStore.MediaColumns.DISPLAY_NAME, "atl-probe-insert.png");
						v.put(MediaStore.MediaColumns.MIME_TYPE, "image/png");
						v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/ATLProbe/");
						v.put(MediaStore.MediaColumns.IS_PENDING, 1);
						Uri item = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
						if (item == null)
							return "FAIL:insert returned null";
						OutputStream out = resolver.openOutputStream(item);
						if (out == null)
							return "FAIL:cannot open " + item + " for writing";
						out.write(png());
						out.close();
						ContentValues done = new ContentValues();
						done.put(MediaStore.MediaColumns.IS_PENDING, 0);
						if (resolver.update(item, done, null, null) != 1)
							return "FAIL:update of is_pending failed";
						Cursor c = resolver.query(item, new String[] {"_data", "_size", "relative_path"}, null, null, null);
						if (c == null || !c.moveToFirst())
							return "FAIL:inserted item not found";
						String data = c.getString(0);
						long size = c.getLong(1);
						String rel = c.getString(2);
						c.close();
						int deleted = resolver.delete(item, null, null);
						if (data == null || !data.contains("/storage/Pictures/ATLProbe/"))
							return "FAIL:saved at " + data;
						if (size != png().length)
							return "FAIL:size " + size;
						if (deleted != 1)
							return "FAIL:delete returned " + deleted;
						return "saved in shared storage as " + rel + ", then deleted";
					}
				});
			}
		});
	}
}
