// SPDX-License-Identifier: GPL-3.0-only
// ATL sensor backend: see sensor_backend.h (tracker #1019, piece P10).
#include "sensor_backend.h"
#include "sensor_proxy.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

typedef struct {
	char *x, *y, *z;
	double scale;
	float m[9]; /* row-major mount matrix, applied as M * raw (kernel ABI) */
} IioAccel;

typedef struct {
	guint id;
	AtlBaseSensor which;
	AtlSensorCallback cb;
	gpointer data;
	GDestroyNotify destroy;
	AtlSensorSource source;
	guint source_id;
	float last[3];
	gboolean have_last;
} Sub;

static gsize inited;
static GMutex lock;
static AtlSensorProxy *proxy;
static IioAccel *iio;
static AtlSensorSource sources[ATL_BASE_COUNT];
static GHashTable *subs; /* id -> Sub*, ownership with the GSource */
static guint next_id = 1;

static struct {
	char orientation[16];
	float base[3];
	double pitch, roll;
	gint64 shake_until_us;
	double light;
	gboolean near;
	double heading;
} virt;

static struct {
	gboolean set;
	double lat, lon, alt, acc;
} mock;

static const int n_values_of[ATL_BASE_COUNT] = {3, 1, 1, 1};

int atl_sensors_n_values(AtlBaseSensor which)
{
	return which < ATL_BASE_COUNT ? n_values_of[which] : 0;
}

const char *atl_sensors_source_name(AtlSensorSource source)
{
	switch (source) {
		case ATL_SOURCE_IIO:
			return "iio";
		case ATL_SOURCE_PROXY:
			return "iio-sensor-proxy";
		case ATL_SOURCE_VIRTUAL:
			return "virtual";
		default:
			return "none";
	}
}

gboolean atl_sensors_orientation_to_gravity(const char *o, float out[3])
{
	const float g = ATL_STANDARD_GRAVITY;
	float v[3] = {0, 0, 0};
	if (!o)
		return FALSE;
	if (!strcmp(o, "normal"))
		v[1] = g;
	else if (!strcmp(o, "bottom-up"))
		v[1] = -g;
	else if (!strcmp(o, "left-up"))
		v[0] = -g;
	else if (!strcmp(o, "right-up"))
		v[0] = g;
	else if (!strcmp(o, "face-up") || !strcmp(o, "undefined"))
		v[2] = g;
	else if (!strcmp(o, "face-down"))
		v[2] = -g;
	else
		return FALSE;
	memcpy(out, v, sizeof(v));
	return TRUE;
}

/* ---- IIO sysfs accelerometer ---- */

static char *read_file(const char *path)
{
	char *s = NULL;
	if (!path || !g_file_get_contents(path, &s, NULL, NULL))
		return NULL;
	return g_strstrip(s);
}

static gboolean read_double(const char *path, double *out)
{
	char *s = read_file(path);
	if (!s)
		return FALSE;
	char *end;
	*out = g_ascii_strtod(s, &end);
	gboolean ok = end != s;
	g_free(s);
	return ok;
}

static void parse_mount_matrix(const char *s, float m[9])
{
	float id[9] = {1, 0, 0, 0, 1, 0, 0, 0, 1};
	memcpy(m, id, sizeof(id));
	if (!s)
		return;
	float t[9];
	if (sscanf(s, "%f, %f, %f; %f, %f, %f; %f, %f, %f", &t[0], &t[1], &t[2], &t[3], &t[4], &t[5], &t[6], &t[7], &t[8]) == 9)
		memcpy(m, t, sizeof(t));
}

static IioAccel *find_iio_accel(const char *dir)
{
	GDir *d = g_dir_open(dir, 0, NULL);
	if (!d)
		return NULL;
	const char *dev;
	IioAccel *found = NULL;
	while (!found && (dev = g_dir_read_name(d))) {
		char *base = g_build_filename(dir, dev, NULL);
		char *x = g_build_filename(base, "in_accel_x_raw", NULL);
		char *y = g_build_filename(base, "in_accel_y_raw", NULL);
		char *z = g_build_filename(base, "in_accel_z_raw", NULL);
		char *scale_path = g_build_filename(base, "in_accel_scale", NULL);
		if (!g_file_test(scale_path, G_FILE_TEST_IS_REGULAR)) {
			g_free(scale_path);
			scale_path = g_build_filename(base, "in_accel_x_scale", NULL);
		}
		double scale;
		if (g_file_test(x, G_FILE_TEST_IS_REGULAR) && g_file_test(y, G_FILE_TEST_IS_REGULAR) && g_file_test(z, G_FILE_TEST_IS_REGULAR) && read_double(scale_path, &scale)) {
			found = g_new0(IioAccel, 1);
			found->x = x;
			found->y = y;
			found->z = z;
			found->scale = scale;
			char *mm_path = g_build_filename(base, "in_mount_matrix", NULL);
			char *mm = read_file(mm_path);
			if (!mm) {
				g_free(mm_path);
				mm_path = g_build_filename(base, "in_accel_mount_matrix", NULL);
				mm = read_file(mm_path);
			}
			parse_mount_matrix(mm, found->m);
			g_free(mm);
			g_free(mm_path);
		} else {
			g_free(x);
			g_free(y);
			g_free(z);
		}
		g_free(scale_path);
		g_free(base);
	}
	g_dir_close(d);
	return found;
}

static gboolean read_iio_accel(float out[3])
{
	double r[3];
	if (!read_double(iio->x, &r[0]) || !read_double(iio->y, &r[1]) || !read_double(iio->z, &r[2]))
		return FALSE;
	/* IIO reports gravity as a negative reading along the up axis; Android
	 * reports the reaction (+9.81 up), hence the minus. */
	for (int i = 0; i < 3; i++)
		r[i] *= -iio->scale;
	for (int i = 0; i < 3; i++)
		out[i] = iio->m[i * 3] * r[0] + iio->m[i * 3 + 1] * r[1] + iio->m[i * 3 + 2] * r[2];
	return TRUE;
}

/* ---- virtual sensors ---- */

static void virtual_defaults(void)
{
	g_strlcpy(virt.orientation, "normal", sizeof(virt.orientation));
	atl_sensors_orientation_to_gravity("normal", virt.base);
	virt.pitch = virt.roll = 0;
	virt.shake_until_us = 0;
	virt.light = 300.0; /* an ordinary lit room */
	virt.near = FALSE;
	virt.heading = 0.0;
}

static void read_virtual_accel(float out[3])
{
	double p = -virt.pitch * G_PI / 180.0, r = virt.roll * G_PI / 180.0;
	double x = virt.base[0], y = virt.base[1], z = virt.base[2];
	/* Rx(-pitch): positive pitch raises the top edge */
	double y1 = y * cos(p) - z * sin(p), z1 = y * sin(p) + z * cos(p);
	/* Ry(roll): positive roll raises the right edge */
	double x2 = x * cos(r) + z1 * sin(r), z2 = -x * sin(r) + z1 * cos(r);
	out[0] = x2;
	out[1] = y1;
	out[2] = z2;
	gint64 now = g_get_monotonic_time();
	if (now < virt.shake_until_us) {
		double t = now / 1e6;
		out[0] += 12.0 * sin(2 * G_PI * 7.0 * t);
		out[1] += 6.0 * sin(2 * G_PI * 5.0 * t + 1.0);
	}
}

/* ---- setup ---- */

/* "lat,lon[,alt[,accuracy]]" from ATL_MOCK_LOCATION, else from the profile's
 * <profile base>/_sensors_/mock_location (the profile base is
 * ANDROID_APP_DATA_DIR, which P1 points at the profile; doc/Profiles.md). */
static void parse_mock_env(void)
{
	const char *env = getenv("ATL_MOCK_LOCATION");
	char *from_file = NULL;
	if (!env || !*env) {
		const char *base = getenv("ANDROID_APP_DATA_DIR");
		char *path = base && *base ? g_build_filename(base, "_sensors_", "mock_location", NULL)
		                           : g_build_filename(g_get_home_dir(), ".local", "share", "android_translation_layer", "_sensors_", "mock_location", NULL);
		from_file = read_file(path);
		g_free(path);
	}
	const char *s = env && *env ? env : from_file;
	if (!s || !*s) {
		g_free(from_file);
		return;
	}
	char **parts = g_strsplit(s, ",", 4);
	int n = g_strv_length(parts);
	if (n >= 2) {
		mock.set = TRUE;
		mock.lat = g_ascii_strtod(parts[0], NULL);
		mock.lon = g_ascii_strtod(parts[1], NULL);
		mock.alt = n > 2 ? g_ascii_strtod(parts[2], NULL) : 0.0;
		mock.acc = n > 3 ? g_ascii_strtod(parts[3], NULL) : 5.0;
	}
	g_strfreev(parts);
	g_free(from_file);
}

static void setup(GDBusConnection *c, const char *name, const char *iio_dir, int virtual_mode)
{
	subs = g_hash_table_new(g_direct_hash, g_direct_equal);
	virtual_defaults();
	parse_mock_env();

	if (c) {
		GError *error = NULL;
		proxy = atl_sensor_proxy_new(c, name, &error);
		if (!proxy) {
			g_debug("ATL sensors: iio-sensor-proxy not reachable: %s", error ? error->message : "?");
			g_clear_error(&error);
		}
	}
	iio = iio_dir ? find_iio_accel(iio_dir) : NULL;

	static const AtlProxySensor as_proxy[ATL_BASE_COUNT] = {ATL_PROXY_ACCEL, ATL_PROXY_LIGHT, ATL_PROXY_PROXIMITY, ATL_PROXY_COMPASS};
	gboolean any_real = FALSE;
	for (int i = 0; i < ATL_BASE_COUNT; i++) {
		sources[i] = ATL_SOURCE_NONE;
		if (i == ATL_BASE_ACCEL && iio)
			sources[i] = ATL_SOURCE_IIO;
		else if (proxy && atl_sensor_proxy_has(proxy, as_proxy[i]))
			sources[i] = ATL_SOURCE_PROXY;
		if (sources[i] != ATL_SOURCE_NONE)
			any_real = TRUE;
	}
	/* auto (-1): virtual sensors only on a machine with no real sensor at all */
	if (virtual_mode == 1 || (virtual_mode == -1 && !any_real))
		for (int i = 0; i < ATL_BASE_COUNT; i++)
			if (virtual_mode == 1 || sources[i] == ATL_SOURCE_NONE)
				sources[i] = ATL_SOURCE_VIRTUAL;

	g_debug("ATL sensors: accel=%s light=%s proximity=%s compass=%s",
	        atl_sensors_source_name(sources[0]), atl_sensors_source_name(sources[1]),
	        atl_sensors_source_name(sources[2]), atl_sensors_source_name(sources[3]));
}

void atl_sensors_init(void)
{
	if (g_once_init_enter(&inited)) {
		const char *bus = getenv("ATL_SENSOR_PROXY_BUS");
		GDBusConnection *c = NULL;
		if (!bus || !strcmp(bus, "system"))
			c = g_bus_get_sync(G_BUS_TYPE_SYSTEM, NULL, NULL);
		else if (!strcmp(bus, "session"))
			c = g_bus_get_sync(G_BUS_TYPE_SESSION, NULL, NULL);
		const char *dir = getenv("ATL_IIO_SYSFS_DIR");
		const char *v = getenv("ATL_VIRTUAL_SENSORS");
		int mode = -1;
		if (v && *v)
			mode = atoi(v) ? 1 : 0;
		setup(c, ATL_SENSOR_PROXY_NAME, dir ? dir : "/sys/bus/iio/devices", mode);
		if (c)
			g_object_unref(c); /* the proxies keep their own reference */
		atl_virtual_sensors_dbus_export();
		g_once_init_leave(&inited, 1);
	}
}

void atl_sensors_init_custom(GDBusConnection *c, const char *name, const char *iio_dir, int virtual_mode)
{
	if (g_once_init_enter(&inited)) {
		setup(c, name, iio_dir, virtual_mode);
		g_once_init_leave(&inited, 1);
	}
}

AtlSensorSource atl_sensors_source(AtlBaseSensor which)
{
	atl_sensors_init();
	return which < ATL_BASE_COUNT ? sources[which] : ATL_SOURCE_NONE;
}

/* ---- reading ---- */

static gboolean read_locked(AtlBaseSensor which, float *v)
{
	switch (which) {
		case ATL_BASE_ACCEL:
			switch (sources[which]) {
				case ATL_SOURCE_IIO:
					return read_iio_accel(v);
				case ATL_SOURCE_PROXY: {
					char *o = atl_sensor_proxy_orientation(proxy);
					gboolean ok = atl_sensors_orientation_to_gravity(o, v);
					g_free(o);
					return ok;
				}
				case ATL_SOURCE_VIRTUAL:
					read_virtual_accel(v);
					return TRUE;
				default:
					return FALSE;
			}
		case ATL_BASE_LIGHT:
			if (sources[which] == ATL_SOURCE_PROXY)
				v[0] = atl_sensor_proxy_light(proxy, NULL);
			else if (sources[which] == ATL_SOURCE_VIRTUAL)
				v[0] = virt.light;
			else
				return FALSE;
			return TRUE;
		case ATL_BASE_PROXIMITY:
			if (sources[which] == ATL_SOURCE_PROXY)
				v[0] = atl_sensor_proxy_proximity_near(proxy) ? 0.0f : ATL_PROXIMITY_FAR_CM;
			else if (sources[which] == ATL_SOURCE_VIRTUAL)
				v[0] = virt.near ? 0.0f : ATL_PROXIMITY_FAR_CM;
			else
				return FALSE;
			return TRUE;
		case ATL_BASE_COMPASS:
			if (sources[which] == ATL_SOURCE_PROXY) {
				double h = atl_sensor_proxy_heading(proxy);
				if (h < 0)
					return FALSE;
				v[0] = h;
			} else if (sources[which] == ATL_SOURCE_VIRTUAL)
				v[0] = virt.heading;
			else
				return FALSE;
			return TRUE;
		default:
			return FALSE;
	}
}

gboolean atl_sensors_read(AtlBaseSensor which, float *values)
{
	atl_sensors_init();
	if (which >= ATL_BASE_COUNT)
		return FALSE;
	g_mutex_lock(&lock);
	gboolean ok = read_locked(which, values);
	g_mutex_unlock(&lock);
	return ok;
}

static gint64 now_ns(void)
{
	struct timespec t;
	clock_gettime(CLOCK_BOOTTIME, &t); /* SystemClock.elapsedRealtimeNanos */
	return (gint64)t.tv_sec * 1000000000 + t.tv_nsec;
}

static gboolean tick(gpointer data)
{
	Sub *s = data;
	float v[3] = {0, 0, 0};
	int n = n_values_of[s->which];
	g_mutex_lock(&lock);
	gboolean ok = read_locked(s->which, v);
	g_mutex_unlock(&lock);
	if (!ok)
		return G_SOURCE_CONTINUE;
	/* the accelerometer is continuous; the others report on change */
	if (s->which != ATL_BASE_ACCEL && s->have_last && !memcmp(v, s->last, n * sizeof(float)))
		return G_SOURCE_CONTINUE;
	memcpy(s->last, v, sizeof(v));
	s->have_last = TRUE;
	s->cb(s->which, v, n, now_ns(), s->data);
	return G_SOURCE_CONTINUE;
}

static void sub_destroy(gpointer data)
{
	Sub *s = data;
	static const AtlProxySensor as_proxy[ATL_BASE_COUNT] = {ATL_PROXY_ACCEL, ATL_PROXY_LIGHT, ATL_PROXY_PROXIMITY, ATL_PROXY_COMPASS};
	if (s->source == ATL_SOURCE_PROXY && proxy)
		atl_sensor_proxy_release(proxy, as_proxy[s->which]);
	if (s->destroy)
		s->destroy(s->data);
	g_free(s);
}

guint atl_sensors_subscribe(AtlBaseSensor which, guint period_ms, AtlSensorCallback cb, gpointer user_data, GDestroyNotify destroy)
{
	static const AtlProxySensor as_proxy[ATL_BASE_COUNT] = {ATL_PROXY_ACCEL, ATL_PROXY_LIGHT, ATL_PROXY_PROXIMITY, ATL_PROXY_COMPASS};
	atl_sensors_init();
	if (which >= ATL_BASE_COUNT || sources[which] == ATL_SOURCE_NONE || !cb)
		return 0;
	/* very short periods can starve the UI thread */
	guint min = which == ATL_BASE_ACCEL ? 10 : 50;
	if (period_ms < min)
		period_ms = min;

	Sub *s = g_new0(Sub, 1);
	s->which = which;
	s->cb = cb;
	s->data = user_data;
	s->destroy = destroy;
	s->source = sources[which];
	if (s->source == ATL_SOURCE_PROXY)
		atl_sensor_proxy_claim(proxy, as_proxy[which]);

	GSource *src = g_timeout_source_new(period_ms);
	g_source_set_callback(src, tick, s, sub_destroy);
	g_source_set_ready_time(src, g_get_monotonic_time()); /* first value right away */
	g_mutex_lock(&lock);
	s->id = next_id++;
	guint id = s->id;
	g_hash_table_insert(subs, GUINT_TO_POINTER(id), s);
	s->source_id = g_source_attach(src, NULL);
	g_mutex_unlock(&lock);
	g_source_unref(src);
	return id;
}

void atl_sensors_unsubscribe(guint id)
{
	if (!id)
		return;
	atl_sensors_init();
	g_mutex_lock(&lock);
	Sub *s = g_hash_table_lookup(subs, GUINT_TO_POINTER(id));
	if (s)
		g_hash_table_remove(subs, GUINT_TO_POINTER(id));
	guint source_id = s ? s->source_id : 0;
	g_mutex_unlock(&lock);
	if (source_id) {
		GSource *src = g_main_context_find_source_by_id(NULL, source_id);
		if (src)
			g_source_destroy(src); /* frees s through sub_destroy */
	}
}

/* ---- virtual controls ---- */

gboolean atl_sensors_virtual_set_orientation(const char *o)
{
	float g[3];
	if (!atl_sensors_orientation_to_gravity(o, g) || !strcmp(o, "undefined"))
		return FALSE;
	atl_sensors_init();
	g_mutex_lock(&lock);
	g_strlcpy(virt.orientation, o, sizeof(virt.orientation));
	memcpy(virt.base, g, sizeof(g));
	g_mutex_unlock(&lock);
	return TRUE;
}

char *atl_sensors_virtual_get_orientation(void)
{
	atl_sensors_init();
	g_mutex_lock(&lock);
	char *o = g_strdup(virt.orientation);
	g_mutex_unlock(&lock);
	return o;
}

void atl_sensors_virtual_set_tilt(double pitch, double roll)
{
	atl_sensors_init();
	g_mutex_lock(&lock);
	virt.pitch = CLAMP(pitch, -180.0, 180.0);
	virt.roll = CLAMP(roll, -180.0, 180.0);
	g_mutex_unlock(&lock);
}

void atl_sensors_virtual_shake(double seconds)
{
	atl_sensors_init();
	g_mutex_lock(&lock);
	virt.shake_until_us = g_get_monotonic_time() + (gint64)(CLAMP(seconds, 0.0, 10.0) * 1e6);
	g_mutex_unlock(&lock);
}

void atl_sensors_virtual_set_light(double lux)
{
	atl_sensors_init();
	g_mutex_lock(&lock);
	virt.light = MAX(lux, 0.0);
	g_mutex_unlock(&lock);
}

void atl_sensors_virtual_set_proximity(gboolean near)
{
	atl_sensors_init();
	g_mutex_lock(&lock);
	virt.near = near;
	g_mutex_unlock(&lock);
}

void atl_sensors_virtual_set_heading(double degrees)
{
	atl_sensors_init();
	double h = fmod(degrees, 360.0);
	if (h < 0)
		h += 360.0;
	g_mutex_lock(&lock);
	virt.heading = h;
	g_mutex_unlock(&lock);
}

void atl_sensors_virtual_reset(void)
{
	atl_sensors_init();
	g_mutex_lock(&lock);
	virtual_defaults();
	g_mutex_unlock(&lock);
}

/* ---- mock location ---- */

void atl_sensors_mock_location_set(double lat, double lon, double alt, double accuracy)
{
	atl_sensors_init();
	g_mutex_lock(&lock);
	mock.set = TRUE;
	mock.lat = CLAMP(lat, -90.0, 90.0);
	mock.lon = CLAMP(lon, -180.0, 180.0);
	mock.alt = alt;
	mock.acc = accuracy > 0 ? accuracy : 5.0;
	g_mutex_unlock(&lock);
}

void atl_sensors_mock_location_clear(void)
{
	atl_sensors_init();
	g_mutex_lock(&lock);
	mock.set = FALSE;
	g_mutex_unlock(&lock);
}

gboolean atl_sensors_mock_location_get(double *lat, double *lon, double *alt, double *accuracy)
{
	atl_sensors_init();
	g_mutex_lock(&lock);
	gboolean set = mock.set;
	if (set) {
		*lat = mock.lat;
		*lon = mock.lon;
		*alt = mock.alt;
		*accuracy = mock.acc;
	}
	g_mutex_unlock(&lock);
	return set;
}
