// SPDX-License-Identifier: GPL-3.0-only
// Mock location for testing apps (tracker #1019, piece P10).
//
// A mock location is set per ATL process (so per Android profile) with
// ATL_MOCK_LOCATION="lat,lon[,alt[,accuracy]]" or over D-Bus with
// com.oniimediaworks.rainbow.Android1.VirtualSensors.SetMockLocation (see
// sensors/VirtualSensors.md). While one is set, location requests get it once a
// second instead of the real location, and the real location is never asked for.
#include "../util.h"
#include "../sensors/sensor_backend.h"

#include <time.h>

static JavaVM *mock_jvm;
static guint mock_timer;

static gboolean deliver(gpointer data)
{
	double lat, lon, alt, acc;
	if (!atl_sensors_mock_location_get(&lat, &lon, &alt, &acc))
		return G_SOURCE_CONTINUE; /* cleared: stay quiet until set again */
	JNIEnv *env;
	if ((*mock_jvm)->GetEnv(mock_jvm, (void **)&env, JNI_VERSION_1_6) != JNI_OK)
		return G_SOURCE_CONTINUE;
	struct timespec t;
	clock_gettime(CLOCK_REALTIME, &t);
	jlong ms = (jlong)t.tv_sec * 1000 + t.tv_nsec / 1000000;
	J__LocationManager__locationUpdated(env, lat, lon, alt, acc, 0.0, 0.0, ms);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	return G_SOURCE_CONTINUE;
}

/* TRUE when a mock location is set: the caller then skips the real location. */
gboolean atl_mock_location_active(void)
{
	double lat, lon, alt, acc;
	return atl_sensors_mock_location_get(&lat, &lon, &alt, &acc);
}

/* Starts delivering the mock location to LocationManager's listeners; returns
 * FALSE (and does nothing) when no mock location is set. */
gboolean atl_mock_location_start(JNIEnv *env)
{
	if (!atl_mock_location_active())
		return FALSE;
	if (!mock_jvm)
		(*env)->GetJavaVM(env, &mock_jvm);
	if (!mock_timer) {
		GSource *src = g_timeout_source_new(1000);
		g_source_set_callback(src, deliver, NULL, NULL);
		g_source_set_ready_time(src, g_get_monotonic_time());
		mock_timer = g_source_attach(src, NULL);
		g_source_unref(src);
	}
	return TRUE;
}
