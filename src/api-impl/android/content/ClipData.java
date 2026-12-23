package android.content;

import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

/**
 * Clipboard and drag-and-drop data: a label, the MIME types it can be read as, and
 * one or more items (text, HTML, an intent or a URI). Same API as Android's.
 */
public class ClipData {

	public static class Item {
		final CharSequence mText;
		final String mHtmlText;
		final Intent mIntent;
		Uri mUri;

		public Item(CharSequence text) {
			this(text, null, null, null);
		}

		public Item(CharSequence text, String htmlText) {
			this(text, htmlText, null, null);
		}

		public Item(Intent intent) {
			this(null, null, intent, null);
		}

		public Item(Uri uri) {
			this(null, null, null, uri);
		}

		public Item(CharSequence text, Intent intent, Uri uri) {
			this(text, null, intent, uri);
		}

		public Item(CharSequence text, String htmlText, Intent intent, Uri uri) {
			if (htmlText != null && text == null)
				throw new IllegalArgumentException("Plain text must be supplied if HTML text is supplied");
			mText = text;
			mHtmlText = htmlText;
			mIntent = intent;
			mUri = uri;
		}

		public CharSequence getText() {
			return mText;
		}

		public String getHtmlText() {
			return mHtmlText;
		}

		public Intent getIntent() {
			return mIntent;
		}

		public Uri getUri() {
			return mUri;
		}

		/**
		 * The item as text: its text, else the contents of a text URI, else the URI or
		 * intent written out.
		 */
		public CharSequence coerceToText(Context context) {
			if (mText != null)
				return mText;
			if (mUri != null) {
				String fromStream = readTextUri(context, mUri);
				if (fromStream != null)
					return fromStream;
				return mUri.toString();
			}
			if (mIntent != null)
				return mIntent.toString();
			return "";
		}

		public CharSequence coerceToStyledText(Context context) {
			return coerceToText(context);
		}

		public String coerceToHtmlText(Context context) {
			if (mHtmlText != null)
				return mHtmlText;
			CharSequence text = coerceToText(context);
			if (text == null)
				return null;
			String s = text.toString().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
			return s;
		}

		private static String readTextUri(Context context, Uri uri) {
			if (!"content".equals(uri.getScheme()) && !"file".equals(uri.getScheme()))
				return null;
			try {
				ContentResolver resolver = context != null ? context.getContentResolver() : new ContentResolver();
				String type = resolver.getType(uri);
				if (type == null || !type.startsWith("text/"))
					return null;
				try (InputStream in = resolver.openInputStream(uri)) {
					if (in == null)
						return null;
					ByteArrayOutputStream out = new ByteArrayOutputStream();
					byte[] buf = new byte[8192];
					int n;
					while ((n = in.read(buf)) > 0 && out.size() < (1 << 20))
						out.write(buf, 0, n);
					return new String(out.toByteArray(), StandardCharsets.UTF_8);
				}
			} catch (Exception e) {
				return null;
			}
		}

		@Override
		public String toString() {
			return "ClipData.Item { " + (mHtmlText != null ? "H:" + mHtmlText : mText != null ? "T:" + mText : mUri != null ? "U:" + mUri : mIntent != null ? "I:" + mIntent : "NULL") + " }";
		}
	}

	final CharSequence mLabel;
	final String[] mMimeTypes;
	final ArrayList<Item> mItems = new ArrayList<>();
	final ClipDescription mDescription;

	public ClipData(CharSequence label, String[] mimeTypes, Item item) {
		if (mimeTypes == null)
			throw new NullPointerException("mimeTypes is null");
		mLabel = label;
		mMimeTypes = mimeTypes.clone();
		mDescription = new ClipDescription(label, mMimeTypes);
		if (item == null)
			throw new NullPointerException("item is null");
		mItems.add(item);
	}

	public ClipData(ClipDescription description, Item item) {
		this(description, singleton(item));
	}

	public ClipData(ClipDescription description, ArrayList<Item> items) {
		if (items == null)
			throw new NullPointerException("item is null");
		mDescription = description;
		mLabel = null;
		mMimeTypes = guessMimeTypes(items);
		mItems.addAll(items);
	}

	public ClipData(ClipData other) {
		mLabel = other.mLabel;
		mMimeTypes = other.mMimeTypes.clone();
		mDescription = other.mDescription;
		mItems.addAll(other.mItems);
	}

	private static ArrayList<Item> singleton(Item item) {
		if (item == null)
			throw new NullPointerException("item is null");
		ArrayList<Item> items = new ArrayList<>();
		items.add(item);
		return items;
	}

	private static String[] guessMimeTypes(ArrayList<Item> items) {
		ArrayList<String> types = new ArrayList<>();
		for (Item it : items) {
			String t = it.mHtmlText != null ? ClipDescription.MIMETYPE_TEXT_HTML
			         : it.mText != null    ? ClipDescription.MIMETYPE_TEXT_PLAIN
			         : it.mUri != null     ? ClipDescription.MIMETYPE_TEXT_URILIST
			         : it.mIntent != null  ? ClipDescription.MIMETYPE_TEXT_INTENT
			                               : null;
			if (t != null && !types.contains(t))
				types.add(t);
		}
		return types.toArray(new String[0]);
	}

	public static ClipData newPlainText(CharSequence label, CharSequence text) {
		return new ClipData(label, new String[] {ClipDescription.MIMETYPE_TEXT_PLAIN}, new Item(text));
	}

	public static ClipData newHtmlText(CharSequence label, CharSequence text, String htmlText) {
		return new ClipData(label, new String[] {ClipDescription.MIMETYPE_TEXT_HTML}, new Item(text, htmlText));
	}

	public static ClipData newIntent(CharSequence label, Intent intent) {
		return new ClipData(label, new String[] {ClipDescription.MIMETYPE_TEXT_INTENT}, new Item(intent));
	}

	public static ClipData newUri(ContentResolver resolver, CharSequence label, Uri uri) {
		return new ClipData(label, mimeTypesFor(resolver, uri), new Item(uri));
	}

	public static ClipData newRawUri(CharSequence label, Uri uri) {
		return new ClipData(label, new String[] {ClipDescription.MIMETYPE_TEXT_URILIST}, new Item(uri));
	}

	private static String[] mimeTypesFor(ContentResolver resolver, Uri uri) {
		String type = null;
		try {
			if (resolver != null && "content".equals(uri.getScheme()))
				type = resolver.getType(uri);
			else if ("file".equals(uri.getScheme()) && uri.getPath() != null)
				type = android.atl.ATLStorage.mimeTypeFor(uri.getPath());
		} catch (Exception e) {
			type = null;
		}
		if (type == null || type.startsWith("vnd.android.cursor.") || "application/octet-stream".equals(type))
			return new String[] {ClipDescription.MIMETYPE_TEXT_URILIST};
		return new String[] {type};
	}

	public ClipDescription getDescription() {
		return mDescription;
	}

	public void addItem(Item item) {
		if (item == null)
			throw new NullPointerException("item is null");
		mItems.add(item);
	}

	public void addItem(ContentResolver resolver, Item item) {
		addItem(item);
	}

	public android.graphics.Bitmap getIcon() {
		return null;
	}

	public Item getItemAt(int index) {
		return mItems.get(index);
	}

	public int getItemCount() {
		return mItems.size();
	}

	/** @hide Label given when the clip was made, or null. */
	public CharSequence atlGetLabel() {
		return mLabel;
	}

	/** @hide The MIME types given when the clip was made. */
	public String[] atlGetMimeTypes() {
		return mMimeTypes.clone();
	}

	@Override
	public String toString() {
		return "ClipData { " + mItems + " }";
	}
}
