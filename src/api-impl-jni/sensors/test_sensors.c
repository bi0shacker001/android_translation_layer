// SPDX-License-Identifier: GPL-3.0-only
// Unit test for the iio-sensor-proxy client and the sensor backend (#1019, P10).
// A mock net.hadess.SensorProxy is served on one end of a socketpair; the client
// talks to it over a peer-to-peer D-Bus connection, so no bus daemon is needed.
#include "sensor_backend.h"
#include "sensor_proxy.h"

#include <glib/gstdio.h>
#include <math.h>
#include <string.h>
#include <sys/socket.h>

static const char mock_xml[] =
    "<node>"
    "<interface name='net.hadess.SensorProxy'>"
    "<method name='ClaimAccelerometer'/><method name='ReleaseAccelerometer'/>"
    "<method name='ClaimLight'/><method name='ReleaseLight'/>"
    "<method name='ClaimProximity'/><method name='ReleaseProximity'/>"
    "<property name='HasAccelerometer' type='b' access='read'/>"
    "<property name='AccelerometerOrientation' type='s' access='read'/>"
    "<property name='HasAmbientLight' type='b' access='read'/>"
    "<property name='LightLevelUnit' type='s' access='read'/>"
    "<property name='LightLevel' type='d' access='read'/>"
    "<property name='HasProximity' type='b' access='read'/>"
    "<property name='ProximityNear' type='b' access='read'/>"
    "</interface>"
    "<interface name='net.hadess.SensorProxy.Compass'>"
    "<method name='ClaimCompass'/><method name='ReleaseCompass'/>"
    "<property name='HasCompass' type='b' access='read'/>"
    "<property name='CompassHeading' type='d' access='read'/>"
    "</interface>"
    "</node>";

static struct {
	char orientation[16];
	double light;
	double heading;
	volatile int claim_accel, release_accel, claim_light, release_light;
} mock = {"normal", 123.0, 90.0};

static void mock_call(GDBusConnection *c, const char *sender, const char *path, const char *iface,
                      const char *method, GVariant *params, GDBusMethodInvocation *inv, gpointer data)
{
	if (!strcmp(method, "ClaimAccelerometer"))
		mock.claim_accel++;
	else if (!strcmp(method, "ReleaseAccelerometer"))
		mock.release_accel++;
	else if (!strcmp(method, "ClaimLight"))
		mock.claim_light++;
	else if (!strcmp(method, "ReleaseLight"))
		mock.release_light++;
	g_dbus_method_invocation_return_value(inv, NULL);
}

static GVariant *mock_get(GDBusConnection *c, const char *sender, const char *path, const char *iface,
                          const char *prop, GError **error, gpointer data)
{
	if (!strcmp(prop, "HasAccelerometer") || !strcmp(prop, "HasAmbientLight") || !strcmp(prop, "HasCompass"))
		return g_variant_new_boolean(TRUE);
	if (!strcmp(prop, "HasProximity") || !strcmp(prop, "ProximityNear"))
		return g_variant_new_boolean(FALSE);
	if (!strcmp(prop, "AccelerometerOrientation"))
		return g_variant_new_string(mock.orientation);
	if (!strcmp(prop, "LightLevelUnit"))
		return g_variant_new_string("lux");
	if (!strcmp(prop, "LightLevel"))
		return g_variant_new_double(mock.light);
	if (!strcmp(prop, "CompassHeading"))
		return g_variant_new_double(mock.heading);
	g_set_error(error, G_DBUS_ERROR, G_DBUS_ERROR_UNKNOWN_PROPERTY, "%s", prop);
	return NULL;
}

static const GDBusInterfaceVTable mock_vtable = {mock_call, mock_get, NULL};

static gint mock_ready;

static gpointer mock_thread(gpointer data)
{
	GDBusConnection *server = data;
	GMainContext *ctx = g_main_context_new();
	g_main_context_push_thread_default(ctx);
	GDBusNodeInfo *info = g_dbus_node_info_new_for_xml(mock_xml, NULL);
	g_assert_nonnull(info);
	g_assert_cmpuint(g_dbus_connection_register_object(server, ATL_SENSOR_PROXY_PATH, info->interfaces[0], &mock_vtable, NULL, NULL, NULL), >, 0);
	g_assert_cmpuint(g_dbus_connection_register_object(server, ATL_SENSOR_PROXY_COMPASS_PATH, info->interfaces[1], &mock_vtable, NULL, NULL, NULL), >, 0);
	g_atomic_int_set(&mock_ready, 1);
	GMainLoop *loop = g_main_loop_new(ctx, FALSE);
	g_main_loop_run(loop);
	return NULL;
}

static void emit_changed(GDBusConnection *server, const char *path, const char *iface, const char *prop, GVariant *value)
{
	GVariantBuilder b;
	g_variant_builder_init(&b, G_VARIANT_TYPE("a{sv}"));
	g_variant_builder_add(&b, "{sv}", prop, value);
	g_dbus_connection_emit_signal(server, NULL, path, "org.freedesktop.DBus.Properties", "PropertiesChanged",
	                              g_variant_new("(sa{sv}as)", iface, &b, NULL), NULL);
}

static void spin(int ms)
{
	gint64 end = g_get_monotonic_time() + ms * 1000;
	while (g_get_monotonic_time() < end)
		g_main_context_iteration(NULL, FALSE), g_usleep(1000);
}

static gboolean spin_until(gboolean (*cond)(void), int ms)
{
	gint64 end = g_get_monotonic_time() + ms * 1000;
	while (g_get_monotonic_time() < end) {
		if (cond())
			return TRUE;
		g_main_context_iteration(NULL, FALSE);
		g_usleep(1000);
	}
	return cond();
}

static void connected(GObject *src, GAsyncResult *res, gpointer out)
{
	GError *error = NULL;
	*(GDBusConnection **)out = g_dbus_connection_new_finish(res, &error);
	g_assert_no_error(error);
}

static void make_pair(GDBusConnection **server, GDBusConnection **client)
{
	int fds[2];
	g_assert_cmpint(socketpair(AF_UNIX, SOCK_STREAM, 0, fds), ==, 0);
	GSocket *s0 = g_socket_new_from_fd(fds[0], NULL);
	GSocket *s1 = g_socket_new_from_fd(fds[1], NULL);
	GSocketConnection *c0 = g_socket_connection_factory_create_connection(s0);
	GSocketConnection *c1 = g_socket_connection_factory_create_connection(s1);
	char *guid = g_dbus_generate_guid();
	*server = *client = NULL;
	g_dbus_connection_new(G_IO_STREAM(c0), guid,
	                      G_DBUS_CONNECTION_FLAGS_AUTHENTICATION_SERVER | G_DBUS_CONNECTION_FLAGS_AUTHENTICATION_ALLOW_ANONYMOUS,
	                      NULL, NULL, connected, server);
	g_dbus_connection_new(G_IO_STREAM(c1), NULL, G_DBUS_CONNECTION_FLAGS_AUTHENTICATION_CLIENT, NULL, NULL, connected, client);
	gint64 end = g_get_monotonic_time() + 5 * G_USEC_PER_SEC;
	while ((!*server || !*client) && g_get_monotonic_time() < end)
		g_main_context_iteration(NULL, TRUE);
	g_assert_nonnull(*server);
	g_assert_nonnull(*client);
	g_free(guid);
	g_object_unref(s0);
	g_object_unref(s1);
	g_object_unref(c0);
	g_object_unref(c1);
}

static int changed_accel;
static void on_changed(AtlSensorProxy *p, AtlProxySensor which, gpointer data)
{
	if (which == ATL_PROXY_ACCEL)
		changed_accel++;
}
static gboolean accel_changed(void) { return changed_accel > 0; }
static gboolean accel_claimed(void) { return mock.claim_accel == 1; }
static gboolean accel_released(void) { return mock.release_accel == 1; }

static float last_accel[3];
static float last_light = -1;
static int n_accel, n_light;
static void on_reading(AtlBaseSensor which, const float *v, int n, gint64 ts, gpointer data)
{
	g_assert_cmpint(ts, >, 0);
	if (which == ATL_BASE_ACCEL) {
		memcpy(last_accel, v, sizeof(last_accel));
		n_accel++;
	} else if (which == ATL_BASE_LIGHT) {
		last_light = v[0];
		n_light++;
	}
}
static gboolean got_accel(void) { return n_accel > 0; }
static gboolean got_light(void) { return n_light > 0; }
static gboolean accel_is_right_up(void) { return last_accel[0] > 9.0f; }
static gboolean light_is_456(void) { return fabsf(last_light - 456.0f) < 0.01f; }

static void approx(const float *v, float x, float y, float z)
{
	if (fabsf(v[0] - x) > 0.05f || fabsf(v[1] - y) > 0.05f || fabsf(v[2] - z) > 0.05f)
		g_error("expected (%.2f, %.2f, %.2f), got (%.2f, %.2f, %.2f)", x, y, z, v[0], v[1], v[2]);
}

static float v_accel[3], v_one[ATL_BASE_COUNT];
static int v_n[ATL_BASE_COUNT];
static void on_virtual(AtlBaseSensor which, const float *v, int n, gint64 ts, gpointer data)
{
	if (which == ATL_BASE_ACCEL)
		memcpy(v_accel, v, sizeof(v_accel));
	else
		v_one[which] = v[0];
	v_n[which]++;
}
static gboolean all_virtual_seen(void) { return v_n[0] && v_n[1] && v_n[2] && v_n[3]; }

static void settle(void)
{
	int seen = v_n[ATL_BASE_ACCEL];
	gint64 end = g_get_monotonic_time() + 3 * G_USEC_PER_SEC;
	while (v_n[ATL_BASE_ACCEL] < seen + 3 && g_get_monotonic_time() < end) {
		g_main_context_iteration(NULL, FALSE);
		g_usleep(1000);
	}
	spin(120);
}

static int test_virtual(void)
{
	char *empty_dir = g_dir_make_tmp("atl-iio-XXXXXX", NULL);
	atl_sensors_init_custom(NULL, NULL, empty_dir, -1); /* no proxy, no IIO: a desktop */
	for (int i = 0; i < ATL_BASE_COUNT; i++)
		g_assert_cmpint(atl_sensors_source(i), ==, ATL_SOURCE_VIRTUAL);
	guint ids[ATL_BASE_COUNT];
	for (int i = 0; i < ATL_BASE_COUNT; i++)
		g_assert_cmpuint((ids[i] = atl_sensors_subscribe(i, 20, on_virtual, NULL, NULL)), >, 0);
	g_assert_true(spin_until(all_virtual_seen, 3000));
	approx(v_accel, 0, ATL_STANDARD_GRAVITY, 0); /* upright, like a monitor */
	g_assert_cmpfloat_with_epsilon(v_one[ATL_BASE_LIGHT], 300.0, 0.01);
	g_assert_cmpfloat_with_epsilon(v_one[ATL_BASE_PROXIMITY], ATL_PROXIMITY_FAR_CM, 0.01);
	g_assert_cmpfloat_with_epsilon(v_one[ATL_BASE_COMPASS], 0.0, 0.01);

	g_assert_true(atl_sensors_virtual_set_orientation("left-up"));
	settle();
	approx(v_accel, -ATL_STANDARD_GRAVITY, 0, 0);
	g_assert_false(atl_sensors_virtual_set_orientation("upside"));

	g_assert_true(atl_sensors_virtual_set_orientation("face-up"));
	atl_sensors_virtual_set_tilt(30, 0); /* top edge raised */
	settle();
	approx(v_accel, 0, ATL_STANDARD_GRAVITY * 0.5f, ATL_STANDARD_GRAVITY * 0.8660254f);
	atl_sensors_virtual_set_tilt(0, 30); /* right edge raised */
	settle();
	approx(v_accel, ATL_STANDARD_GRAVITY * 0.5f, 0, ATL_STANDARD_GRAVITY * 0.8660254f);
	atl_sensors_virtual_set_tilt(0, 0);

	atl_sensors_virtual_shake(1.0);
	float peak = 0;
	gint64 end = g_get_monotonic_time() + 500 * 1000;
	while (g_get_monotonic_time() < end) {
		g_main_context_iteration(NULL, FALSE);
		peak = MAX(peak, fabsf(v_accel[0]));
		g_usleep(1000);
	}
	g_assert_cmpfloat(peak, >, 3.0f);
	spin(700);
	settle();
	approx(v_accel, 0, 0, ATL_STANDARD_GRAVITY);

	atl_sensors_virtual_set_light(10);
	atl_sensors_virtual_set_proximity(TRUE);
	atl_sensors_virtual_set_heading(-90); /* normalised to 270 */
	settle();
	g_assert_cmpfloat_with_epsilon(v_one[ATL_BASE_LIGHT], 10.0, 0.01);
	g_assert_cmpfloat_with_epsilon(v_one[ATL_BASE_PROXIMITY], 0.0, 0.01);
	g_assert_cmpfloat_with_epsilon(v_one[ATL_BASE_COMPASS], 270.0, 0.01);

	atl_sensors_virtual_reset();
	settle();
	approx(v_accel, 0, ATL_STANDARD_GRAVITY, 0);
	for (int i = 0; i < ATL_BASE_COUNT; i++)
		atl_sensors_unsubscribe(ids[i]);
	g_rmdir(empty_dir);
	g_free(empty_dir);
	g_print("ok 4 virtual sensors\n");
	return 0;
}

static void write_file(const char *dir, const char *name, const char *content)
{
	char *path = g_build_filename(dir, name, NULL);
	g_assert_true(g_file_set_contents(path, content, -1, NULL));
	g_free(path);
}

static int test_iio(void)
{
	char *root = g_dir_make_tmp("atl-iio-XXXXXX", NULL);
	char *other = g_build_filename(root, "iio:device0", NULL); /* a light sensor: ignored */
	char *dev = g_build_filename(root, "iio:device1", NULL);
	g_assert_cmpint(g_mkdir(other, 0755), ==, 0);
	g_assert_cmpint(g_mkdir(dev, 0755), ==, 0);
	write_file(other, "in_illuminance_raw", "100\n");
	/* upright: the chip reports gravity as -1 g on its own Y axis */
	write_file(dev, "in_accel_x_raw", "0\n");
	write_file(dev, "in_accel_y_raw", "-1000\n");
	write_file(dev, "in_accel_z_raw", "0\n");
	write_file(dev, "in_accel_scale", "0.009806650\n");
	/* chip Y is the device's X */
	write_file(dev, "in_mount_matrix", "0, 1, 0; -1, 0, 0; 0, 0, 1\n");
	atl_sensors_init_custom(NULL, NULL, root, -1);
	g_assert_cmpint(atl_sensors_source(ATL_BASE_ACCEL), ==, ATL_SOURCE_IIO);
	g_assert_cmpint(atl_sensors_source(ATL_BASE_LIGHT), ==, ATL_SOURCE_NONE);
	float v[3];
	g_assert_true(atl_sensors_read(ATL_BASE_ACCEL, v));
	approx(v, ATL_STANDARD_GRAVITY, 0, 0);
	write_file(dev, "in_accel_z_raw", "-1000\n");
	write_file(dev, "in_accel_y_raw", "0\n");
	g_assert_true(atl_sensors_read(ATL_BASE_ACCEL, v));
	approx(v, 0, 0, ATL_STANDARD_GRAVITY);
	g_print("ok 5 IIO accelerometer\n");
	return 0;
}

int main(int argc, char **argv)
{
	if (argc > 1 && !strcmp(argv[1], "virtual"))
		return test_virtual();
	if (argc > 1 && !strcmp(argv[1], "iio"))
		return test_iio();

	GDBusConnection *server, *client;
	make_pair(&server, &client);

	/* the mock answers from its own thread and main context, so the client's
	 * synchronous calls (GetAll at construction) cannot deadlock against it */
	GThread *thread = g_thread_new("mock-sensor-proxy", mock_thread, server);
	while (!g_atomic_int_get(&mock_ready))
		g_usleep(1000);

	/* 1. the client on its own */
	GError *error = NULL;
	AtlSensorProxy *p = atl_sensor_proxy_new(client, NULL, &error);
	g_assert_no_error(error);
	g_assert_true(atl_sensor_proxy_has(p, ATL_PROXY_ACCEL));
	g_assert_true(atl_sensor_proxy_has(p, ATL_PROXY_LIGHT));
	g_assert_false(atl_sensor_proxy_has(p, ATL_PROXY_PROXIMITY));
	g_assert_true(atl_sensor_proxy_has(p, ATL_PROXY_COMPASS));
	char *o = atl_sensor_proxy_orientation(p);
	g_assert_cmpstr(o, ==, "normal");
	g_free(o);
	gboolean lux = FALSE;
	g_assert_cmpfloat_with_epsilon(atl_sensor_proxy_light(p, &lux), 123.0, 0.001);
	g_assert_true(lux);
	g_assert_cmpfloat_with_epsilon(atl_sensor_proxy_heading(p), 90.0, 0.001);

	atl_sensor_proxy_set_changed_callback(p, on_changed, NULL);
	g_strlcpy(mock.orientation, "left-up", sizeof(mock.orientation));
	emit_changed(server, ATL_SENSOR_PROXY_PATH, ATL_SENSOR_PROXY_IFACE, "AccelerometerOrientation", g_variant_new_string("left-up"));
	g_assert_true(spin_until(accel_changed, 3000));
	o = atl_sensor_proxy_orientation(p);
	g_assert_cmpstr(o, ==, "left-up");
	g_free(o);

	/* claims are refcounted: one Claim, one Release */
	atl_sensor_proxy_claim(p, ATL_PROXY_ACCEL);
	atl_sensor_proxy_claim(p, ATL_PROXY_ACCEL);
	g_assert_true(spin_until(accel_claimed, 3000));
	atl_sensor_proxy_release(p, ATL_PROXY_ACCEL);
	spin(100);
	g_assert_cmpint(mock.release_accel, ==, 0);
	atl_sensor_proxy_release(p, ATL_PROXY_ACCEL);
	g_assert_true(spin_until(accel_released, 3000));
	g_assert_cmpint(mock.claim_accel, ==, 1);
	atl_sensor_proxy_free(p);
	g_print("ok 1 iio-sensor-proxy client\n");

	/* 2. orientation to gravity */
	float g[3];
	g_assert_true(atl_sensors_orientation_to_gravity("normal", g));
	approx(g, 0, ATL_STANDARD_GRAVITY, 0);
	g_assert_true(atl_sensors_orientation_to_gravity("left-up", g));
	approx(g, -ATL_STANDARD_GRAVITY, 0, 0);
	g_assert_true(atl_sensors_orientation_to_gravity("right-up", g));
	approx(g, ATL_STANDARD_GRAVITY, 0, 0);
	g_assert_true(atl_sensors_orientation_to_gravity("undefined", g));
	approx(g, 0, 0, ATL_STANDARD_GRAVITY);
	g_assert_false(atl_sensors_orientation_to_gravity("sideways", g));
	g_print("ok 2 orientation to gravity\n");

	/* 3. the backend over the mock proxy; no sysfs accelerometer; auto virtual mode */
	char *empty_dir = g_dir_make_tmp("atl-iio-XXXXXX", NULL);
	g_assert_nonnull(empty_dir);
	mock.claim_accel = mock.release_accel = 0;
	atl_sensors_init_custom(client, NULL, empty_dir, -1);
	g_assert_cmpint(atl_sensors_source(ATL_BASE_ACCEL), ==, ATL_SOURCE_PROXY);
	g_assert_cmpint(atl_sensors_source(ATL_BASE_LIGHT), ==, ATL_SOURCE_PROXY);
	g_assert_cmpint(atl_sensors_source(ATL_BASE_PROXIMITY), ==, ATL_SOURCE_NONE); /* a real sensor exists, so no virtual one */
	g_assert_cmpint(atl_sensors_source(ATL_BASE_COMPASS), ==, ATL_SOURCE_PROXY);

	guint a = atl_sensors_subscribe(ATL_BASE_ACCEL, 20, on_reading, NULL, NULL);
	guint l = atl_sensors_subscribe(ATL_BASE_LIGHT, 50, on_reading, NULL, NULL);
	g_assert_cmpuint(a, >, 0);
	g_assert_cmpuint(l, >, 0);
	g_assert_cmpuint(atl_sensors_subscribe(ATL_BASE_PROXIMITY, 50, on_reading, NULL, NULL), ==, 0);
	g_assert_true(spin_until(got_accel, 3000));
	g_assert_true(spin_until(got_light, 3000));
	g_assert_true(spin_until(accel_claimed, 3000));
	approx(last_accel, -ATL_STANDARD_GRAVITY, 0, 0); /* left-up from part 1 */
	g_assert_cmpfloat_with_epsilon(last_light, 123.0, 0.01);

	g_strlcpy(mock.orientation, "right-up", sizeof(mock.orientation));
	emit_changed(server, ATL_SENSOR_PROXY_PATH, ATL_SENSOR_PROXY_IFACE, "AccelerometerOrientation", g_variant_new_string("right-up"));
	g_assert_true(spin_until(accel_is_right_up, 3000));
	mock.light = 456.0;
	emit_changed(server, ATL_SENSOR_PROXY_PATH, ATL_SENSOR_PROXY_IFACE, "LightLevel", g_variant_new_double(456.0));
	g_assert_true(spin_until(light_is_456, 3000));

	/* light is on-change: no repeats while the level holds */
	int before = n_light;
	spin(300);
	g_assert_cmpint(n_light, ==, before);

	atl_sensors_unsubscribe(a);
	g_assert_true(spin_until(accel_released, 3000));
	int frozen = n_accel;
	spin(200);
	g_assert_cmpint(n_accel, ==, frozen);
	atl_sensors_unsubscribe(l);

	/* mock location */
	double lat, lon, alt, acc;
	g_assert_false(atl_sensors_mock_location_get(&lat, &lon, &alt, &acc));
	atl_sensors_mock_location_set(39.27, -76.73, 50, 3);
	g_assert_true(atl_sensors_mock_location_get(&lat, &lon, &alt, &acc));
	g_assert_cmpfloat_with_epsilon(lat, 39.27, 1e-9);
	g_assert_cmpfloat_with_epsilon(acc, 3, 1e-9);
	atl_sensors_mock_location_clear();
	g_assert_false(atl_sensors_mock_location_get(&lat, &lon, &alt, &acc));
	g_print("ok 3 backend over iio-sensor-proxy\n");

	g_rmdir(empty_dir);
	g_free(empty_dir);
	(void)thread;
	return 0;
}
