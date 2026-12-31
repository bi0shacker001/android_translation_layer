#include <gio/gio.h>

#include "../defines.h"
#include "../util.h"

#include "../generated_headers/android_net_ConnectivityManager.h"

JNIEXPORT jboolean JNICALL Java_android_net_ConnectivityManager_isActiveNetworkMetered(JNIEnv *env, jobject this)
{
	return g_network_monitor_get_network_metered(g_network_monitor_get_default());
}

JNIEXPORT jboolean JNICALL Java_android_net_ConnectivityManager_nativeGetNetworkAvailable(JNIEnv *env, jobject this)
{
	return g_network_monitor_get_network_available(g_network_monitor_get_default());
}

static void on_network_changed(GNetworkMonitor *self, gboolean network_available, jobject callback)
{
	JNIEnv *env = get_jni_env();
	if (network_available) {
		J__ConnectivityManager__NetworkCallback__dispatchAvailable(env, callback);
	} else {
		J__ConnectivityManager__NetworkCallback__dispatchLost(env, callback);
	}
	if ((*env)->ExceptionCheck(env))
		(*env)->ExceptionDescribe(env);
}

// Runs when the handler is disconnected: releases the callback reference taken at registration.
static void release_callback(gpointer callback, GClosure *closure)
{
	JNIEnv *env = get_jni_env();
	_UNREF((jobject)callback);
}

// Returns the signal handler id, which the caller keeps to unregister exactly this registration.
JNIEXPORT jlong JNICALL Java_android_net_ConnectivityManager_nativeRegisterNetworkCallback(JNIEnv *env, jobject this, jobject request, jobject callback)
{
	return (jlong)g_signal_connect_data(g_network_monitor_get_default(), "network-changed", G_CALLBACK(on_network_changed), _REF(callback), release_callback, 0);
}

JNIEXPORT void JNICALL Java_android_net_ConnectivityManager_nativeUnregisterNetworkCallback(JNIEnv *env, jobject this, jlong handler_id)
{
	if (handler_id)
		g_signal_handler_disconnect(g_network_monitor_get_default(), (gulong)handler_id);
}
