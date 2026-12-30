#include <fcntl.h>
#include <gio/gio.h>
#include <gio/gunixfdlist.h>
#include <jni.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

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

/*
 * atl.install (doc/RuntimeService.md, Request): an installed app's PackageInstaller session asks
 * the runtime service to install the one APK it staged. The service takes the profile and the
 * package from this process's systemd scope, never from here; what is sent is the target
 * profile ATL itself runs in, the APK as a file descriptor (GUnixFDList, D-Bus type h), and
 * optionally the package name the session announced. The call returns only after the person
 * answered the service's native question and the install ended, so it must not run on the UI
 * thread. Anything but a clear "allow" or "cancelled" from the service is a "deny".
 */
// The person has 5 minutes to answer, then the install itself runs.
#define INSTALL_TIMEOUT_MS (20 * 60 * 1000)

static jobjectArray install_result(JNIEnv *env, const char *decision, const char *error, const char *message, const char *package)
{
	jclass string_class = (*env)->FindClass(env, "java/lang/String");
	if (!string_class)
		return NULL;
	jobjectArray result = (*env)->NewObjectArray(env, 4, string_class, NULL);
	if (!result)
		return NULL;
	const char *items[4] = {decision, error, message, package};
	for (jsize i = 0; i < 4; i++) {
		if (!items[i] || !g_utf8_validate(items[i], -1, NULL))
			continue;
		jstring item = _JSTRING(items[i]);
		(*env)->SetObjectArrayElement(env, result, i, item);
		(*env)->DeleteLocalRef(env, item);
	}
	return result;
}

JNIEXPORT jobjectArray JNICALL Java_android_atl_ATLProfile_nativeInstall(JNIEnv *env, jclass cls, jstring profile_jstr,
                                                                          jstring path_jstr, jstring package_jstr)
{
	g_autofree char *profile = dup_jstring(env, profile_jstr);
	g_autofree char *path = dup_jstring(env, path_jstr);
	g_autofree char *package = dup_jstring(env, package_jstr);
	if (!profile || !path)
		return install_result(env, "deny", "Invalid", "No profile or file to install", NULL);

	// Only a plain file is handed over: the service reads it to the end.
	int fd = open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
	struct stat st;
	if (fd < 0 || fstat(fd, &st) != 0 || !S_ISREG(st.st_mode)) {
		if (fd >= 0)
			close(fd);
		return install_result(env, "deny", "Invalid", "The staged APK cannot be read", NULL);
	}
	g_autoptr(GError) error = NULL;
	g_autoptr(GUnixFDList) fds = g_unix_fd_list_new();
	gint handle = g_unix_fd_list_append(fds, fd, &error);
	close(fd);
	if (handle < 0)
		return install_result(env, "deny", "Failed", "The staged APK could not be sent", NULL);

	GVariantBuilder target;
	g_variant_builder_init(&target, G_VARIANT_TYPE_VARDICT);
	g_variant_builder_add(&target, "{sv}", "profile", g_variant_new_string(profile));

	GVariantBuilder payload;
	g_variant_builder_init(&payload, G_VARIANT_TYPE_VARDICT);
	g_variant_builder_add(&payload, "{sv}", "apk", g_variant_new_handle(handle));
	if (package && *package) {
		GVariantBuilder options;
		g_variant_builder_init(&options, G_VARIANT_TYPE_VARDICT);
		g_variant_builder_add(&options, "{sv}", "package", g_variant_new_string(package));
		g_variant_builder_add(&payload, "{sv}", "install_options", g_variant_builder_end(&options));
	}

	GVariant *args = g_variant_new("(sa{sv}a{sv})", "atl.install", &target, &payload);
	g_autoptr(GDBusConnection) bus = g_bus_get_sync(G_BUS_TYPE_SESSION, NULL, &error);
	if (!bus) {
		g_variant_unref(g_variant_ref_sink(args));
		return install_result(env, "deny", "Failed", "There is no session bus to reach the Android service", NULL);
	}
	g_autoptr(GVariant) reply = g_dbus_connection_call_with_unix_fd_list_sync(
	    bus, SERVICE_NAME, SERVICE_PATH, SERVICE_NAME, "Request", args, G_VARIANT_TYPE("(sa{sv})"), G_DBUS_CALL_FLAGS_NONE,
	    INSTALL_TIMEOUT_MS, fds, NULL, NULL, &error);
	if (!reply) {
		fprintf(stderr, "ATLProfile: runtime service did not install: %s\n", error->message);
		return install_result(env, "deny", "Failed", "The Android service did not answer", NULL);
	}
	const char *decision = NULL;
	g_autoptr(GVariant) details = NULL;
	g_variant_get(reply, "(&s@a{sv})", &decision, &details);
	const char *err = NULL, *message = NULL, *installed = NULL;
	g_variant_lookup(details, "error", "&s", &err);
	g_variant_lookup(details, "message", "&s", &message);
	g_variant_lookup(details, "package", "&s", &installed);
	if (!strcmp(decision, "allow") && installed)
		return install_result(env, "allow", NULL, NULL, installed);
	if (!strcmp(decision, "cancelled"))
		return install_result(env, "cancelled", NULL, NULL, NULL);
	return install_result(env, "deny", err ? err : "NotAllowed", message ? message : "The install was refused", NULL);
}

/* Ask the service about this exact running caller. A bus name alone tells us nothing
 * about the scope/profile of the Android app or whether the native handler is installed. */
JNIEXPORT jboolean JNICALL Java_android_atl_ATLProfile_nativeServiceAvailable(JNIEnv *env, jclass cls)
{
	g_autoptr(GError) error = NULL;
	g_autoptr(GDBusConnection) bus = g_bus_get_sync(G_BUS_TYPE_SESSION, NULL, &error);
	if (!bus)
		return JNI_FALSE;
	g_autoptr(GVariant) reply = g_dbus_connection_call_sync(bus, SERVICE_NAME, SERVICE_PATH, SERVICE_NAME,
	                                                        "CanRequestInstalls", NULL, G_VARIANT_TYPE("(b)"),
	                                                        G_DBUS_CALL_FLAGS_NONE, 2000, NULL, NULL);
	gboolean available = FALSE;
	if (reply)
		g_variant_get(reply, "(b)", &available);
	return available ? JNI_TRUE : JNI_FALSE;
}
