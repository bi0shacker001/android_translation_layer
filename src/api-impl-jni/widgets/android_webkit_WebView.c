#include <gio/gunixinputstream.h>
#include <gtk/gtk.h>
#include <webkit/webkit.h>

#include <androidfw/androidfw_c_api.h>

#include "../defines.h"
#include "../util.h"

#include "../AssetInputStream.h"
#include "WrapperWidget.h"

#include "../generated_headers/android_content_Context.h"
#include "../generated_headers/android_view_View.h"
#include "../generated_headers/android_webkit_WebView.h"


/*
 * The WebKit widget is created only for apps that use WebView for its intended purpose: apps on the
 * built-in list, apps in the user's ~/.config/atl/webview-allowlist (one package name per line), or
 * everything if ATL_UGLY_ENABLE_WEBVIEW is set. For all other apps WebView stays a plain View, which
 * avoids spending resources on WebViews used only for ads and fingerprinting.
 */
static const char *const webview_builtin_allowlist[] = {
	"de.baumann.browser",
	"org.wikipedia",
	"com.fsck.k9",
	"im.vector.app",
	"org.tasks",
	NULL,
};

static gboolean webview_enabled = FALSE;

static gboolean package_in_user_allowlist(const char *package_name)
{
	g_autofree char *path = g_build_filename(g_get_user_config_dir(), "atl", "webview-allowlist", NULL);
	g_autofree char *contents = NULL;
	if (!g_file_get_contents(path, &contents, NULL, NULL))
		return FALSE;
	g_auto(GStrv) lines = g_strsplit(contents, "\n", -1);
	for (int i = 0; lines[i]; i++) {
		char *line = g_strstrip(lines[i]);
		if (*line && *line != '#' && strcmp(line, package_name) == 0)
			return TRUE;
	}
	return FALSE;
}

static gboolean webview_enabled_for(JNIEnv *env, jobject context)
{
	const char *reason = NULL;
	const char *package_name = NULL;
	jstring package_jstr = context ? J__Context__getPackageName(env, context) : NULL;
	if (package_jstr)
		package_name = _CSTRING(package_jstr);

	if (getenv("ATL_UGLY_ENABLE_WEBVIEW")) {
		reason = "ATL_UGLY_ENABLE_WEBVIEW is set";
	} else if (package_name) {
		for (int i = 0; webview_builtin_allowlist[i]; i++)
			if (strcmp(webview_builtin_allowlist[i], package_name) == 0)
				reason = "built-in allow-list";
		if (!reason && package_in_user_allowlist(package_name))
			reason = "user allow-list";
	}
	g_message("WebView %s for %s%s%s", reason ? "enabled" : "stubbed as a plain View", package_name ? package_name : "(unknown package)", reason ? ": " : "", reason ? reason : "");
	return reason != NULL;
}

static void asset_uri_scheme_request_cb(WebKitURISchemeRequest *request, gpointer user_data)
{
	const gchar *path = webkit_uri_scheme_request_get_path(request);
	if (path == NULL)
		return;
	path += 1; // remove the leading '/'
	JNIEnv *env = get_jni_env();
	WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_widget_get_parent(GTK_WIDGET(webkit_uri_scheme_request_get_web_view(request))));
	jobject asset_manager_obj = J__WebView__internalGetAssetManager(env, wrapper->jobj);
	struct AssetManager *asset_manager = _PTR(_GET_LONG_FIELD(asset_manager_obj, "mObject"));
	struct Asset *asset = AssetManager_openNonAsset(asset_manager, path, ACCESS_STREAMING);
	GInputStream *stream = asset_input_stream_new(asset);
	webkit_uri_scheme_request_finish(request, stream, Asset_getLength(asset), NULL);
	g_object_unref(stream);
}

static void web_view_load_changed(WebKitWebView *web_view, WebKitLoadEvent load_event, gpointer user_data)
{
	WrapperWidget *wrapper = WRAPPER_WIDGET(gtk_widget_get_parent(GTK_WIDGET(web_view)));
	JNIEnv *env = get_jni_env();
	J__WebView__internalLoadChanged(env, wrapper->jobj, load_event, _JSTRING(webkit_web_view_get_uri(web_view)));
}

static void web_view_progress_changed(WebKitWebView *web_view, GParamSpec *pspec, WrapperWidget *wrapper)
{
	JNIEnv *env = get_jni_env();
	J__WebView__internalProgressChanged(env, wrapper->jobj, (jint)(webkit_web_view_get_estimated_load_progress(web_view) * 100));
}

static void web_view_title_changed(WebKitWebView *web_view, GParamSpec *pspec, WrapperWidget *wrapper)
{
	JNIEnv *env = get_jni_env();
	const char *title = webkit_web_view_get_title(web_view);
	J__WebView__internalTitleChanged(env, wrapper->jobj, title ? _JSTRING(title) : NULL);
}

static gboolean decide_policy(WebKitWebView *web_view, WebKitPolicyDecision *decision, WebKitPolicyDecisionType type, WrapperWidget *wrapper)
{
	if (type == WEBKIT_POLICY_DECISION_TYPE_NAVIGATION_ACTION) {
		WebKitNavigationPolicyDecision *nav = WEBKIT_NAVIGATION_POLICY_DECISION(decision);
		WebKitNavigationAction *action = webkit_navigation_policy_decision_get_navigation_action(nav);
		WebKitURIRequest *request = webkit_navigation_action_get_request(action);
		const gchar *uri = webkit_uri_request_get_uri(request);

		JNIEnv *env = get_jni_env();
		jboolean result = J__WebView__internalShouldOverrideUrlLoading(env, wrapper->jobj, _JSTRING(uri));
		if (result)
			webkit_policy_decision_ignore(decision);
		else
			webkit_policy_decision_use(decision);
		return result;
	}
	return FALSE;
}

JNIEXPORT jlong JNICALL Java_android_webkit_WebView_native_1constructor(JNIEnv *env, jobject this, jobject context, jobject attrs)
{
	/*
	 * many apps use webview just for fingerprinting or displaying ads, which seems like
	 * a waste of resources even if we deal with fingerprinting and ads in some other way
	 * in the future.
	 */
	webview_enabled = webview_enabled_for(env, context);
	if (!webview_enabled)
		return Java_android_view_View_native_1constructor(env, this, context, attrs);

	GtkWidget *wrapper = g_object_ref(wrapper_widget_new());
	GtkWidget *webview = webkit_web_view_new();
	wrapper_widget_set_child(WRAPPER_WIDGET(wrapper), webview);
	wrapper_widget_set_jobject(WRAPPER_WIDGET(wrapper), env, this);
	wrapper_widget_register_invalidation_listener(WRAPPER_WIDGET(wrapper));
	webkit_web_context_register_uri_scheme(webkit_web_view_get_context(WEBKIT_WEB_VIEW(webview)), "android-asset", asset_uri_scheme_request_cb, NULL, NULL);
	g_signal_connect(G_OBJECT(webview), "load-changed", G_CALLBACK(web_view_load_changed), NULL);
	g_signal_connect(webview, "decide-policy", G_CALLBACK(decide_policy), wrapper);
	g_signal_connect(webview, "notify::estimated-load-progress", G_CALLBACK(web_view_progress_changed), wrapper);
	g_signal_connect(webview, "notify::title", G_CALLBACK(web_view_title_changed), wrapper);
	return _INTPTR(webview);
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1loadUrl(JNIEnv *env, jobject this, jlong widget_ptr, jstring url)
{
	if (!webview_enabled)
		return;

	WebKitWebView *webview = _PTR(widget_ptr);
	webkit_web_view_load_uri(webview, _CSTRING(url));
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1loadDataWithBaseURL(JNIEnv *env, jobject this, jlong widget_ptr, jstring base_url, jstring data_jstr, jstring mime_type, jstring encoding)
{
	if (!webview_enabled)
		return;

	WebKitWebView *webview = _PTR(widget_ptr);
	jsize data_len = (*env)->GetStringUTFLength(env, data_jstr);
	jsize data_jlen = (*env)->GetStringLength(env, data_jstr);
	char *data = malloc(data_len + 1); // + 1 for NUL
	(*env)->GetStringUTFRegion(env, data_jstr, 0, data_jlen, data);
	webkit_web_view_load_bytes(webview, g_bytes_new(data, data_len), mime_type ? _CSTRING(mime_type) : "text/html", encoding ? _CSTRING(encoding) : NULL, base_url ? _CSTRING(base_url) : NULL);
}

/* the WebKit widget only exists when the WebView is enabled for the app (see webview_enabled_for), otherwise widget_ptr is a plain View */

JNIEXPORT jstring JNICALL Java_android_webkit_WebView_native_1getUrl(JNIEnv *env, jobject this, jlong widget_ptr)
{
	if (!webview_enabled)
		return NULL;
	const char *uri = webkit_web_view_get_uri(_PTR(widget_ptr));
	return uri ? _JSTRING(uri) : NULL;
}

JNIEXPORT jstring JNICALL Java_android_webkit_WebView_native_1getTitle(JNIEnv *env, jobject this, jlong widget_ptr)
{
	if (!webview_enabled)
		return NULL;
	const char *title = webkit_web_view_get_title(_PTR(widget_ptr));
	return title ? _JSTRING(title) : NULL;
}

JNIEXPORT jboolean JNICALL Java_android_webkit_WebView_native_1canGoBack(JNIEnv *env, jobject this, jlong widget_ptr)
{
	if (!webview_enabled)
		return JNI_FALSE;
	return webkit_web_view_can_go_back(_PTR(widget_ptr));
}

JNIEXPORT jboolean JNICALL Java_android_webkit_WebView_native_1canGoForward(JNIEnv *env, jobject this, jlong widget_ptr)
{
	if (!webview_enabled)
		return JNI_FALSE;
	return webkit_web_view_can_go_forward(_PTR(widget_ptr));
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1goBack(JNIEnv *env, jobject this, jlong widget_ptr)
{
	if (webview_enabled)
		webkit_web_view_go_back(_PTR(widget_ptr));
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1goForward(JNIEnv *env, jobject this, jlong widget_ptr)
{
	if (webview_enabled)
		webkit_web_view_go_forward(_PTR(widget_ptr));
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1reload(JNIEnv *env, jobject this, jlong widget_ptr)
{
	if (webview_enabled)
		webkit_web_view_reload(_PTR(widget_ptr));
}

JNIEXPORT void JNICALL Java_android_webkit_WebView_native_1stopLoading(JNIEnv *env, jobject this, jlong widget_ptr)
{
	if (webview_enabled)
		webkit_web_view_stop_loading(_PTR(widget_ptr));
}
