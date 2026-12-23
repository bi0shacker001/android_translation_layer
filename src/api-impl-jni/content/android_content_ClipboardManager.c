// Clipboard for ATL apps, backed by the GDK clipboard. Several representations per
// clip (text, HTML, images, URI lists, ATL's own profile marker), synchronous reads with
// a timeout and change notifications. Paste across Android profiles is checked in Java
// (ClipboardManager.pasteAllowed; doc/Profiles.md "Clipboard", tracker#1019 4.6).

#include <gtk/gtk.h>
#include <string.h>

#include "../defines.h"
#include "../util.h"

#include "../generated_headers/android_content_ClipboardManager.h"

static jclass clipboard_manager_class;
static jmethodID changed_method;

static GdkClipboard *get_clipboard(void)
{
	GdkDisplay *display = gdk_display_get_default();
	return display ? gdk_display_get_clipboard(display) : NULL;
}

/* ---- running GDK calls on the main thread ---- */

struct main_call {
	GSourceFunc func;
	gpointer data;
	GMutex mutex;
	GCond cond;
	gboolean done;
};

static gboolean main_call_trampoline(gpointer p)
{
	struct main_call *call = p;
	call->func(call->data);
	g_mutex_lock(&call->mutex);
	call->done = TRUE;
	g_cond_signal(&call->cond);
	g_mutex_unlock(&call->mutex);
	return G_SOURCE_REMOVE;
}

/* Calls func(data) on the thread that runs the default main context, and waits. */
static void run_on_main(GSourceFunc func, gpointer data)
{
	if (g_main_context_is_owner(g_main_context_default())) {
		func(data);
		return;
	}
	struct main_call call = {.func = func, .data = data, .done = FALSE};
	g_mutex_init(&call.mutex);
	g_cond_init(&call.cond);
	g_main_context_invoke(NULL, main_call_trampoline, &call);
	g_mutex_lock(&call.mutex);
	while (!call.done)
		g_cond_wait(&call.cond, &call.mutex);
	g_mutex_unlock(&call.mutex);
	g_mutex_clear(&call.mutex);
	g_cond_clear(&call.cond);
}

/* ---- change notification ---- */

static void on_clipboard_changed(GdkClipboard *clipboard, gpointer user_data)
{
	if (!clipboard_manager_class || !changed_method)
		return;
	JNIEnv *env = get_jni_env();
	if (!env)
		return;
	(*env)->CallStaticVoidMethod(env, clipboard_manager_class, changed_method, (jboolean)gdk_clipboard_is_local(clipboard));
	if ((*env)->ExceptionCheck(env))
		(*env)->ExceptionDescribe(env);
}

static gboolean init_on_main(gpointer data)
{
	GdkClipboard *clipboard = get_clipboard();
	if (clipboard)
		g_signal_connect(clipboard, "changed", G_CALLBACK(on_clipboard_changed), NULL);
	return G_SOURCE_REMOVE;
}

JNIEXPORT void JNICALL Java_android_content_ClipboardManager_native_1init(JNIEnv *env, jclass class)
{
	if (clipboard_manager_class)
		return;
	clipboard_manager_class = (*env)->NewGlobalRef(env, class);
	changed_method = (*env)->GetStaticMethodID(env, class, "onNativeClipboardChanged", "(Z)V");
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionClear(env);
		changed_method = NULL;
	}
	run_on_main(init_on_main, NULL);
}

/* ---- copy ---- */

static gboolean set_on_main(gpointer provider)
{
	GdkClipboard *clipboard = get_clipboard();
	if (clipboard)
		gdk_clipboard_set_content(clipboard, provider);
	return G_SOURCE_REMOVE;
}

JNIEXPORT void JNICALL Java_android_content_ClipboardManager_native_1set(JNIEnv *env, jclass class, jobjectArray mimes, jobjectArray datas)
{
	jsize n = (*env)->GetArrayLength(env, mimes);
	if ((*env)->GetArrayLength(env, datas) < n)
		n = (*env)->GetArrayLength(env, datas);
	GdkContentProvider **providers = g_new0(GdkContentProvider *, n > 0 ? n : 1);
	gsize count = 0;
	for (jsize i = 0; i < n; i++) {
		jstring mime_j = (*env)->GetObjectArrayElement(env, mimes, i);
		jbyteArray data_j = (*env)->GetObjectArrayElement(env, datas, i);
		if (mime_j && data_j) {
			const char *mime = (*env)->GetStringUTFChars(env, mime_j, NULL);
			jsize len = (*env)->GetArrayLength(env, data_j);
			guint8 *buf = g_malloc(len > 0 ? len : 1);
			(*env)->GetByteArrayRegion(env, data_j, 0, len, (jbyte *)buf);
			GBytes *bytes = g_bytes_new_take(buf, len);
			providers[count++] = gdk_content_provider_new_for_bytes(mime, bytes);
			g_bytes_unref(bytes);
			(*env)->ReleaseStringUTFChars(env, mime_j, mime);
		}
		if (mime_j)
			(*env)->DeleteLocalRef(env, mime_j);
		if (data_j)
			(*env)->DeleteLocalRef(env, data_j);
	}
	// The union copies the array and takes the providers (see GTK's own example).
	GdkContentProvider *provider = gdk_content_provider_new_union(providers, count);
	g_free(providers);
	run_on_main(set_on_main, provider);
	g_object_unref(provider);
}

static gboolean clear_on_main(gpointer data)
{
	GdkClipboard *clipboard = get_clipboard();
	if (clipboard)
		gdk_clipboard_set_content(clipboard, NULL);
	return G_SOURCE_REMOVE;
}

JNIEXPORT void JNICALL Java_android_content_ClipboardManager_native_1clear(JNIEnv *env, jclass class)
{
	run_on_main(clear_on_main, NULL);
}

/* ---- what is on the clipboard ---- */

static gboolean is_local_on_main(gpointer p)
{
	GdkClipboard *clipboard = get_clipboard();
	*(gboolean *)p = clipboard ? gdk_clipboard_is_local(clipboard) : FALSE;
	return G_SOURCE_REMOVE;
}

JNIEXPORT jboolean JNICALL Java_android_content_ClipboardManager_native_1is_1local(JNIEnv *env, jclass class)
{
	gboolean local = FALSE;
	run_on_main(is_local_on_main, &local);
	return local;
}

static gboolean formats_on_main(gpointer p)
{
	char ***out = p;
	GdkClipboard *clipboard = get_clipboard();
	if (!clipboard)
		return G_SOURCE_REMOVE;
	GdkContentFormats *formats = gdk_clipboard_get_formats(clipboard);
	gsize n = 0;
	const char *const *types = formats ? gdk_content_formats_get_mime_types(formats, &n) : NULL;
	*out = g_new0(char *, n + 1);
	for (gsize i = 0; i < n; i++)
		(*out)[i] = g_strdup(types[i]);
	return G_SOURCE_REMOVE;
}

JNIEXPORT jobjectArray JNICALL Java_android_content_ClipboardManager_native_1formats(JNIEnv *env, jclass class)
{
	char **types = NULL;
	run_on_main(formats_on_main, &types);
	jclass string_class = (*env)->FindClass(env, "java/lang/String");
	guint n = types ? g_strv_length(types) : 0;
	jobjectArray array = (*env)->NewObjectArray(env, n, string_class, NULL);
	for (guint i = 0; i < n; i++) {
		jstring s = _JSTRING(types[i]);
		(*env)->SetObjectArrayElement(env, array, i, s);
		(*env)->DeleteLocalRef(env, s);
	}
	g_strfreev(types);
	return array;
}

/* ---- paste: reading one representation ---- */

struct read_op {
	gint ref;
	GMutex mutex;
	GCond cond;
	gboolean done;
	gboolean failed;
	char **mimes;
	gsize max;
	GByteArray *buf;
	GInputStream *stream;
};

static void read_op_unref(struct read_op *op)
{
	if (!g_atomic_int_dec_and_test(&op->ref))
		return;
	g_strfreev(op->mimes);
	g_byte_array_unref(op->buf);
	g_clear_object(&op->stream);
	g_mutex_clear(&op->mutex);
	g_cond_clear(&op->cond);
	g_free(op);
}

/* Ends the asynchronous chain: records the outcome and drops the chain's reference. */
static void read_op_finish(struct read_op *op, gboolean ok)
{
	g_mutex_lock(&op->mutex);
	op->failed = !ok;
	op->done = TRUE;
	g_cond_signal(&op->cond);
	g_mutex_unlock(&op->mutex);
	read_op_unref(op);
}

static void read_chunk_cb(GObject *source, GAsyncResult *res, gpointer p)
{
	struct read_op *op = p;
	GError *error = NULL;
	GBytes *chunk = g_input_stream_read_bytes_finish(G_INPUT_STREAM(source), res, &error);
	if (!chunk) {
		g_clear_error(&error);
		read_op_finish(op, FALSE);
		return;
	}
	gsize len = g_bytes_get_size(chunk);
	if (len == 0) {
		g_bytes_unref(chunk);
		read_op_finish(op, TRUE);
		return;
	}
	if (op->buf->len + len > op->max) {
		g_bytes_unref(chunk);
		read_op_finish(op, FALSE);
		return;
	}
	g_byte_array_append(op->buf, g_bytes_get_data(chunk, NULL), len);
	g_bytes_unref(chunk);
	g_input_stream_read_bytes_async(op->stream, 65536, G_PRIORITY_DEFAULT, NULL, read_chunk_cb, op);
}

static void read_cb(GObject *source, GAsyncResult *res, gpointer p)
{
	struct read_op *op = p;
	GError *error = NULL;
	const char *mime = NULL;
	GInputStream *stream = gdk_clipboard_read_finish(GDK_CLIPBOARD(source), res, &mime, &error);
	if (!stream) {
		g_clear_error(&error);
		read_op_finish(op, FALSE);
		return;
	}
	op->stream = stream;
	g_input_stream_read_bytes_async(stream, 65536, G_PRIORITY_DEFAULT, NULL, read_chunk_cb, op);
}

static gboolean start_read(gpointer p)
{
	struct read_op *op = p;
	GdkClipboard *clipboard = get_clipboard();
	if (!clipboard) {
		read_op_finish(op, FALSE);
		return G_SOURCE_REMOVE;
	}
	gdk_clipboard_read_async(clipboard, (const char **)op->mimes, G_PRIORITY_DEFAULT, NULL, read_cb, op);
	return G_SOURCE_REMOVE;
}

static gboolean keep_iterating(gpointer data)
{
	return G_SOURCE_CONTINUE;
}

JNIEXPORT jbyteArray JNICALL Java_android_content_ClipboardManager_native_1read(JNIEnv *env, jclass class, jobjectArray mimes, jint max_bytes, jint timeout_ms)
{
	jsize n = (*env)->GetArrayLength(env, mimes);
	if (n <= 0)
		return NULL;
	struct read_op *op = g_new0(struct read_op, 1);
	op->ref = 2; // ours, and the asynchronous chain's
	g_mutex_init(&op->mutex);
	g_cond_init(&op->cond);
	op->max = max_bytes > 0 ? (gsize)max_bytes : 0;
	op->buf = g_byte_array_new();
	op->mimes = g_new0(char *, n + 1);
	for (jsize i = 0; i < n; i++) {
		jstring m = (*env)->GetObjectArrayElement(env, mimes, i);
		const char *c = m ? (*env)->GetStringUTFChars(env, m, NULL) : NULL;
		op->mimes[i] = g_strdup(c ? c : "");
		if (c)
			(*env)->ReleaseStringUTFChars(env, m, c);
		if (m)
			(*env)->DeleteLocalRef(env, m);
	}

	gint64 deadline = g_get_monotonic_time() + (gint64)timeout_ms * 1000;
	if (g_main_context_is_owner(g_main_context_default())) {
		// On the main thread: keep the loop turning until the read completes.
		start_read(op);
		guint wake = g_timeout_add(20, keep_iterating, NULL);
		for (;;) {
			g_mutex_lock(&op->mutex);
			gboolean done = op->done;
			g_mutex_unlock(&op->mutex);
			if (done || g_get_monotonic_time() >= deadline)
				break;
			g_main_context_iteration(NULL, TRUE);
		}
		g_source_remove(wake);
	} else {
		g_main_context_invoke(NULL, start_read, op);
		g_mutex_lock(&op->mutex);
		while (!op->done)
			if (!g_cond_wait_until(&op->cond, &op->mutex, deadline))
				break;
		g_mutex_unlock(&op->mutex);
	}

	jbyteArray result = NULL;
	g_mutex_lock(&op->mutex);
	if (op->done && !op->failed) {
		result = (*env)->NewByteArray(env, op->buf->len);
		if (result)
			(*env)->SetByteArrayRegion(env, result, 0, op->buf->len, (const jbyte *)op->buf->data);
	}
	g_mutex_unlock(&op->mutex);
	read_op_unref(op);
	return result;
}
