package android.webkit;

import android.atl.annotation.Export;
import android.content.Context;
import android.content.res.AssetManager;
import android.util.AttributeSet;
import android.util.Base64;
import android.view.MotionEvent;
import android.view.ViewGroup;

public class WebView extends ViewGroup {

	private WebViewClient webViewClient;
	private WebChromeClient webChromeClient;
	// remembered on the Java side so the navigation getters work when the WebKit widget is disabled
	private String currentUrl;
	private String currentTitle;
	private int currentProgress;

	public WebView(Context context) {
		this(context, null);
	}

	public WebView(Context context, AttributeSet attrs) {
		this(context, attrs, 0);
	}

	public WebView(Context context, AttributeSet attrs, int defStyleAttr) {
		super(context, attrs, defStyleAttr);
	}

	@Override
	public boolean onTouchEvent(MotionEvent event) {
		return native_gtkEventPropagation();
	}

	public WebSettings getSettings() {
		return new WebSettings();
	}

	public void setDownloadListener(DownloadListener downloadListener) {}

	public void setScrollBarStyle(int scrollBarStyle) {}

	public void setWebViewClient(WebViewClient webViewClient) {
		this.webViewClient = webViewClient;
	}

	// to be used by native code
	@Export
	void internalLoadChanged(int loadState, String url) {
		if (loadState == /*WEBKIT_LOAD_STARTED*/ 0 && webViewClient != null) {
			webViewClient.onPageStarted(this, url);
		} else if (loadState == /*WEBKIT_LOAD_FINISHED*/ 3 && webViewClient != null) {
			webViewClient.onPageFinished(this, url);
		}
	}

	@Export
	boolean internalShouldOverrideUrlLoading(String url) {
		if (webViewClient != null)
			return webViewClient.shouldOverrideUrlLoading(this, url);
		else
			return false;
	}

	public void setVerticalScrollBarEnabled(boolean enabled) {}
	public void setVerticalScrollbarOverlay(boolean overlay) {}
	public void setInitialScale(int scaleInPercent) {}

	public void addJavascriptInterface(Object object, String name) {
		// HACK: directly call onRenderingDone for OctoDroid, as the javascript interface is not implemented yet
		if (object.getClass().getName().startsWith("com.gh4a") && "NativeClient".equals(name)) {
			try {
				object.getClass().getMethod("onRenderingDone").invoke(object);
			} catch (ReflectiveOperationException e) {
				e.printStackTrace();
			}
		}
	}

	public void setWebChromeClient(WebChromeClient client) {
		this.webChromeClient = client;
	}

	@Export
	void internalProgressChanged(int progress) {
		currentProgress = progress;
		if (webChromeClient != null)
			webChromeClient.onProgressChanged(this, progress);
	}

	@Export
	void internalTitleChanged(String title) {
		currentTitle = title;
		if (webChromeClient != null)
			webChromeClient.onReceivedTitle(this, title);
	}

	public String getUrl() {
		String url = native_getUrl(widget);
		return url != null ? url : currentUrl;
	}

	public String getOriginalUrl() {
		return getUrl();
	}

	public String getTitle() {
		String title = native_getTitle(widget);
		return title != null ? title : currentTitle;
	}

	public int getProgress() {
		return currentProgress;
	}

	public boolean canGoBack() {
		return native_canGoBack(widget);
	}

	public boolean canGoForward() {
		return native_canGoForward(widget);
	}

	public void goBack() {
		native_goBack(widget);
	}

	public void goForward() {
		native_goForward(widget);
	}

	public void reload() {
		native_reload(widget);
	}

	public void removeAllViews() {}

	public void destroy() {}

	public void loadDataWithBaseURL(String baseUrl, String data, String mimeType, String encoding, String historyUrl) {
		if ("base64".equals(encoding)) {
			data = new String(Base64.decode(data, 0));
		}
		if (mimeType != null && mimeType.contains(";")) {
			mimeType = mimeType.substring(0, mimeType.indexOf(";"));
		}
		// webkit doesn't allow overwriting the file:// uri scheme. So we replace it with the android-asset:// scheme
		data = data.replace("file:///android_asset/", "android-asset:///assets/");
		currentUrl = baseUrl;
		native_loadDataWithBaseURL(widget, baseUrl, data, mimeType, encoding);
	}

	public void loadUrl(String url) {
		if (url.startsWith("javascript:")) {
			System.out.println("loadUrl: " + url + " - not implemented yet");
			return;
		}
		// webkit doesn't allow overwriting the file:// uri scheme. So we replace it with the android-asset:// scheme
		url = url.replace("file:///android_asset/", "android-asset:///assets/");
		currentUrl = url;
		native_loadUrl(widget, url);
	}

	public void stopLoading() {
		native_stopLoading(widget);
	}

	// to be used by native code
	@Export
	AssetManager internalGetAssetManager() {
		return getContext().getResources().getAssets();
	}

	public void onPause() {}

	public void onResume() {}

	public boolean isPaused() {
		return false;
	}

	public void resumeTimers() {}

	public void loadData(String data, String mimeType, String encoding) {
		loadDataWithBaseURL("about:blank", data, mimeType, encoding, "about:blank");
	}

	public void evaluateJavascript(String script, ValueCallback resultCallback) {}

	public static void setWebContentsDebuggingEnabled(boolean enabled) {}

	public void clearFormData() {}

	public void clearHistory() {}

	public void clearMatches() {}

	public void clearSslPreferences() {}

	public void clearCache(boolean includeDiskFiles) {}

	/**
	 * ATL's WebView provider is the WebKit-backed framework implementation,
	 * loaded from api-impl.jar on the runtime class path. Return that actual
	 * loader, rather than impersonating a Chromium provider.
	 */
	public static ClassLoader getWebViewClassLoader() {
		ClassLoader loader = WebView.class.getClassLoader();
		return loader != null ? loader : ClassLoader.getSystemClassLoader();
	}

	// directly accessed by androidx WebViewGlueCommunicator to get ClassLoader
	private static Object getFactory() {
		return new Object();
	}

	public void removeJavascriptInterface(String name) {}

	@Override
	protected native long native_constructor(Context context, AttributeSet attrs);
	private native void native_loadDataWithBaseURL(long widget, String baseUrl, String data, String mimeType, String encoding);
	private native void native_loadUrl(long widget, String url);
	private native String native_getUrl(long widget);
	private native String native_getTitle(long widget);
	private native boolean native_canGoBack(long widget);
	private native boolean native_canGoForward(long widget);
	private native void native_goBack(long widget);
	private native void native_goForward(long widget);
	private native void native_reload(long widget);
	private native void native_stopLoading(long widget);
}
