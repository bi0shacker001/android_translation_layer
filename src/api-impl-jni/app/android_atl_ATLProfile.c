#include <gio/gio.h>
#include <jni.h>
#include <stdio.h>
#include <string.h>

#include "../defines.h"
#include "../util.h"
#include "../generated_headers/android_atl_ATLProfile.h"

/*
 * Cross-profile requests (doc/Profiles.md "Requests that cross a profile boundary"): ATL never
 * performs them itself, it asks the ATL runtime service (doc/RuntimeService.md, Request).
 * Anything other than a clear "allow" from the service, including no service on the bus, is
 * a refusal.
 */

#define SERVICE_NAME "com.oniimediaworks.rainbow.Android1"
#define SERVICE_PATH "/com/oniimediaworks/rainbow/Android1"
// An "ask" rule returns only when the person has answered the service's dialog.
#define REQUEST_TIMEOUT_MS (10 * 60 * 1000)

static char *dup_jstring(JNIEnv *env, jstring s)
{
	if (!s)
		return NULL;
	const char *chars = (*env)->GetStringUTFChars(env, s, NULL);
	char *copy = g_strdup(chars);
	(*env)->ReleaseStringUTFChars(env, s, chars);
	return copy;
}

JNIEXPORT jstring JNICALL Java_android_atl_ATLProfile_nativeRequest(JNIEnv *env, jclass cls, jstring service_jstr,
                                                                     jstring profile_jstr, jstring package_jstr, jboolean host,
                                                                     jobjectArray keys, jobjectArray values)
{
	g_autofree char *service = dup_jstring(env, service_jstr);
	g_autofree char *profile = dup_jstring(env, profile_jstr);
	g_autofree char *package = dup_jstring(env, package_jstr);
	if (!service)
		return _JSTRING("deny");

	GVariantBuilder target;
	g_variant_builder_init(&target, G_VARIANT_TYPE_VARDICT);
	if (host)
		g_variant_builder_add(&target, "{sv}", "host", g_variant_new_boolean(TRUE));
	else {
		if (profile)
			g_variant_builder_add(&target, "{sv}", "profile", g_variant_new_string(profile));
		if (package)
			g_variant_builder_add(&target, "{sv}", "package", g_variant_new_string(package));
	}

	GVariantBuilder payload;
	g_variant_builder_init(&payload, G_VARIANT_TYPE_VARDICT);
	jsize count = keys ? (*env)->GetArrayLength(env, keys) : 0;
	if (values && (*env)->GetArrayLength(env, values) < count)
		count = (*env)->GetArrayLength(env, values);
	for (jsize i = 0; i < count; i++) {
		g_autofree char *key = dup_jstring(env, (*env)->GetObjectArrayElement(env, keys, i));
		g_autofree char *value = dup_jstring(env, (*env)->GetObjectArrayElement(env, values, i));
		if (key && value && g_utf8_validate(value, -1, NULL))
			g_variant_builder_add(&payload, "{sv}", key, g_variant_new_string(value));
	}

	GVariant *args = g_variant_new("(sa{sv}a{sv})", service, &target, &payload);
	g_autoptr(GError) error = NULL;
	g_autoptr(GDBusConnection) bus = g_bus_get_sync(G_BUS_TYPE_SESSION, NULL, &error);
	if (!bus) {
		g_variant_unref(g_variant_ref_sink(args));
		fprintf(stderr, "ATLProfile: no session bus, refusing %s: %s\n", service, error->message);
		return _JSTRING("deny");
	}
	g_autoptr(GVariant) reply = g_dbus_connection_call_sync(bus, SERVICE_NAME, SERVICE_PATH, SERVICE_NAME, "Request", args,
	                                                        G_VARIANT_TYPE("(sa{sv})"), G_DBUS_CALL_FLAGS_NONE,
	                                                        REQUEST_TIMEOUT_MS, NULL, &error);
	if (!reply) {
		fprintf(stderr, "ATLProfile: runtime service did not allow %s: %s\n", service, error->message);
		return _JSTRING("deny");
	}
	const char *decision = NULL;
	g_variant_get(reply, "(&s@a{sv})", &decision, NULL);
	if (!strcmp(decision, "allow") || !strcmp(decision, "cancelled"))
		return _JSTRING(decision);
	return _JSTRING("deny");
}
