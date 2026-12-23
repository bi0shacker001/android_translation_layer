/* SPDX-License-Identifier: GPL-3.0-only */
/*
 * Client for iio-sensor-proxy (net.hadess.SensorProxy), the system service that
 * serves the accelerometer orientation, ambient light, proximity and compass on
 * Linux. Plain GIO, no JNI, so it can be unit tested over a peer connection.
 * Thread-safe: getters read GDBusProxy's cached properties, claims are refcounted
 * under a lock and sent asynchronously.
 */
#ifndef ATL_SENSOR_PROXY_H
#define ATL_SENSOR_PROXY_H

#include <gio/gio.h>

#define ATL_SENSOR_PROXY_NAME "net.hadess.SensorProxy"
#define ATL_SENSOR_PROXY_PATH "/net/hadess/SensorProxy"
#define ATL_SENSOR_PROXY_IFACE "net.hadess.SensorProxy"
#define ATL_SENSOR_PROXY_COMPASS_PATH "/net/hadess/SensorProxy/Compass"
#define ATL_SENSOR_PROXY_COMPASS_IFACE "net.hadess.SensorProxy.Compass"

typedef enum {
	ATL_PROXY_ACCEL = 0,
	ATL_PROXY_LIGHT,
	ATL_PROXY_PROXIMITY,
	ATL_PROXY_COMPASS,
	ATL_PROXY_N
} AtlProxySensor;

typedef struct AtlSensorProxy AtlSensorProxy;
typedef void (*AtlSensorProxyChanged)(AtlSensorProxy *proxy, AtlProxySensor which, gpointer user_data);

/* bus_name is NULL on a peer-to-peer connection (tests). Returns NULL with
 * error set when neither object could be reached. */
AtlSensorProxy *atl_sensor_proxy_new(GDBusConnection *connection, const char *bus_name, GError **error);
void atl_sensor_proxy_free(AtlSensorProxy *proxy);

gboolean atl_sensor_proxy_has(AtlSensorProxy *proxy, AtlProxySensor which);
/* Refcounted: the first claim sends ClaimX, the last release sends ReleaseX. */
void atl_sensor_proxy_claim(AtlSensorProxy *proxy, AtlProxySensor which);
void atl_sensor_proxy_release(AtlSensorProxy *proxy, AtlProxySensor which);

/* "normal", "bottom-up", "left-up", "right-up" or "undefined"; caller frees. */
char *atl_sensor_proxy_orientation(AtlSensorProxy *proxy);
/* Light level; *is_lux is FALSE when the unit is "vendor" (arbitrary scale). */
double atl_sensor_proxy_light(AtlSensorProxy *proxy, gboolean *is_lux);
gboolean atl_sensor_proxy_proximity_near(AtlSensorProxy *proxy);
/* Degrees clockwise from north, or -1 when unknown. */
double atl_sensor_proxy_heading(AtlSensorProxy *proxy);

/* Called (in the thread-default context of whoever created the proxy) when a
 * reading property changes. */
void atl_sensor_proxy_set_changed_callback(AtlSensorProxy *proxy, AtlSensorProxyChanged cb, gpointer user_data);

#endif
