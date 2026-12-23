package android.provider;

import android.content.ContentResolver;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.IOException;

/**
 * Public MediaStore constants and helpers. ATL answers content://media/ from the
 * profile's shared storage and this app's folder grants (android.atl.ATLMediaContentProvider,
 * tracker#1019 section 4.6).
 */
public class MediaStore {

	public static final String AUTHORITY = "media";
	public static final Uri AUTHORITY_URI = Uri.parse("content://" + AUTHORITY);

	public static final String VOLUME_INTERNAL = "internal";
	public static final String VOLUME_EXTERNAL = "external";
	public static final String VOLUME_EXTERNAL_PRIMARY = "external_primary";

	public static final String ACTION_IMAGE_CAPTURE = "android.media.action.IMAGE_CAPTURE";
	public static final String ACTION_IMAGE_CAPTURE_SECURE = "android.media.action.IMAGE_CAPTURE_SECURE";
	public static final String ACTION_VIDEO_CAPTURE = "android.media.action.VIDEO_CAPTURE";
	public static final String ACTION_PICK_IMAGES = "android.provider.action.PICK_IMAGES";
	public static final String INTENT_ACTION_STILL_IMAGE_CAMERA = "android.media.action.STILL_IMAGE_CAMERA";
	public static final String INTENT_ACTION_VIDEO_CAMERA = "android.media.action.VIDEO_CAMERA";
	public static final String INTENT_ACTION_MEDIA_SEARCH = "android.intent.action.MEDIA_SEARCH";
	public static final String EXTRA_OUTPUT = "output";
	public static final String EXTRA_PICK_IMAGES_MAX = "android.provider.extra.PICK_IMAGES_MAX";
	public static final String EXTRA_SIZE_LIMIT = "android.intent.extra.sizeLimit";
	public static final String EXTRA_DURATION_LIMIT = "android.intent.extra.durationLimit";
	public static final String EXTRA_VIDEO_QUALITY = "android.intent.extra.videoQuality";
	public static final String UNKNOWN_STRING = "<unknown>";

	public static Uri getMediaScannerUri() {
		return Uri.parse("content://media/none/media_scanner");
	}

	public static String getVersion(android.content.Context context) {
		return "atl-1";
	}

	public static String getVersion(android.content.Context context, String volumeName) {
		return "atl-1";
	}

	public static long getGeneration(android.content.Context context, String volumeName) {
		return 0;
	}

	public static java.util.Set<String> getExternalVolumeNames(android.content.Context context) {
		java.util.Set<String> names = new java.util.HashSet<>();
		names.add(VOLUME_EXTERNAL_PRIMARY);
		return names;
	}

	public static String getVolumeName(Uri uri) {
		java.util.List<String> segments = uri.getPathSegments();
		return segments.isEmpty() ? VOLUME_EXTERNAL : segments.get(0);
	}

	public static Uri setRequireOriginal(Uri uri) {
		return uri;
	}

	public static Uri getMediaUri(android.content.Context context, Uri documentUri) {
		return documentUri;
	}

	public static Uri getDocumentUri(android.content.Context context, Uri mediaUri) {
		return mediaUri;
	}

	public static boolean canManageMedia(android.content.Context context) {
		return false;
	}

	static Uri collection(String volumeName, String path) {
		if (volumeName == null)
			volumeName = VOLUME_EXTERNAL;
		return Uri.parse("content://" + AUTHORITY + "/" + volumeName + "/" + path);
	}

	/** Columns every media item has. */
	public interface MediaColumns extends BaseColumns {
		String DATA = "_data";
		String SIZE = "_size";
		String DISPLAY_NAME = "_display_name";
		String TITLE = "title";
		String DATE_ADDED = "date_added";
		String DATE_MODIFIED = "date_modified";
		String DATE_TAKEN = "datetaken";
		String DATE_EXPIRES = "date_expires";
		String MIME_TYPE = "mime_type";
		String WIDTH = "width";
		String HEIGHT = "height";
		String ORIENTATION = "orientation";
		String DURATION = "duration";
		String BUCKET_ID = "bucket_id";
		String BUCKET_DISPLAY_NAME = "bucket_display_name";
		String RELATIVE_PATH = "relative_path";
		String VOLUME_NAME = "volume_name";
		String IS_PENDING = "is_pending";
		String IS_TRASHED = "is_trashed";
		String IS_FAVORITE = "is_favorite";
		String IS_DOWNLOAD = "is_download";
		String OWNER_PACKAGE_NAME = "owner_package_name";
		String DOCUMENT_ID = "document_id";
		String INSTANCE_ID = "instance_id";
		String ARTIST = "artist";
		String ALBUM = "album";
		String ALBUM_ARTIST = "album_artist";
		String COMPOSER = "composer";
		String GENRE = "genre";
		String RESOLUTION = "resolution";
		String GENERATION_ADDED = "generation_added";
		String GENERATION_MODIFIED = "generation_modified";
	}

	public static final class Files {

		public interface FileColumns extends MediaColumns {
			String MEDIA_TYPE = "media_type";
			String PARENT = "parent";
			int MEDIA_TYPE_NONE = 0;
			int MEDIA_TYPE_IMAGE = 1;
			int MEDIA_TYPE_AUDIO = 2;
			int MEDIA_TYPE_VIDEO = 3;
			int MEDIA_TYPE_PLAYLIST = 4;
			int MEDIA_TYPE_SUBTITLE = 5;
			int MEDIA_TYPE_DOCUMENT = 6;
		}

		public static Uri getContentUri(String volumeName) {
			return collection(volumeName, "file");
		}

		public static Uri getContentUri(String volumeName, long rowId) {
			return getContentUri(volumeName).buildUpon().appendPath(String.valueOf(rowId)).build();
		}
	}

	public interface DownloadColumns extends MediaColumns {
		String DOWNLOAD_URI = "download_uri";
		String REFERER_URI = "referer_uri";
	}

	public static final class Downloads implements DownloadColumns {

		public static final Uri INTERNAL_CONTENT_URI = getContentUri(VOLUME_INTERNAL);
		public static final Uri EXTERNAL_CONTENT_URI = getContentUri(VOLUME_EXTERNAL);
		public static final String CONTENT_TYPE = "vnd.android.cursor.dir/download";

		public static Uri getContentUri(String volumeName) {
			return collection(volumeName, "downloads");
		}

		public static Uri getContentUri(String volumeName, long id) {
			return getContentUri(volumeName).buildUpon().appendPath(String.valueOf(id)).build();
		}
	}

	public static final class Images {

		public interface ImageColumns extends MediaColumns {
			String DESCRIPTION = "description";
			String PICASA_ID = "picasa_id";
			String IS_PRIVATE = "isprivate";
			String LATITUDE = "latitude";
			String LONGITUDE = "longitude";
			String MINI_THUMB_MAGIC = "mini_thumb_magic";
		}

		public static final class Media implements ImageColumns {

			public static final Uri EXTERNAL_CONTENT_URI = Uri.parse("content://media/external/images/media");
			public static final Uri INTERNAL_CONTENT_URI = Uri.parse("content://media/internal/images/media");
			public static final String CONTENT_TYPE = "vnd.android.cursor.dir/image";
			public static final String DEFAULT_SORT_ORDER = BUCKET_DISPLAY_NAME;

			public static Uri getContentUri(String volumeName) {
				return collection(volumeName, "images/media");
			}

			public static Uri getContentUri(String volumeName, long id) {
				return getContentUri(volumeName).buildUpon().appendPath(String.valueOf(id)).build();
			}

			public static Cursor query(ContentResolver cr, Uri uri, String[] projection) {
				return cr.query(uri, projection, null, null, DEFAULT_SORT_ORDER);
			}

			public static Bitmap getBitmap(ContentResolver cr, Uri url) throws IOException {
				try (ParcelFileDescriptor fd = cr.openFileDescriptor(url, "r")) {
					if (fd == null)
						throw new IOException("cannot open " + url);
					return BitmapFactory.decodeFileDescriptor(fd.getFileDescriptor());
				}
			}
		}

		public static class Thumbnails {

			public static final Uri EXTERNAL_CONTENT_URI = Uri.parse("content://media/external/images/media");
			public static final int MINI_KIND = 1;
			public static final int FULL_SCREEN_KIND = 2;
			public static final int MICRO_KIND = 3;

			public static Cursor queryMiniThumbnail(ContentResolver contentResolver, long id, int kind, String[] projection) {
				return null;
			}

			public static Bitmap getThumbnail(ContentResolver contentResolver, long imageId, long groupId, int kind, BitmapFactory.Options options) throws IOException {
				Uri uri = Media.EXTERNAL_CONTENT_URI.buildUpon().appendPath(String.valueOf(imageId)).build();
				try (ParcelFileDescriptor fd = contentResolver.openFileDescriptor(uri, "r")) {
					return BitmapFactory.decodeFileDescriptor(fd.getFileDescriptor(), null, options);
				}
			}

			public static Bitmap getThumbnail(ContentResolver contentResolver, long imageId, int kind, BitmapFactory.Options options) throws IOException {
				return getThumbnail(contentResolver, imageId, 0, kind, options);
			}
		}
	}

	public static final class Video {

		public interface VideoColumns extends MediaColumns {
			String DESCRIPTION = "description";
			String CATEGORY = "category";
			String TAGS = "tags";
			String LANGUAGE = "language";
		}

		public static final class Media implements VideoColumns {

			public static final Uri EXTERNAL_CONTENT_URI = Uri.parse("content://media/external/video/media");
			public static final Uri INTERNAL_CONTENT_URI = Uri.parse("content://media/internal/video/media");
			public static final String CONTENT_TYPE = "vnd.android.cursor.dir/video";
			public static final String DEFAULT_SORT_ORDER = TITLE;

			public static Uri getContentUri(String volumeName) {
				return collection(volumeName, "video/media");
			}

			public static Uri getContentUri(String volumeName, long id) {
				return getContentUri(volumeName).buildUpon().appendPath(String.valueOf(id)).build();
			}
		}

		public static class Thumbnails {

			public static final Uri EXTERNAL_CONTENT_URI = Uri.parse("content://media/external/video/media");
			public static final int MINI_KIND = 1;
			public static final int FULL_SCREEN_KIND = 2;
			public static final int MICRO_KIND = 3;

			public static Bitmap getThumbnail(ContentResolver contentResolver, long videoId, int kind, BitmapFactory.Options options) throws IOException {
				Uri uri = Media.EXTERNAL_CONTENT_URI.buildUpon().appendPath(String.valueOf(videoId)).build();
				try (ParcelFileDescriptor fd = contentResolver.openFileDescriptor(uri, "r")) {
					return BitmapFactory.decodeFileDescriptor(fd.getFileDescriptor(), null, options);
				}
			}
		}
	}

	public static final class Audio {

		public interface AudioColumns extends MediaColumns {
			String IS_MUSIC = "is_music";
			String IS_RINGTONE = "is_ringtone";
			String IS_ALARM = "is_alarm";
			String IS_NOTIFICATION = "is_notification";
			String IS_PODCAST = "is_podcast";
			String TRACK = "track";
			String YEAR = "year";
			String ARTIST_ID = "artist_id";
			String ALBUM_ID = "album_id";
		}

		public static final class Media implements AudioColumns {

			public static final Uri EXTERNAL_CONTENT_URI = Uri.parse("content://media/external/audio/media");
			public static final Uri INTERNAL_CONTENT_URI = Uri.parse("content://media/internal/audio/media");
			public static final String CONTENT_TYPE = "vnd.android.cursor.dir/audio";
			public static final String DEFAULT_SORT_ORDER = TITLE;

			public static Uri getContentUri(String volumeName) {
				return collection(volumeName, "audio/media");
			}

			public static Uri getContentUri(String volumeName, long id) {
				return getContentUri(volumeName).buildUpon().appendPath(String.valueOf(id)).build();
			}

			public static Uri getContentUriForPath(String path) {
				return EXTERNAL_CONTENT_URI;
			}
		}

		public static class Artists {
			public static final Uri EXTERNAL_CONTENT_URI = Uri.parse("content://media/external/audio/artists");

			public static Uri getContentUri(String volumeName) {
				return collection(volumeName, "audio/artists");
			}
		}

		public static class Albums {
			public static final Uri EXTERNAL_CONTENT_URI = Uri.parse("content://media/external/audio/albums");

			public static Uri getContentUri(String volumeName) {
				return collection(volumeName, "audio/albums");
			}
		}

		public static class Genres {
			public static final Uri EXTERNAL_CONTENT_URI = Uri.parse("content://media/external/audio/genres");

			public static Uri getContentUri(String volumeName) {
				return collection(volumeName, "audio/genres");
			}
		}

		public static class Playlists {
			public static final Uri EXTERNAL_CONTENT_URI = Uri.parse("content://media/external/audio/playlists");

			public static Uri getContentUri(String volumeName) {
				return collection(volumeName, "audio/playlists");
			}
		}
	}
}
