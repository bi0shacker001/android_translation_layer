// SPDX-License-Identifier: GPL-3.0-only
// JNI side of android.hardware.SensorManager (tracker #1019, piece P10).
// The readings come from sensor_backend.c; SensorManager.java derives the
// Android sensor types from the four base sensors.
#include <jni.h>

#include "../defines.h"
#include "../generated_headers/android_hardware_SensorManager.h"
#include "sensor_backend.h"

struct feed {
	JavaVM *jvm;
	jobject feed;
	jmethodID on_event;
};

static void on_event(AtlBaseSensor which, const float *values, int n, gint64 timestamp_ns, gpointer data)
{
	struct feed *f = data;
	JNIEnv *env;
	if ((*f->jvm)->GetEnv(f->jvm, (void **)&env, JNI_VERSION_1_6) != JNI_OK)
		return;
	jfloatArray array = (*env)->NewFloatArray(env, n);
	if (!array)
		return;
	(*env)->SetFloatArrayRegion(env, array, 0, n, values);
	(*env)->CallVoidMethod(env, f->feed, f->on_event, (jint)which, array, (jlong)timestamp_ns);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	(*env)->DeleteLocalRef(env, array);
}

static void feed_free(gpointer data)
{
	struct feed *f = data;
	JNIEnv *env;
	if ((*f->jvm)->GetEnv(f->jvm, (void **)&env, JNI_VERSION_1_6) == JNI_OK)
		(*env)->DeleteGlobalRef(env, f->feed);
	g_free(f);
}

JNIEXPORT jint JNICALL Java_android_hardware_SensorManager_nativeSource(JNIEnv *env, jclass clazz, jint base)
{
	return atl_sensors_source(base);
}

JNIEXPORT jlong JNICALL Java_android_hardware_SensorManager_nativeSubscribe(JNIEnv *env, jclass clazz, jint base, jint period_ms, jobject feed)
{
	jclass feed_class = (*env)->GetObjectClass(env, feed);
	jmethodID mid = (*env)->GetMethodID(env, feed_class, "onNativeEvent", "(I[FJ)V");
	(*env)->DeleteLocalRef(env, feed_class);
	if (!mid)
		return 0;
	struct feed *f = g_new0(struct feed, 1);
	(*env)->GetJavaVM(env, &f->jvm);
	f->feed = (*env)->NewGlobalRef(env, feed);
	f->on_event = mid;
	guint id = atl_sensors_subscribe(base, period_ms > 0 ? period_ms : 0, on_event, f, feed_free);
	if (!id) {
		(*env)->DeleteGlobalRef(env, f->feed);
		g_free(f);
	}
	return id;
}

JNIEXPORT void JNICALL Java_android_hardware_SensorManager_nativeUnsubscribe(JNIEnv *env, jclass clazz, jlong id)
{
	atl_sensors_unsubscribe((guint)id);
}

JNIEXPORT jboolean JNICALL Java_android_hardware_SensorManager_nativeRead(JNIEnv *env, jclass clazz, jint base, jfloatArray out)
{
	float v[3] = {0, 0, 0};
	if (!atl_sensors_read(base, v))
		return JNI_FALSE;
	jsize len = (*env)->GetArrayLength(env, out);
	int n = atl_sensors_n_values(base);
	(*env)->SetFloatArrayRegion(env, out, 0, n < len ? n : len, v);
	return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL Java_android_hardware_SensorManager_nativeVirtualSetOrientation(JNIEnv *env, jclass clazz, jstring orientation)
{
	const char *o = (*env)->GetStringUTFChars(env, orientation, NULL);
	jboolean ok = atl_sensors_virtual_set_orientation(o);
	(*env)->ReleaseStringUTFChars(env, orientation, o);
	return ok;
}

JNIEXPORT void JNICALL Java_android_hardware_SensorManager_nativeVirtualSetTilt(JNIEnv *env, jclass clazz, jdouble pitch, jdouble roll)
{
	atl_sensors_virtual_set_tilt(pitch, roll);
}

JNIEXPORT void JNICALL Java_android_hardware_SensorManager_nativeVirtualShake(JNIEnv *env, jclass clazz, jdouble seconds)
{
	atl_sensors_virtual_shake(seconds);
}

JNIEXPORT void JNICALL Java_android_hardware_SensorManager_nativeVirtualSetLight(JNIEnv *env, jclass clazz, jdouble lux)
{
	atl_sensors_virtual_set_light(lux);
}

JNIEXPORT void JNICALL Java_android_hardware_SensorManager_nativeVirtualSetProximity(JNIEnv *env, jclass clazz, jboolean near)
{
	atl_sensors_virtual_set_proximity(near);
}

JNIEXPORT void JNICALL Java_android_hardware_SensorManager_nativeVirtualSetHeading(JNIEnv *env, jclass clazz, jdouble degrees)
{
	atl_sensors_virtual_set_heading(degrees);
}

JNIEXPORT void JNICALL Java_android_hardware_SensorManager_nativeVirtualReset(JNIEnv *env, jclass clazz)
{
	atl_sensors_virtual_reset();
}
