/* SPDX-License-Identifier: GPL-3.0-only */
/*
 * ATL sensor backend (tracker #1019, piece P10).
 *
 * Four base sensors feed every Android sensor type; SensorManager.java derives
 * gravity, linear acceleration, rotation vectors, orientation and the magnetic
 * field from them:
 *   ACCEL      3 floats, m/s^2, Android device frame (reads +9.81 on Y upright)
 *   LIGHT      1 float, lux
 *   PROXIMITY  1 float, cm (0 near, ATL_PROXIMITY_FAR_CM far)
 *   COMPASS    1 float, degrees clockwise from north
 *
 * Sources, best first, per base sensor:
 *   1. the raw IIO accelerometer in sysfs (accelerometer only; a real vector)
 *   2. iio-sensor-proxy on the system bus (orientation, light, proximity, compass)
 *   3. virtual sensors, on when no real source exists (desktops), driven over
 *      D-Bus by the controls overlay; see VirtualSensors.md in this directory
 *
 * Environment:
 *   ATL_VIRTUAL_SENSORS=0       never offer virtual sensors
 *   ATL_VIRTUAL_SENSORS=1       virtual sensors even where real ones exist
 *   ATL_SENSOR_PROXY_BUS=system|session|none   where to look for iio-sensor-proxy
 *   ATL_IIO_SYSFS_DIR           default /sys/bus/iio/devices
 *
 * Thread-safe. Callbacks run in the default main context (ATL's UI thread).
 * Plain GIO: no JNI, so libandroid (NDK sensors) and unit tests can use it.
 */
#ifndef ATL_SENSOR_BACKEND_H
#define ATL_SENSOR_BACKEND_H

#include <gio/gio.h>

typedef enum {
	ATL_BASE_ACCEL = 0,
	ATL_BASE_LIGHT = 1,
	ATL_BASE_PROXIMITY = 2,
	ATL_BASE_COMPASS = 3,
	ATL_BASE_COUNT
} AtlBaseSensor;

typedef enum {
	ATL_SOURCE_NONE = 0,
	ATL_SOURCE_IIO,
	ATL_SOURCE_PROXY,
	ATL_SOURCE_VIRTUAL,
} AtlSensorSource;

#define ATL_STANDARD_GRAVITY 9.80665f
#define ATL_PROXIMITY_FAR_CM 5.0f

typedef void (*AtlSensorCallback)(AtlBaseSensor which, const float *values, int n_values, gint64 timestamp_ns, gpointer user_data);

/* Idempotent; called lazily by every other function. */
void atl_sensors_init(void);
/* Tests: use this connection for iio-sensor-proxy (bus_name NULL on a peer
 * connection, connection NULL for none) and this sysfs directory. */
void atl_sensors_init_custom(GDBusConnection *proxy_connection, const char *proxy_bus_name, const char *iio_dir, int virtual_mode);

AtlSensorSource atl_sensors_source(AtlBaseSensor which);
const char *atl_sensors_source_name(AtlSensorSource source);
int atl_sensors_n_values(AtlBaseSensor which);

/* Delivers the current value once soon, then every period_ms for the
 * accelerometer and on change for the others (checked every period_ms).
 * Returns 0 when the sensor is absent. */
guint atl_sensors_subscribe(AtlBaseSensor which, guint period_ms, AtlSensorCallback cb, gpointer user_data, GDestroyNotify destroy);
void atl_sensors_unsubscribe(guint id);
/* Current value without subscribing; FALSE when absent. */
gboolean atl_sensors_read(AtlBaseSensor which, float *values);

/* Virtual sensors (only change readings of base sensors whose source is
 * ATL_SOURCE_VIRTUAL). orientation: normal, bottom-up, left-up, right-up,
 * face-up, face-down. */
gboolean atl_sensors_virtual_set_orientation(const char *orientation);
void atl_sensors_virtual_set_tilt(double pitch_deg, double roll_deg);
void atl_sensors_virtual_shake(double seconds);
void atl_sensors_virtual_set_light(double lux);
void atl_sensors_virtual_set_proximity(gboolean near);
void atl_sensors_virtual_set_heading(double degrees);
void atl_sensors_virtual_reset(void);
char *atl_sensors_virtual_get_orientation(void);

/* Mock location, read by location/mock.c. Set from ATL_MOCK_LOCATION
 * ("lat,lon[,alt[,accuracy]]") at init, or over D-Bus. */
void atl_sensors_mock_location_set(double lat, double lon, double alt, double accuracy);
void atl_sensors_mock_location_clear(void);
gboolean atl_sensors_mock_location_get(double *lat, double *lon, double *alt, double *accuracy);

/* Exports com.oniimediaworks.rainbow.Android1.VirtualSensors on the session bus
 * (virtual_sensors_dbus.c). Called by atl_sensors_init. */
void atl_virtual_sensors_dbus_export(void);

/* Orientation name to the accelerometer reading at rest; FALSE if unknown. */
gboolean atl_sensors_orientation_to_gravity(const char *orientation, float out[3]);

#endif
