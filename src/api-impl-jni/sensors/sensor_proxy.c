// SPDX-License-Identifier: GPL-3.0-only
#include "sensor_proxy.h"

#include <string.h>

struct AtlSensorProxy {
	GDBusProxy *main;    /* accelerometer, light, proximity */
	GDBusProxy *compass;
	GMutex lock;
	int claims[ATL_PROXY_N];
	AtlSensorProxyChanged changed;
	gpointer changed_data;
};

static const char *claim_method[ATL_PROXY_N] = {"ClaimAccelerometer", "ClaimLight", "ClaimProximity", "ClaimCompass"};
static const char *release_method[ATL_PROXY_N] = {"ReleaseAccelerometer", "ReleaseLight", "ReleaseProximity", "ReleaseCompass"};
static const char *has_property[ATL_PROXY_N] = {"HasAccelerometer", "HasAmbientLight", "HasProximity", "HasCompass"};

static GDBusProxy *proxy_for(AtlSensorProxy *p, AtlProxySensor which)
{
	return which == ATL_PROXY_COMPASS ? p->compass : p->main;
}

static void on_properties_changed(GDBusProxy *gproxy, GVariant *changed, GStrv invalidated, AtlSensorProxy *p)
{
	GVariantIter iter;
	const char *key;
	GVariant *value;
	g_variant_iter_init(&iter, changed);
	while (g_variant_iter_next(&iter, "{&sv}", &key, &value)) {
		int which = -1;
		if (!strcmp(key, "AccelerometerOrientation") || !strcmp(key, "HasAccelerometer"))
			which = ATL_PROXY_ACCEL;
		else if (!strcmp(key, "LightLevel") || !strcmp(key, "LightLevelUnit") || !strcmp(key, "HasAmbientLight"))
			which = ATL_PROXY_LIGHT;
		else if (!strcmp(key, "ProximityNear") || !strcmp(key, "HasProximity"))
			which = ATL_PROXY_PROXIMITY;
		else if (!strcmp(key, "CompassHeading") || !strcmp(key, "HasCompass"))
			which = ATL_PROXY_COMPASS;
		g_variant_unref(value);
		if (which >= 0 && p->changed)
			p->changed(p, which, p->changed_data);
	}
}

static GDBusProxy *make_proxy(GDBusConnection *c, const char *name, const char *path, const char *iface, GError **error)
{
	return g_dbus_proxy_new_sync(c, G_DBUS_PROXY_FLAGS_DO_NOT_AUTO_START, NULL, name, path, iface, NULL, error);
}

AtlSensorProxy *atl_sensor_proxy_new(GDBusConnection *connection, const char *bus_name, GError **error)
{
	GError *err = NULL;
	AtlSensorProxy *p = g_new0(AtlSensorProxy, 1);
	g_mutex_init(&p->lock);
	p->main = make_proxy(connection, bus_name, ATL_SENSOR_PROXY_PATH, ATL_SENSOR_PROXY_IFACE, &err);
	if (!p->main) {
		g_propagate_error(error, err);
		g_mutex_clear(&p->lock);
		g_free(p);
		return NULL;
	}
	p->compass = make_proxy(connection, bus_name, ATL_SENSOR_PROXY_COMPASS_PATH, ATL_SENSOR_PROXY_COMPASS_IFACE, NULL);
	g_signal_connect(p->main, "g-properties-changed", G_CALLBACK(on_properties_changed), p);
	if (p->compass)
		g_signal_connect(p->compass, "g-properties-changed", G_CALLBACK(on_properties_changed), p);
	return p;
}

void atl_sensor_proxy_free(AtlSensorProxy *p)
{
	if (!p)
		return;
	for (int i = 0; i < ATL_PROXY_N; i++)
		if (p->claims[i] > 0 && proxy_for(p, i))
			g_dbus_proxy_call(proxy_for(p, i), release_method[i], NULL, G_DBUS_CALL_FLAGS_NONE, -1, NULL, NULL, NULL);
	g_signal_handlers_disconnect_by_data(p->main, p);
	g_object_unref(p->main);
	if (p->compass) {
		g_signal_handlers_disconnect_by_data(p->compass, p);
		g_object_unref(p->compass);
	}
	g_mutex_clear(&p->lock);
	g_free(p);
}

static GVariant *cached(AtlSensorProxy *p, AtlProxySensor which, const char *name, const GVariantType *type)
{
	GDBusProxy *gp = proxy_for(p, which);
	if (!gp)
		return NULL;
	GVariant *v = g_dbus_proxy_get_cached_property(gp, name);
	if (v && !g_variant_is_of_type(v, type)) {
		g_variant_unref(v);
		return NULL;
	}
	return v;
}

gboolean atl_sensor_proxy_has(AtlSensorProxy *p, AtlProxySensor which)
{
	GVariant *v = cached(p, which, has_property[which], G_VARIANT_TYPE_BOOLEAN);
	if (!v)
		return FALSE;
	gboolean has = g_variant_get_boolean(v);
	g_variant_unref(v);
	return has;
}

void atl_sensor_proxy_claim(AtlSensorProxy *p, AtlProxySensor which)
{
	GDBusProxy *gp = proxy_for(p, which);
	if (!gp)
		return;
	g_mutex_lock(&p->lock);
	gboolean first = p->claims[which]++ == 0;
	g_mutex_unlock(&p->lock);
	if (first)
		g_dbus_proxy_call(gp, claim_method[which], NULL, G_DBUS_CALL_FLAGS_NONE, -1, NULL, NULL, NULL);
}

void atl_sensor_proxy_release(AtlSensorProxy *p, AtlProxySensor which)
{
	GDBusProxy *gp = proxy_for(p, which);
	if (!gp)
		return;
	g_mutex_lock(&p->lock);
	gboolean last = p->claims[which] > 0 && --p->claims[which] == 0;
	g_mutex_unlock(&p->lock);
	if (last)
		g_dbus_proxy_call(gp, release_method[which], NULL, G_DBUS_CALL_FLAGS_NONE, -1, NULL, NULL, NULL);
}

char *atl_sensor_proxy_orientation(AtlSensorProxy *p)
{
	GVariant *v = cached(p, ATL_PROXY_ACCEL, "AccelerometerOrientation", G_VARIANT_TYPE_STRING);
	char *s = g_strdup(v ? g_variant_get_string(v, NULL) : "undefined");
	if (v)
		g_variant_unref(v);
	return s;
}

double atl_sensor_proxy_light(AtlSensorProxy *p, gboolean *is_lux)
{
	GVariant *unit = cached(p, ATL_PROXY_LIGHT, "LightLevelUnit", G_VARIANT_TYPE_STRING);
	if (is_lux)
		*is_lux = !unit || !strcmp(g_variant_get_string(unit, NULL), "lux");
	if (unit)
		g_variant_unref(unit);
	GVariant *v = cached(p, ATL_PROXY_LIGHT, "LightLevel", G_VARIANT_TYPE_DOUBLE);
	double level = v ? g_variant_get_double(v) : 0.0;
	if (v)
		g_variant_unref(v);
	return level;
}

gboolean atl_sensor_proxy_proximity_near(AtlSensorProxy *p)
{
	GVariant *v = cached(p, ATL_PROXY_PROXIMITY, "ProximityNear", G_VARIANT_TYPE_BOOLEAN);
	gboolean near = v ? g_variant_get_boolean(v) : FALSE;
	if (v)
		g_variant_unref(v);
	return near;
}

double atl_sensor_proxy_heading(AtlSensorProxy *p)
{
	GVariant *v = cached(p, ATL_PROXY_COMPASS, "CompassHeading", G_VARIANT_TYPE_DOUBLE);
	double h = v ? g_variant_get_double(v) : -1.0;
	if (v)
		g_variant_unref(v);
	return h;
}

void atl_sensor_proxy_set_changed_callback(AtlSensorProxy *p, AtlSensorProxyChanged cb, gpointer user_data)
{
	p->changed = cb;
	p->changed_data = user_data;
}
