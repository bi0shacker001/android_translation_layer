// SPDX-License-Identifier: GPL-3.0-only
// D-Bus control of ATL's virtual sensors and mock location. Spec: VirtualSensors.md.
#include "sensor_backend.h"

#include <string.h>

#define VS_PATH "/com/oniimediaworks/rainbow/Android1/VirtualSensors"
#define VS_IFACE "com.oniimediaworks.rainbow.Android1.VirtualSensors"
#define VS_VERSION 1

static const char introspection[] =
    "<node><interface name='" VS_IFACE "'>"
    "<method name='SetOrientation'><arg name='orientation' type='s' direction='in'/></method>"
    "<method name='SetTilt'><arg name='pitch_degrees' type='d' direction='in'/><arg name='roll_degrees' type='d' direction='in'/></method>"
    "<method name='Shake'><arg name='seconds' type='d' direction='in'/></method>"
    "<method name='SetLight'><arg name='lux' type='d' direction='in'/></method>"
    "<method name='SetProximity'><arg name='near' type='b' direction='in'/></method>"
    "<method name='SetHeading'><arg name='degrees' type='d' direction='in'/></method>"
    "<method name='SetMockLocation'><arg name='latitude' type='d' direction='in'/><arg name='longitude' type='d' direction='in'/>"
    "<arg name='altitude' type='d' direction='in'/><arg name='accuracy' type='d' direction='in'/></method>"
    "<method name='ClearMockLocation'/>"
    "<method name='Reset'/>"
    "<property name='Version' type='u' access='read'/>"
    "<property name='Sources' type='a{ss}' access='read'/>"
    "<property name='Orientation' type='s' access='read'/>"
    "</interface></node>";

static const char *base_names[ATL_BASE_COUNT] = {"accelerometer", "light", "proximity", "compass"};

static void method_call(GDBusConnection *c, const char *sender, const char *path, const char *iface,
                        const char *method, GVariant *params, GDBusMethodInvocation *inv, gpointer data)
{
	if (!strcmp(method, "SetOrientation")) {
		const char *o;
		g_variant_get(params, "(&s)", &o);
		if (!atl_sensors_virtual_set_orientation(o)) {
			g_dbus_method_invocation_return_error(inv, G_DBUS_ERROR, G_DBUS_ERROR_INVALID_ARGS,
			                                      "orientation must be normal, bottom-up, left-up, right-up, face-up or face-down");
			return;
		}
	} else if (!strcmp(method, "SetTilt")) {
		double p, r;
		g_variant_get(params, "(dd)", &p, &r);
		atl_sensors_virtual_set_tilt(p, r);
	} else if (!strcmp(method, "Shake")) {
		double s;
		g_variant_get(params, "(d)", &s);
		atl_sensors_virtual_shake(s);
	} else if (!strcmp(method, "SetLight")) {
		double l;
		g_variant_get(params, "(d)", &l);
		atl_sensors_virtual_set_light(l);
	} else if (!strcmp(method, "SetProximity")) {
		gboolean n;
		g_variant_get(params, "(b)", &n);
		atl_sensors_virtual_set_proximity(n);
	} else if (!strcmp(method, "SetHeading")) {
		double h;
		g_variant_get(params, "(d)", &h);
		atl_sensors_virtual_set_heading(h);
	} else if (!strcmp(method, "SetMockLocation")) {
		double lat, lon, alt, acc;
		g_variant_get(params, "(dddd)", &lat, &lon, &alt, &acc);
		atl_sensors_mock_location_set(lat, lon, alt, acc);
	} else if (!strcmp(method, "ClearMockLocation")) {
		atl_sensors_mock_location_clear();
	} else if (!strcmp(method, "Reset")) {
		atl_sensors_virtual_reset();
	} else {
		g_dbus_method_invocation_return_error(inv, G_DBUS_ERROR, G_DBUS_ERROR_UNKNOWN_METHOD, "no method %s", method);
		return;
	}
	g_dbus_method_invocation_return_value(inv, NULL);
}

static GVariant *get_property(GDBusConnection *c, const char *sender, const char *path, const char *iface,
                              const char *prop, GError **error, gpointer data)
{
	if (!strcmp(prop, "Version"))
		return g_variant_new_uint32(VS_VERSION);
	if (!strcmp(prop, "Orientation")) {
		char *o = atl_sensors_virtual_get_orientation();
		GVariant *v = g_variant_new_string(o);
		g_free(o);
		return v;
	}
	if (!strcmp(prop, "Sources")) {
		GVariantBuilder b;
		g_variant_builder_init(&b, G_VARIANT_TYPE("a{ss}"));
		for (int i = 0; i < ATL_BASE_COUNT; i++)
			g_variant_builder_add(&b, "{ss}", base_names[i], atl_sensors_source_name(atl_sensors_source(i)));
		return g_variant_builder_end(&b);
	}
	g_set_error(error, G_DBUS_ERROR, G_DBUS_ERROR_UNKNOWN_PROPERTY, "no property %s", prop);
	return NULL;
}

static const GDBusInterfaceVTable vtable = {method_call, get_property, NULL};

void atl_virtual_sensors_dbus_export(void)
{
	static gsize done;
	if (!g_once_init_enter(&done))
		return;
	GDBusConnection *c = g_bus_get_sync(G_BUS_TYPE_SESSION, NULL, NULL);
	if (c) {
		GDBusNodeInfo *info = g_dbus_node_info_new_for_xml(introspection, NULL);
		GError *error = NULL;
		if (!g_dbus_connection_register_object(c, VS_PATH, info->interfaces[0], &vtable, NULL, NULL, &error)) {
			g_debug("ATL sensors: cannot export " VS_PATH ": %s", error->message);
			g_clear_error(&error);
		}
		g_dbus_node_info_unref(info);
		/* keep the connection: the shared session bus outlives us anyway */
	}
	g_once_init_leave(&done, 1);
}
