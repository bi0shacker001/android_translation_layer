/* SPDX-License-Identifier: GPL-3.0-only */
/* JNI side of android.hardware.camera2.impl.ATLCameraBackend (tracker #1019, P8). */

#include <stdio.h>
#include <string.h>

#include <gtk/gtk.h>
#include <jni.h>

#include "../defines.h"
#include "../generated_headers/android_hardware_camera2_impl_ATLCameraBackend.h"
#include "atl_camera.h"

struct sink {
	JavaVM *vm;
	jobject stream; /* global ref to the ATLCameraStream */
	jmethodID on_frame;
	jmethodID on_jpeg;
	jmethodID on_error;
};

/* callbacks run on the PipeWire thread, which is attached to the VM once and stays attached */
static JNIEnv *sink_env(struct sink *s)
{
	JNIEnv *env = NULL;
	if ((*s->vm)->GetEnv(s->vm, (void **)&env, JNI_VERSION_1_6) == JNI_OK)
		return env;
	JavaVMAttachArgs args = {JNI_VERSION_1_6, (char *)"atl-camera", NULL};
	if ((*s->vm)->AttachCurrentThreadAsDaemon(s->vm, (void **)&env, &args) != JNI_OK)
		return NULL;
	return env;
}

static void deliver_bytes(struct sink *s, jmethodID method, const uint8_t *data, size_t len, int width, int height, int64_t ts)
{
	JNIEnv *env = sink_env(s);
	if (!env)
		return;
	jbyteArray array = NULL;
	if (data && len) {
		array = (*env)->NewByteArray(env, len);
		if (!array) {
			(*env)->ExceptionClear(env);
			return;
		}
		(*env)->SetByteArrayRegion(env, array, 0, len, (const jbyte *)data);
	}
	(*env)->CallVoidMethod(env, s->stream, method, array, (jint)width, (jint)height, (jlong)ts);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	if (array)
		(*env)->DeleteLocalRef(env, array);
}

static void on_frame(void *user, const uint8_t *nv21, size_t len, int width, int height, int64_t ts)
{
	struct sink *s = user;
	deliver_bytes(s, s->on_frame, nv21, len, width, height, ts);
}

static void on_jpeg(void *user, const uint8_t *jpeg, size_t len, int width, int height, int64_t ts)
{
	struct sink *s = user;
	deliver_bytes(s, s->on_jpeg, jpeg, len, width, height, ts);
}

static void on_error(void *user, int code)
{
	struct sink *s = user;
	JNIEnv *env = sink_env(s);
	if (!env)
		return;
	(*env)->CallVoidMethod(env, s->stream, s->on_error, (jint)code);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
}

static const struct atl_camera_callbacks callbacks = {
	.frame = on_frame,
	.jpeg = on_jpeg,
	.error = on_error,
};

struct handle {
	struct atl_camera_stream *stream;
	struct sink *sink;
};

/*
 * Element 0 is the state (atl_camera_state as a number); each further element is one camera:
 * "id<TAB>facing<TAB>orientation<TAB>WxH,WxH,...<TAB>name".
 */
JNIEXPORT jobjectArray JNICALL Java_android_hardware_camera2_impl_ATLCameraBackend_nativeList(JNIEnv *env, jclass klass, jboolean may_prompt)
{
	struct atl_camera_info *list = NULL;
	int count = 0;
	enum atl_camera_state state = atl_camera_list(may_prompt, &list, &count);
	jclass string_class = (*env)->FindClass(env, "java/lang/String");
	jobjectArray result = (*env)->NewObjectArray(env, count + 1, string_class, NULL);
	char buf[32];
	snprintf(buf, sizeof(buf), "%d", state);
	jstring s = (*env)->NewStringUTF(env, buf);
	(*env)->SetObjectArrayElement(env, result, 0, s);
	(*env)->DeleteLocalRef(env, s);
	for (int i = 0; i < count; i++) {
		GString *line = g_string_new(NULL);
		g_string_printf(line, "%s\t%d\t%d\t", list[i].id, list[i].facing, list[i].orientation);
		for (int j = 0; j < list[i].n_sizes; j++)
			g_string_append_printf(line, "%s%dx%d", j ? "," : "", list[i].sizes[j][0], list[i].sizes[j][1]);
		/* tabs in a device name would break the format */
		g_strdelimit(list[i].name, "\t\n", ' ');
		g_string_append_printf(line, "\t%s", list[i].name);
		s = (*env)->NewStringUTF(env, line->str);
		(*env)->SetObjectArrayElement(env, result, i + 1, s);
		(*env)->DeleteLocalRef(env, s);
		g_string_free(line, TRUE);
	}
	g_free(list);
	return result;
}

JNIEXPORT jlong JNICALL Java_android_hardware_camera2_impl_ATLCameraBackend_nativeOpen(JNIEnv *env, jclass klass, jstring id, jint width, jint height, jint fps, jobject stream)
{
	struct sink *sink = g_new0(struct sink, 1);
	(*env)->GetJavaVM(env, &sink->vm);
	jclass stream_class = (*env)->GetObjectClass(env, stream);
	sink->on_frame = (*env)->GetMethodID(env, stream_class, "onNativeFrame", "([BIIJ)V");
	sink->on_jpeg = (*env)->GetMethodID(env, stream_class, "onNativeJpeg", "([BIIJ)V");
	sink->on_error = (*env)->GetMethodID(env, stream_class, "onNativeError", "(I)V");
	if (!sink->on_frame || !sink->on_jpeg || !sink->on_error) {
		(*env)->ExceptionClear(env);
		g_free(sink);
		return 0;
	}
	sink->stream = (*env)->NewGlobalRef(env, stream);

	const char *id_str = (*env)->GetStringUTFChars(env, id, NULL);
	struct atl_camera_stream *s = atl_camera_stream_open(id_str, width, height, fps, &callbacks, sink);
	(*env)->ReleaseStringUTFChars(env, id, id_str);
	if (!s) {
		(*env)->DeleteGlobalRef(env, sink->stream);
		g_free(sink);
		return 0;
	}
	struct handle *h = g_new0(struct handle, 1);
	h->stream = s;
	h->sink = sink;
	return _INTPTR(h);
}

JNIEXPORT void JNICALL Java_android_hardware_camera2_impl_ATLCameraBackend_nativeSetSize(JNIEnv *env, jclass klass, jlong handle, jint width, jint height)
{
	struct handle *h = _PTR(handle);
	if (h)
		atl_camera_stream_set_size(h->stream, width, height);
}

JNIEXPORT void JNICALL Java_android_hardware_camera2_impl_ATLCameraBackend_nativeSetWidget(JNIEnv *env, jclass klass, jlong handle, jlong widget)
{
	struct handle *h = _PTR(handle);
	if (!h)
		return;
	/* Surface.widget is the SurfaceView's wrapper; the drawing widget is its first child (as MediaCodec does) */
	GtkWidget *surface_view_widget = widget ? gtk_widget_get_first_child(GTK_WIDGET(_PTR(widget))) : NULL;
	atl_camera_stream_set_widget(h->stream, surface_view_widget);
}

JNIEXPORT void JNICALL Java_android_hardware_camera2_impl_ATLCameraBackend_nativeSetWantFrames(JNIEnv *env, jclass klass, jlong handle, jint mode)
{
	struct handle *h = _PTR(handle);
	if (h)
		atl_camera_stream_set_want_frames(h->stream, mode);
}

JNIEXPORT void JNICALL Java_android_hardware_camera2_impl_ATLCameraBackend_nativeCapture(JNIEnv *env, jclass klass, jlong handle, jint width, jint height, jint quality)
{
	struct handle *h = _PTR(handle);
	if (h)
		atl_camera_stream_capture(h->stream, width, height, quality);
}

JNIEXPORT void JNICALL Java_android_hardware_camera2_impl_ATLCameraBackend_nativeClose(JNIEnv *env, jclass klass, jlong handle)
{
	struct handle *h = _PTR(handle);
	if (!h)
		return;
	atl_camera_stream_close(h->stream);
	(*env)->DeleteGlobalRef(env, h->sink->stream);
	g_free(h->sink);
	g_free(h);
}
