// for dladdr
#define _GNU_SOURCE

#include <cairo-svg.h>
#include <gdk/wayland/gdkwayland.h>
#include <gtk/gtk.h>
#include <libportal/portal.h>

#include "../api-impl-jni/defines.h"
#include "../api-impl-jni/util.h"
#include "../api-impl-jni/app/android_app_Activity.h"
#include "../api-impl-jni/content/android_content_Context.h"

#include "actions.h"
#include "uninstall.h"
#include "bundle.h"
#include "profile.h"
#include "back_button.h"
#include "libc_bio_path_overrides.h"

#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <sys/syscall.h>
#include <libgen.h>
#include <locale.h>
#include <stdio.h>
#include <sys/resource.h>
#include <sys/stat.h>

#ifndef DEFFILEMODE
	#define DEFFILEMODE (S_IRUSR | S_IWUSR | S_IRGRP | S_IWGRP | S_IROTH | S_IWOTH) /* 0666*/
#endif

#ifdef __x86_64__
	#define NATIVE_ARCH "x86_64"
#elifdef __i386__
	#define NATIVE_ARCH "x86"
#elifdef __aarch64__
	#define NATIVE_ARCH "arm64-v8a"
#elifdef __arm__
	#define NATIVE_ARCH "armeabi-v7a"
#else
	#error unknown native architecture
#endif

GtkWidget *window;
char *apk_path;

// standard Gtk Application stuff, more or less

gboolean app_exit(GtkWindow *self, JNIEnv *env) // TODO: do more cleanup?
{
	activity_close_all();
	return false;
}

// this is the equivalent of /data/data/com.example.app/
char *app_data_dir = NULL;
char *get_app_data_dir()
{
	return app_data_dir;
}

char *construct_classpath(char *prefix, char **cp_array, size_t len)
{
	size_t result_len = strlen(prefix);
	for (int i = 0; i < len; i++) {
		if (cp_array[i])
			result_len += strlen(cp_array[i]) + 1; // the 1 is for either : or the final \0
	}

	char *result = malloc(result_len);
	strcpy(result, prefix);
	for (int i = 0; i < len; i++) {
		if (cp_array[i]) {
			if (i > 0)
				strcat(result, ":");
			strcat(result, cp_array[i]);
		}
	}

	return result;
}

#define JDWP_ARG    "-XjdwpOptions:transport=dt_socket,server=y,suspend=y,address="
#define SDK_INT_ARG "-DBuild.VERSION.SDK_INT="

JNIEnv *create_vm(char *api_impl_jar, char *apk_classpath, char *framework_res_apk, char *test_runner_jar, char *api_impl_natives_dir, char *app_lib_dir, char *sdk_int, char **extra_jvm_options)
{
	JavaVM *jvm;
	JNIEnv *env;
	JavaVMInitArgs args = {
		.version = JNI_VERSION_1_6,
		.nOptions = 5,
	};
	JavaVMOption *options;

	int option_counter = args.nOptions;

	char jdwp_option_string[sizeof(JDWP_ARG) + 5] = JDWP_ARG;          // 5 chars for port number, NULL byte is counted by sizeof
	char sdk_int_option_string[sizeof(SDK_INT_ARG) + 2] = SDK_INT_ARG; // 2 chars for SDK_INT, NULL byte is counted by sizeof

	const char *jdwp_port = getenv("JDWP_LISTEN");

	if (jdwp_port)
		args.nOptions += 2;
	if (sdk_int)
		args.nOptions += 1;
	if (extra_jvm_options)
		args.nOptions += g_strv_length(extra_jvm_options);
	options = malloc(sizeof(JavaVMOption) * args.nOptions);

	if (getenv("RUN_FROM_BUILDDIR")) {
		options[0].optionString = construct_classpath("-Djava.library.path=", (char *[]){"./", app_lib_dir}, 2);
	} else {
		options[0].optionString = construct_classpath("-Djava.library.path=", (char *[]){api_impl_natives_dir, app_lib_dir}, 2);
	}

	// ATLPaths relies on the first element in java.class.path being api-impl.jar
	options[1].optionString = construct_classpath("-Djava.class.path=", (char *[]){api_impl_jar, framework_res_apk, test_runner_jar}, 3);
	// ATLLoadedApp relies on the first element in atl.app.class.path being the main apk
	options[2].optionString = construct_classpath("-Datl.app.class.path=", (char *[]){apk_classpath}, 1);
	options[3].optionString = construct_classpath("-Datl.app.library.path=", (char *[]){api_impl_natives_dir, app_lib_dir}, 2);
	options[4].optionString = "-Xcheck:jni";
	if (jdwp_port) {
		strncat(jdwp_option_string, jdwp_port, 5); // 5 chars is enough for a port number, and won't overflow our array
		options[option_counter++].optionString = "-XjdwpProvider:internal";
		options[option_counter++].optionString = jdwp_option_string;
	}

	if (sdk_int) {
		strncat(sdk_int_option_string, sdk_int, 2); // 2 chars should be enough for the foreseeable future, and won't overflow our array
		options[option_counter++].optionString = sdk_int_option_string;
	}

	while (extra_jvm_options && *extra_jvm_options) {
		options[option_counter++].optionString = *(extra_jvm_options++);
	}

	args.options = options;
	args.ignoreUnrecognized = JNI_FALSE;

	int ret = JNI_CreateJavaVM(&jvm, (void **)&env, &args);
	if (ret < 0) {
		fprintf(stderr, "Unable to Launch JVM\n");
		exit(1);
	} else {
		fprintf(stderr, "JVM launched successfully\n");
	}

	free(options);
	return env;
}

void icon_override(GtkWidget *window, GList *icon_list)
{
	GdkSurface *window_surface = gtk_native_get_surface(GTK_NATIVE(window));
	// set app icon as window icon; this is a noop on Wayland because there is currently no way to set a window icon on Wayland
	gdk_toplevel_set_icon_list(GDK_TOPLEVEL(window_surface), icon_list);
}

/*
 * There is no way to get a nice clean callback for when the window is ready to be used for stuff
 * that requires non-zero dimensions, so we just check periodically
 */
gboolean hacky_on_window_focus_changed_callback(JNIEnv *env)
{
	if (gtk_widget_get_width(window) != 0) {
		activity_window_ready();
		return G_SOURCE_REMOVE;
	}

	return G_SOURCE_CONTINUE;
}

struct dynamic_launcher_callback_data {
	char *desktop_file_id;
	char *desktop_entry;
};
static void dynamic_launcher_ready_callback(GObject *portal, GAsyncResult *res, gpointer user_data)
{
	struct dynamic_launcher_callback_data *data = user_data;
	GVariant *result = xdp_portal_dynamic_launcher_prepare_install_finish(XDP_PORTAL(portal), res, NULL);
	if (!result) {
		fprintf(stderr, "cancelled\n");
		exit(0);
	}
	const char *token;
	g_variant_lookup(result, "token", "s", &token);
	GError *err = NULL;
	xdp_portal_dynamic_launcher_install(XDP_PORTAL(portal), token, data->desktop_file_id, data->desktop_entry, &err);
	g_free(data->desktop_file_id);
	g_free(data->desktop_entry);
	g_free(data);
	if (err) {
		fprintf(stderr, "failed to install dynamic launcher: %s\n", err->message);
		exit(1);
	}
	// run update-desktop-database to add the new x-scheme-handler entries to ~/.local/share/applications/mimeinfo.cache
	char *update_desktop_database = g_strdup_printf("update-desktop-database %s/applications", g_get_user_data_dir());
	printf("running: `%s`\n", update_desktop_database);
	system(update_desktop_database);
	g_free(update_desktop_database);

	exit(0);
}

static cairo_status_t cairo_write_func_gstring(void *closure, const unsigned char *data, unsigned int length)
{
	GString *str = closure;
	g_string_append_len(str, (gchar *)data, length);
	return CAIRO_STATUS_SUCCESS;
}

// this is exported by the shim bionic linker
void dl_parse_library_path(const char *path, char *delim);

#define REL_DEX_INSTALL_PATH              "../java/dex"

#define REL_API_IMPL_JAR_INSTALL_PATH     "android_translation_layer/api-impl.jar"
#define REL_API_IMPL_NATIVES_INSTALL_PATH "android_translation_layer/natives"
#define REL_FRAMEWORK_RES_INSTALL_PATH    "android_translation_layer/framework-res.apk"
#define REL_TEST_RUNNER_JAR_INSTALL_PATH  "android_translation_layer/test_runner.jar"

#define API_IMPL_JAR_PATH_LOCAL           "./api-impl.jar"
#define FRAMEWORK_RES_PATH_LOCAL          "./res/framework-res/framework-res.apk"
#define TEST_RUNNER_JAR_PATH_LOCAL        "./test_runner.jar"

struct jni_callback_data {
	char *apk_main_activity_class;
	char *apk_instrumentation_class;
	uint32_t window_width;
	uint32_t window_height;
	gboolean install;
	gboolean install_internal;
	gboolean no_portal;
	char *prgname;
	char **extra_jvm_options;
	char **extra_string_keys;
	char *sdk_int;
};

static char *uri_option = NULL;

/*
 * --install --no-portal (tracker #1011): the Android apps manager has already asked the person, so
 * the menu entry is written directly instead of through the portal's second confirmation. The icon
 * goes to <base>/_registry_/<package>.icon.<ext> and the entry to $XDG_DATA_HOME/applications,
 * marked X-Rainbow-Android-App so that uninstall knows it may remove it (doc/PackageState.md).
 */
static gboolean write_own_launcher(const char *base, const char *package, const char *label, GBytes *icon, const char *icon_ext, const char *entry)
{
	g_autofree char *registry = g_build_filename(base, "_registry_", NULL);
	struct stat st;
	if (g_mkdir_with_parents(registry, 0700) || lstat(registry, &st) || !S_ISDIR(st.st_mode)) {
		fprintf(stderr, "error: can't use %s\n", registry);
		return FALSE;
	}
	g_autofree char *icon_path = NULL;
	if (icon && icon_ext) {
		g_autofree char *icon_name = g_strdup_printf("%s.icon.%s", package, icon_ext);
		icon_path = g_build_filename(registry, icon_name, NULL);
		GError *err = NULL;
		if (!g_file_set_contents(icon_path, g_bytes_get_data(icon, NULL), g_bytes_get_size(icon), &err)) {
			fprintf(stderr, "error: can't write icon: %s\n", err->message);
			return FALSE;
		}
	}
	g_autofree char *apps = g_build_filename(g_get_user_data_dir(), "applications", NULL);
	g_autofree char *launch_id = atl_profile_app_id(package);
	g_autofree char *file_name = g_strdup_printf("%s.desktop", launch_id);
	g_autofree char *path = g_build_filename(apps, file_name, NULL);
	if (g_mkdir_with_parents(apps, 0755)) {
		fprintf(stderr, "error: can't create %s\n", apps);
		return FALSE;
	}
	if (lstat(path, &st) == 0) {
		g_autofree char *old = NULL;
		if (!S_ISREG(st.st_mode) || !g_file_get_contents(path, &old, NULL, NULL) || !strstr(old, "\nX-Rainbow-Android-App=true\n")) {
			fprintf(stderr, "error: refusing to replace %s, which this tool did not write\n", path);
			return FALSE;
		}
	}
	g_autofree char *name = atl_profile_label(label && *label ? label : package);
	g_strdelimit(name, "\n\r", ' ');
	GString *out = g_string_new(entry);
	g_string_append_printf(out, "Name=%s\n", name);
	if (icon_path)
		g_string_append_printf(out, "Icon=%s\n", icon_path);
	g_string_append_printf(out, "StartupWMClass=%s\n"
	                            "X-Rainbow-Android-App=true\n",
	                       launch_id);
	// App info and Uninstall open the Android apps window on this profile's own copy (--profile),
	// which asks before removing anything and says why when the profile or app is gone.
	if (!atl_profile_is_personal())
		g_string_append_printf(out, "X-Rainbow-Android-Profile=%s\n"
		                            "Actions=app-info;uninstall;\n"
		                            "\n[Desktop Action app-info]\nName=App info\nExec=rainbow-android-apps --app %s --profile %s\n"
		                            "\n[Desktop Action uninstall]\nName=Uninstall\nExec=rainbow-android-apps --uninstall %s --profile %s\n",
		                       atl_profile_id(), package, atl_profile_id(), package, atl_profile_id());
	else
		g_string_append_printf(out, "Actions=app-info;uninstall;\n"
		                            "\n[Desktop Action app-info]\nName=App info\nExec=rainbow-android-apps --app %s\n"
		                            "\n[Desktop Action uninstall]\nName=Uninstall\nExec=rainbow-android-apps --uninstall %s\n",
		                       package, package);
	GError *err = NULL;
	gboolean ok = g_file_set_contents(path, out->str, out->len, &err);
	g_string_free(out, TRUE);
	if (!ok) {
		fprintf(stderr, "error: can't write %s: %s\n", path, err->message);
		return FALSE;
	}
	printf("installed menu entry %s\n", path);
	g_spawn_sync(NULL, (char *[]){"update-desktop-database", apps, NULL}, NULL, G_SPAWN_SEARCH_PATH | G_SPAWN_STDOUT_TO_DEV_NULL | G_SPAWN_STDERR_TO_DEV_NULL, NULL, NULL, NULL, NULL, NULL, NULL);
	return TRUE;
}

static void parse_string_extras(JNIEnv *env, char **extra_string_keys, jobject intent)
{
	GError *error = NULL;
	GRegex *regex = g_regex_new("(?<!\\\\)=", 0, 0, &error);
	if (!regex) {
		fprintf(stderr, "g_regex_new error: '%s'\n", error->message);
		exit(1);
	}

	for (char **arg = extra_string_keys; *arg; arg++) {
		gchar **keyval = g_regex_split_full(regex, *arg, -1, 0, 0, 2, NULL);
		if (!keyval || !keyval[0] || !keyval[1]) {
			fprintf(stderr, "extra string arg not in 'key=value' format: '%s'\n", *arg);
			exit(1);
		}
		J__Intent__putExtraCharSequence(env, intent, _JSTRING(keyval[0]), _JSTRING(keyval[1]));
		g_strfreev(keyval);
	}
	g_regex_unref(regex);
}

/* Drag and drop callback to simulate ACTION_SEND intents */
static gboolean on_drop(GtkDropTarget *target, const GValue *value, double x, double y, gpointer user_data)
{
	const char *data = g_value_get_string(value);
	if (!data || !*data) {
		return FALSE;
	}

	JNIEnv *env = get_jni_env();
	jobject intent = J_new__Intent(env);
	_SET_OBJ_FIELD(intent, "action", "Ljava/lang/String;", _JSTRING("android.intent.action.SEND"));
	_SET_OBJ_FIELD(intent, "data", "Landroid/net/Uri;", J__Uri__parse(env, _JSTRING(data)));

	jobject activity = J__Context__resolveActivityInternal(env, intent);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
	}
	if (!activity) {
		fprintf(stderr, "failed to resolve activity to handle URI: %s\n", data);
		return FALSE;
	}
	activity_start(env, activity);
	return TRUE;
}

char *find_jar_or_die(char *builddir_path, char *installed_path, char *install_prefix)
{
	char *path;

	if (getenv("RUN_FROM_BUILDDIR")) {
		path = strdup(builddir_path); // for running out of builddir; using strdup so we can always safely call free on this
	} else {
		path = g_strdup_printf("%s/%s", install_prefix, installed_path);
	}

	if (access(path, F_OK) < 0) {
		fprintf(stderr, "error: can't stat %s (%s)\n",
		        path, strerror(errno));
		exit(1);
	}

	return path;
}

static gboolean install_dbus_service_file(const char *package_name, const char *exec_cmd)
{
	if (g_getenv("FLATPAK_ID"))
		return FALSE;
	const char *user_data_dir = g_get_user_data_dir();
	char *service_dir = g_build_filename(user_data_dir, "dbus-1", "services", NULL);
	if (g_mkdir_with_parents(service_dir, 0755)) {
		fprintf(stderr, "could not create D-Bus service directory %s\n", service_dir);
		g_free(service_dir);
		return FALSE;
	}
	char *service_name = g_strdup_printf("%s.service", package_name);
	char *service_path = g_build_filename(service_dir, service_name, NULL);
	g_free(service_dir);
	g_free(service_name);

	GString *service_file = g_string_new("[D-BUS Service]\n");
	g_string_append_printf(service_file, "Name=%s\n", package_name);
	g_string_append_printf(service_file, "Exec=%s\n", exec_cmd);

	GError *error = NULL;
	if (!g_file_set_contents(service_path, service_file->str, -1, &error)) {
		fprintf(stderr, "could not write D-Bus service file %s: %s\n", service_path, error->message);
		g_error_free(error);
		g_string_free(service_file, TRUE);
		g_free(service_path);
		return FALSE;
	}
	g_string_free(service_file, TRUE);
	g_free(service_path);

	return TRUE;
}

#ifndef RENAME_NOREPLACE
#define RENAME_NOREPLACE (1 << 0)
#endif

// musl has no renameat2() wrapper, so call the system call directly.
static int rename_noreplace(const char *from, const char *to)
{
#ifdef SYS_renameat2
	return syscall(SYS_renameat2, AT_FDCWD, from, AT_FDCWD, to, RENAME_NOREPLACE);
#else
	errno = ENOSYS;
	return -1;
#endif
}

static void migrate_app_data(const char *legacy, const char *dest)
{
	if (!strcmp(legacy, dest))
		return;

	struct stat st;
	if (lstat(legacy, &st) < 0) {
		if (errno == ENOENT)
			return;
		fprintf(stderr, "can't inspect %s: %m\n", legacy);
		exit(1);
	}
	if (!S_ISDIR(st.st_mode)) {
		fprintf(stderr, "expected a data directory at %s\n", legacy);
		exit(1);
	}

	// Never replace an existing directory, even if it is empty.
	if (rename_noreplace(legacy, dest) == 0)
		return;
	if (errno == EEXIST && lstat(dest, &st) == 0) {
		if (S_ISDIR(st.st_mode))
			return;
		errno = ENOTDIR;
	}
	fprintf(stderr, "can't move app data from %s to %s: %m\n", legacy, dest);
	exit(1);
}

static char *dex_directory(void)
{
	char *dex_install_dir;
	Dl_info libart_so_dl_info;
	// JNI_CreateJavaVM chosen arbitrarily, what matters is that it's a symbol exported by by libart.so
	// TODO: we shouldn't necessarily count on art being installed in the same prefix as we are
	void *_JNI_CreateJavaVM = dlsym(RTLD_NEXT, "JNI_CreateJavaVM");
	dladdr(_JNI_CreateJavaVM, &libart_so_dl_info);
	// make sure we didn't get NULL
	if (libart_so_dl_info.dli_fname) {
		// it's simpler if we can modify the string, so strdup it
		char *libart_so_full_path = strdup(libart_so_dl_info.dli_fname);
		*strrchr(libart_so_full_path, '/') = '\0'; // now we should have something like /usr/lib64/art
		dex_install_dir = g_strdup_printf("%s/%s", libart_so_full_path, REL_DEX_INSTALL_PATH);
		free(libart_so_full_path);
	} else {
		fprintf(stderr, "error: couldn't find art install path\n");
		exit(1);
	}

	return dex_install_dir;
}

static void load_framework(JNIEnv *env)
{
	/* -- register our JNI library under the appropriate classloader -- */

	/* 'android/view/View' is part of the "hax.dex" package, any other class from that package would serve just as well */
	jobject class_loader = J__Class__getClassLoader(env, _CACHED_CLASS(View));

	jobject java_runtime = J__Runtime__getRuntime(env);

	/* this method is private, but it seems we get away with calling it from C */
	J__Runtime__loadLibrary(env, java_runtime, _JSTRING("translation_layer_main"), class_loader);
}

// Start a framework-only VM for a command-line query. Native and Java diagnostics
// go to stderr; *output is the real stdout, for exactly one result document.
static JNIEnv *cli_vm(char **base_out, int *output)
{
	const char *configured = g_getenv("ANDROID_APP_DATA_DIR");
	char *base = configured && *configured ? g_canonicalize_filename(configured, NULL) :
	                       g_build_filename(g_get_home_dir(), ".local", "share", "android_translation_layer", NULL);
	app_data_dir = g_strconcat(base, "/", NULL);
	*base_out = base;
	*output = dup(STDOUT_FILENO);
	if (*output < 0 || dup2(STDERR_FILENO, STDOUT_FILENO) < 0)
		return NULL;

	g_autofree char *prefix = dex_directory();
	g_autofree char *api = find_jar_or_die(API_IMPL_JAR_PATH_LOCAL, REL_API_IMPL_JAR_INSTALL_PATH, prefix);
	g_autofree char *framework = find_jar_or_die(FRAMEWORK_RES_PATH_LOCAL, REL_FRAMEWORK_RES_INSTALL_PATH, prefix);
	g_autofree char *natives = g_build_filename(prefix, REL_API_IMPL_NATIVES_INSTALL_PATH, NULL);
	JNIEnv *env = create_vm(api, "", framework, NULL, natives, NULL, NULL, NULL);
	if (!env)
		return NULL;
	(*env)->GetJavaVM(env, &jvm);
	load_framework(env);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		return NULL;
	}
	return env;
}

static gboolean write_output(JNIEnv *env, int output, jbyteArray bytes)
{
	jsize length = (*env)->GetArrayLength(env, bytes);
	jbyte *data = (*env)->GetByteArrayElements(env, bytes, NULL);
	if (!data)
		return FALSE;
	FILE *stream = fdopen(output, "w");
	gboolean ok = stream && fwrite(data, 1, length, stream) == (size_t)length &&
	              fputc('\n', stream) != EOF && fclose(stream) == 0;
	(*env)->ReleaseByteArrayElements(env, bytes, data, JNI_ABORT);
	return ok;
}

// Describe an APK file as one JSON document (doc/PackageState.md), without running its code.
static int inspect_command(const char *file, const char *method)
{
	g_autofree char *base = NULL;
	int output;
	g_autofree char *path = g_canonicalize_filename(file, NULL);
	JNIEnv *env = cli_vm(&base, &output);
	if (!env)
		return 1;
	jclass cls = (*env)->FindClass(env, "android/content/pm/ApkInspector");
	jmethodID inspect = cls ? (*env)->GetStaticMethodID(env, cls, method, "(Ljava/lang/String;)[B") : NULL;
	jbyteArray bytes = inspect ? (*env)->CallStaticObjectMethod(env, cls, inspect, _JSTRING(path)) : NULL;
	if ((*env)->ExceptionCheck(env) || !bytes) {
		(*env)->ExceptionDescribe(env);
		return 1;
	}
	return write_output(env, output, bytes) ? 0 : 1;
}

// Unpack an app bundle into an empty directory (internal; used by bundle.c). Prints one line
// per file: "base PATH", "split PATH", "obb PATH", "dropped NAME".
static int unpack_bundle_command(const char *file, const char *dir)
{
	g_autofree char *base = NULL;
	int output;
	g_autofree char *path = g_canonicalize_filename(file, NULL);
	g_autofree char *dest = g_canonicalize_filename(dir, NULL);
	JNIEnv *env = cli_vm(&base, &output);
	if (!env)
		return 1;
	jclass cls = (*env)->FindClass(env, "android/content/pm/ApkBundle");
	jmethodID unpack = cls ? (*env)->GetStaticMethodID(env, cls, "unpackCommand", "(Ljava/lang/String;Ljava/lang/String;)[B") : NULL;
	jbyteArray bytes = unpack ? (*env)->CallStaticObjectMethod(env, cls, unpack, _JSTRING(path), _JSTRING(dest)) : NULL;
	if ((*env)->ExceptionCheck(env) || !bytes) {
		(*env)->ExceptionDescribe(env);
		return 1;
	}
	return write_output(env, output, bytes) ? 0 : 1;
}

// Parse installed manifests in a framework-only VM. Keep native and Java
// diagnostics off stdout so it contains exactly one JSON document.
static int package_command(const char *package, gboolean keep_data, gboolean confirm)
{
	if (package && (!g_regex_match_simple("\\A[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+\\z", package, 0, 0) ||
	                strlen(package) > 247)) {
		g_printerr("Invalid package name\n");
		return 1;
	}

	g_autofree char *base = NULL;
	int output;
	JNIEnv *env = cli_vm(&base, &output);
	if (!env)
		return 1;
	jclass cls = (*env)->FindClass(env, "android/content/pm/InstalledPackages");
	if (!cls)
		goto failure;
	jmethodID query = (*env)->GetStaticMethodID(env, cls, "query", "(Ljava/lang/String;)[B");
	if (!query)
		goto failure;
	jbyteArray bytes = (*env)->CallStaticObjectMethod(env, cls, query, package ? _JSTRING(package) : NULL);
	if ((*env)->ExceptionCheck(env))
		goto failure;
	if (package) {
		close(output);
		if (!bytes) {
			g_printerr("No matching installed APK for %s\n", package);
			return 1;
		}
		jsize label_length = (*env)->GetArrayLength(env, bytes);
		g_autofree char *label = g_malloc0(label_length + 1);
		(*env)->GetByteArrayRegion(env, bytes, 0, label_length, (jbyte *)label);
		int status = uninstall_package(base, package, *label ? label : package, keep_data, confirm);
		if (status == 1)
			g_printerr("Uninstall of %s incomplete\n", package);
		return status;
	}

	return write_output(env, output, bytes) ? 0 : 1;

failure:
	(*env)->ExceptionDescribe(env);
	return 1;
}

static int parse_package_command(int argc, char **argv)
{
	gboolean list = FALSE, keep = FALSE, confirm = FALSE;
	const char *package = NULL;
	for (int i = 1; i < argc; i++) {
		if (!strcmp(argv[i], "--list") && !list)
			list = TRUE;
		else if (!strcmp(argv[i], "--keep-data") && !keep)
			keep = TRUE;
		else if ((!strcmp(argv[i], "--uninstall") || !strcmp(argv[i], "--confirm-uninstall")) && !package && i + 1 < argc) {
			confirm = !strcmp(argv[i], "--confirm-uninstall");
			package = argv[++i];
		} else if (g_str_has_prefix(argv[i], "--uninstall=") && !package)
			package = argv[i] + strlen("--uninstall=");
		else
			goto invalid;
	}
	if ((list && !package && !keep) || (!list && package))
		return package_command(package, keep, confirm);
invalid:
	g_printerr("Expected --list or --uninstall PACKAGE [--keep-data]\n");
	return 1;
}

static void open_files(GtkApplication *app, GFile **files, gint nfiles, const gchar *hint, struct jni_callback_data *d)
{
	if (window) { // this is not the first launch, but a DBus request to open an URI in the running app
		fprintf(stderr, "opening uri over DBus %p\n", files[0]);
		char *uri = g_file_get_uri(files[0]);
		JNIEnv *env = get_jni_env();
		fprintf(stderr, "opening uri over DBus: %s\n", uri);
		jobject activity = J__Activity__createMainActivity(env,
		                                                   _JSTRING(d->apk_main_activity_class),
		                                                   _INTPTR(window), _JSTRING(uri));
		if ((*env)->ExceptionCheck(env))
			(*env)->ExceptionDescribe(env);
		activity_start(env, activity);
		return;
	}
	char *dex_install_dir;
	char *api_impl_jar;
	char *test_runner_jar = NULL;
	char *framework_res_apk = NULL;
	const char *package_name;
	int ret;
	jobject activity_object;
	jobject application_object;

	char **apk_classpaths = g_new0(gchar *, nfiles + 1); // +1 for NULL terminator for g_strjoinv
	char *apk_name = g_file_get_basename(files[0]);
	for (int i = 0; i < nfiles; i++) {
		apk_classpaths[i] = g_file_get_path(files[i]);
		if (apk_classpaths[i] == NULL) {
			fprintf(stderr, "error: the specified file path (%s) doesn't seem to be valid\n", g_file_get_uri(files[i]));
			exit(1);
		}
		if (access(apk_classpaths[i], F_OK) < 0) {
			fprintf(stderr, "error: the specified file path (%s) doesn't seem to exist (%m)\n", apk_classpaths[i]);
			exit(1);
		}
	}

	dex_install_dir = dex_directory();

	// Android1 passes the profile base even on the first install. Neither
	// that directory nor the desktop's XDG data home need exist yet.
	const char *configured_base = g_getenv("ANDROID_APP_DATA_DIR");
	g_autofree char *app_data_dir_base = configured_base && *configured_base
		? g_strdup(configured_base)
		: g_build_filename(g_get_home_dir(), ".local", "share", "android_translation_layer", NULL);
	if (g_mkdir_with_parents(app_data_dir_base, 0700) != 0) {
		fprintf(stderr, "can't create app data base %s (%s)\n", app_data_dir_base, strerror(errno));
		exit(1);
	}

	g_autoptr(GFile) installed_dir = g_file_new_build_filename(app_data_dir_base, "_installed_apks_", NULL);
	g_autofree char *legacy_dir = g_strdup_printf("%s/%s_", app_data_dir_base, apk_name);

	// App bundles and split APKs (doc/PackageState.md, "App bundles"): the base APK comes
	// first, its splits after it; ATL loads them all as one app.
	struct bundle *bundle = NULL;
	g_autoptr(GPtrArray) apk_list = g_ptr_array_new();
	if (nfiles == 1 && bundle_is_bundle_path(apk_classpaths[0])) {
		bundle = bundle_open(apk_classpaths[0]);
		if (!bundle)
			exit(1);
		for (guint i = 0; i < bundle->apks->len; i++)
			g_ptr_array_add(apk_list, bundle->apks->pdata[i]);
	} else {
		for (int i = 0; i < nfiles; i++)
			g_ptr_array_add(apk_list, apk_classpaths[i]);
		if (nfiles == 1 && !d->install && !d->install_internal && g_file_has_parent(files[0], installed_dir) &&
		    g_str_has_suffix(apk_name, ".apk") && strlen(apk_name) > 4) {
			g_autofree char *id = g_strndup(apk_name, strlen(apk_name) - 4);
			bundle_add_installed_splits(g_file_peek_path(installed_dir), id, apk_list);
		}
	}
	g_ptr_array_add(apk_list, NULL);
	char *apk_classpath = g_strjoinv(":", (char **)apk_list->pdata);
	g_autoptr(GFile) base_file = g_file_new_for_path(apk_list->pdata[0]);
	// Read the manifest in the framework-only VM before setting up the app's
	// native library paths. A download name is never an installation identity.
	g_autofree char *install_id = NULL;
	gboolean installed = g_file_has_parent(files[0], installed_dir) &&
	                     g_str_has_suffix(apk_name, ".apk") && strlen(apk_name) > 4;
	if (d->install || d->install_internal || !installed) {
		g_autofree char *self = g_file_read_link("/proc/self/exe", NULL);
		char *args[] = {self, "--manifest-id", apk_list->pdata[0], NULL};
		int status;
		if (!self || !g_spawn_sync(NULL, args, NULL, 0, NULL, NULL, &install_id, NULL, &status, NULL) ||
		    !g_spawn_check_wait_status(status, NULL) || !install_id ||
		    !g_regex_match_simple("\\A[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*\\n\\z", install_id, 0, 0)) {
			fprintf(stderr, "Cannot determine the APK's manifest package name\n");
			exit(1);
		}
		g_strchomp(install_id);
		if (d->install || d->install_internal) {
			app_data_dir = g_strdup_printf("%s/%s_/", app_data_dir_base, install_id);
		} else {
			// A loose APK must not gain access to an installed package's data.
			g_autofree char *standalone = g_build_filename(app_data_dir_base, "_standalone_", NULL);
			if (g_mkdir_with_parents(standalone, 0700) != 0) {
				fprintf(stderr, "Cannot create standalone app directory %s: %m\n", standalone);
				exit(1);
			}
			g_autofree char *dir = g_strdup_printf("%s/%s_", standalone, install_id);
			if (g_str_has_suffix(apk_name, ".apk"))
				migrate_app_data(legacy_dir, dir);
			app_data_dir = g_strconcat(dir, "/", NULL);
		}
	} else {
		g_autofree char *id = g_strndup(apk_name, strlen(apk_name) - 4);
		g_autofree char *dir = g_strdup_printf("%s/%s_", app_data_dir_base, id);
		migrate_app_data(legacy_dir, dir);
		app_data_dir = g_strconcat(dir, "/", NULL);
	}

	ret = mkdir(app_data_dir, 0700);
	if (ret && errno != EEXIST) {
		fprintf(stderr, "can't create app data dir %s (%s)\n", app_data_dir, strerror(errno));
		exit(1);
	}

	// check for jars and apks  in './' (if running from builddir), or in system install path
	api_impl_jar = find_jar_or_die(API_IMPL_JAR_PATH_LOCAL, REL_API_IMPL_JAR_INSTALL_PATH, dex_install_dir);
	framework_res_apk = find_jar_or_die(FRAMEWORK_RES_PATH_LOCAL, REL_FRAMEWORK_RES_INSTALL_PATH, dex_install_dir);
	if (d->apk_instrumentation_class)
		test_runner_jar = find_jar_or_die(TEST_RUNNER_JAR_PATH_LOCAL, REL_TEST_RUNNER_JAR_INSTALL_PATH, dex_install_dir);

	char *api_impl_natives_dir = g_strdup_printf("%s/%s", dex_install_dir, REL_API_IMPL_NATIVES_INSTALL_PATH);

	char *app_lib_dir = malloc(strlen(app_data_dir) + strlen("/lib") + 1); // +1 for NULL
	strcpy(app_lib_dir, app_data_dir);
	strcat(app_lib_dir, "/lib");
	// create lib dir
	mkdir(app_lib_dir, DEFFILEMODE | S_IXUSR | S_IXGRP | S_IXOTH);

	// Apps which extract libraries on their own can place them anywhere in app_data_dir. Therefore, we add app_data_dir/** to the
	// BIONIC_LD_LIBRARY_PATH. While app_data_dir/lib is already matched by the wildcard, it needs to be specified again to allow loading
	// libraries by libname from app_data_dir/lib
	char *ld_path = getenv("BIONIC_LD_LIBRARY_PATH");
	ld_path = (ld_path ? ld_path : "");
	ld_path = g_strdup_printf("%s:%s**:%s", app_lib_dir, app_data_dir, ld_path);
	// calling directly into the shim bionic linker to whitelist the app's lib dir as containing bionic-linked libraries
	dl_parse_library_path(ld_path, ":");
	g_free(ld_path);

	JNIEnv *env = create_vm(api_impl_jar, apk_classpath, framework_res_apk, test_runner_jar, api_impl_natives_dir, app_lib_dir, d->sdk_int, d->extra_jvm_options);

	free(app_lib_dir);

	jclass display_class = _CACHED_CLASS(Display);
	_SET_STATIC_INT_FIELD(display_class, "window_width", d->window_width);
	_SET_STATIC_INT_FIELD(display_class, "window_height", d->window_height);

	load_framework(env);

	// some apps need the apk path since they directly read their apk
	apk_path = strdup(apk_classpath);

	(*env)->GetJavaVM(env, &jvm);

	/* -- misc -- */

	window = gtk_application_window_new(app);
	GtkWidget *stack = gtk_stack_new();
	gtk_stack_set_transition_type(GTK_STACK(stack), GTK_STACK_TRANSITION_TYPE_SLIDE_LEFT_RIGHT);
	gtk_window_set_child(GTK_WINDOW(window), stack);

	const char *disable_decoration_env = getenv("ATL_DISABLE_WINDOW_DECORATIONS");
	gboolean decorated;
	if (disable_decoration_env)
		decorated = !strcmp(disable_decoration_env, "0") || !strcmp(disable_decoration_env, "false");
	else { // by default only enable decorations if there are any action buttons to show in the title bar
		char *decoration_layout;
		g_object_get(G_OBJECT(gtk_settings_get_default()), "gtk-decoration-layout", &decoration_layout, NULL);
		GString *gstring = g_string_new_take(decoration_layout);
		g_string_replace(gstring, "appmenu", "", 0); // ignore appmenu button
		g_string_replace(gstring, "menu", "", 0);    // ignore menu button
		g_string_replace(gstring, ":", "", 0);       // ignore separation colon
		decorated = gstring->len > 0;
		g_string_free(gstring, TRUE);
	}
	gtk_window_set_decorated(GTK_WINDOW(window), decorated);

	if (getenv("ATL_FORCE_FULLSCREEN"))
		gtk_window_fullscreen(GTK_WINDOW(window));

	// Load default css stylesheet
	GtkCssProvider *cssProvider = gtk_css_provider_new();
	gtk_css_provider_load_from_resource(cssProvider, "/com/gitlab/android-translation-layer/android-translation-layer/default-stylesheet.css");
	gtk_style_context_add_provider_for_display(gdk_display_get_default(), GTK_STYLE_PROVIDER(cssProvider), GTK_STYLE_PROVIDER_PRIORITY_APPLICATION);

	prepare_main_looper(env);

	/* extract native libraries from apk*/
	if (!getenv("ATL_SKIP_NATIVES_EXTRACTION"))
		extract_from_apk("lib/" NATIVE_ARCH "/", "lib/");

	// construct Application
	application_object = J__Context__createApplication(env, _INTPTR(window));
	if ((*env)->ExceptionCheck(env))
		(*env)->ExceptionDescribe(env);

	J__ContentProvider__createContentProviders(env);
	if ((*env)->ExceptionCheck(env))
		(*env)->ExceptionDescribe(env);

	J__Application__onCreate(env, application_object);
	if ((*env)->ExceptionCheck(env))
		(*env)->ExceptionDescribe(env);

	if (d->apk_instrumentation_class) {
		if (d->apk_main_activity_class) {
			fprintf(stderr, "error: both --instrument and --launch-activity supplied, exiting\n");
			exit(1);
		}

		jobject intent = NULL;

		if (d->extra_string_keys) {
			intent = J_new__Intent(env);
			parse_string_extras(env, d->extra_string_keys, intent);
		}

		J__Instrumentation__create(env, _JSTRING(d->apk_instrumentation_class), intent);

		if ((*env)->ExceptionCheck(env))
			(*env)->ExceptionDescribe(env);
	}

	// construct main Activity
	if (!d->apk_instrumentation_class && !d->install_internal) {
		activity_object = J__Activity__createMainActivity(env, _JSTRING(d->apk_main_activity_class),
		                                                  _INTPTR(window), (uri_option && *uri_option) ? _JSTRING(uri_option) : NULL);
		if ((*env)->ExceptionCheck(env))
			(*env)->ExceptionDescribe(env);
		if (uri_option)
			g_free(uri_option);

		if (d->extra_string_keys) {
			jobject intent = _GET_OBJ_FIELD(activity_object, "intent", "Landroid/content/Intent;");
			parse_string_extras(env, d->extra_string_keys, intent);
			g_strfreev(d->extra_string_keys);
		}
	}
	/* -- set the window title and app icon -- */

	if (!d->apk_instrumentation_class) {
		jstring package_name_jstr = J__Context__getPackageName(env, application_object);
		package_name = package_name_jstr ? _CSTRING(package_name_jstr) : NULL;
		if ((*env)->ExceptionCheck(env))
			(*env)->ExceptionDescribe(env);
	}

	jstring app_icon_path_jstr = J__Application__get_app_icon_path(env, application_object);
	const char *app_icon_path = app_icon_path_jstr ? _CSTRING(app_icon_path_jstr) : NULL;
	if ((*env)->ExceptionCheck(env))
		(*env)->ExceptionDescribe(env);

	if (d->install || d->install_internal) {
		if (d->apk_instrumentation_class) {
			fprintf(stderr, "error: --instrument supplied together with --install, exiting\n");
			exit(1);
		}

		if (!package_name || g_strcmp0(package_name, install_id) != 0) {
			fprintf(stderr, "error: invalid APK package name\n");
			exit(1);
		}

		XdpPortal *portal = d->no_portal || d->install_internal ? NULL : xdp_portal_new();

		const char *app_label = _CSTRING(J__Application__get_app_label(env, application_object));
		if ((*env)->ExceptionCheck(env))
			(*env)->ExceptionDescribe(env);

		GVariant *icon_serialized = NULL;
		GBytes *icon_copy = NULL; /* kept for --no-portal, which writes the icon itself */
		const char *icon_ext = NULL;
		if (!d->install_internal) {
			if (app_icon_path) {
				/* we can import the icon as-is */
				extract_from_apk(app_icon_path, app_icon_path);
				char *app_icon_path_full = g_strdup_printf("%s/%s", app_data_dir, app_icon_path);
				GMappedFile *icon_file = g_mapped_file_new(app_icon_path_full, FALSE, NULL);
				g_free(app_icon_path_full);
				if (!icon_file)
					goto render_icon; // not extracted (e.g. not in the APK itself): draw it instead
				GBytes *icon_bytes = g_mapped_file_get_bytes(icon_file);
				GIcon *icon = g_bytes_icon_new(icon_bytes);
				icon_serialized = g_icon_serialize(icon);
				icon_copy = g_bytes_new(g_bytes_get_data(icon_bytes, NULL), g_bytes_get_size(icon_bytes));
				icon_ext = g_str_has_suffix(app_icon_path, ".webp") ? "webp" : g_str_has_suffix(app_icon_path, ".jpg") ? "jpg" : "png";
				g_object_unref(icon);
				g_bytes_unref(icon_bytes);
				g_mapped_file_unref(icon_file);
			} else {
			render_icon:
				/* the icon is a generalized Drawable, let's render it into an SVG */
				_SET_STATIC_BOOL_FIELD(_CACHED_CLASS(VectorDrawable), "direct_draw_override", true);
				GdkPaintable *icon_paintable = _PTR(J__Application__get_app_icon_paintable(env, application_object));
				if ((*env)->ExceptionCheck(env)) {
					(*env)->ExceptionDescribe(env);
					icon_paintable = NULL;
				}
				if (!icon_paintable)
					goto no_icon; // the menu entry is made without an icon
				GString *svg_string = g_string_new("");
				cairo_surface_t *svg_surface = cairo_svg_surface_create_for_stream(cairo_write_func_gstring, svg_string, 108, 108);
				cairo_t *cr = cairo_create(svg_surface);
				GdkSnapshot *snapshot = gtk_snapshot_new();
				gdk_paintable_snapshot(icon_paintable, snapshot, 108, 108);
				GskRenderNode *node = gtk_snapshot_to_node(snapshot);
				gsk_render_node_draw(node, cr);
				gsk_render_node_unref(node);
				g_object_unref(snapshot);
				cairo_destroy(cr);
				cairo_surface_destroy(svg_surface);
				GBytes *icon_bytes = g_string_free_to_bytes(svg_string);
				GIcon *icon = g_bytes_icon_new(icon_bytes);
				icon_serialized = g_icon_serialize(icon);
				icon_copy = g_bytes_ref(icon_bytes);
				icon_ext = "svg";
				g_object_unref(icon);
				g_bytes_unref(icon_bytes);
			}
		no_icon:;
		}

		g_autofree char *dest_name = g_strdup_printf("%s.apk", package_name);
		g_autoptr(GFile) dest = g_file_get_child(installed_dir, dest_name);
		GError *err = NULL;
		if (!g_file_make_directory(installed_dir, NULL, &err)) {
			if (!g_error_matches(err, G_IO_ERROR, G_IO_ERROR_EXISTS)) {
				fprintf(stderr, "can't create APK directory: %s\n", err->message);
				exit(1);
			}
			g_clear_error(&err);
		}

		printf("installing %s to %s\n", apk_name, g_file_peek_path(dest));
		if (!g_file_equal(base_file, dest)) {
			if (!g_file_copy(base_file, dest, G_FILE_COPY_OVERWRITE, NULL, NULL, NULL, &err)) {
				fprintf(stderr, "error copying apk: %s\n", err->message);
				exit(1);
			}
			// Replace the installed splits (none for a single APK) and add OBB files.
			g_autofree char *obb_dir = g_strdup_printf("%s/%s_/Android/obb/%s", app_data_dir_base, package_name, package_name);
			if (!bundle_install(g_file_peek_path(installed_dir), package_name, (char **)apk_list->pdata + 1,
			                    apk_list->len - 2, bundle ? bundle->obbs : NULL, obb_dir))
				exit(1);
		}
		bundle_free(bundle);
		bundle = NULL;

		if (d->install_internal)
			exit(0);

		jstring supported_mime_types_jstr = J__Application__get_supported_mime_types(env, application_object);
		const char *supported_mime_types = supported_mime_types_jstr ? _CSTRING(supported_mime_types_jstr) : NULL;
		if ((*env)->ExceptionCheck(env))
			(*env)->ExceptionDescribe(env);

		GString *exec_cmd = g_string_new("env ");
		if (getenv("RUN_FROM_BUILDDIR")) {
			printf("WARNING: RUN_FROM_BUILDDIR set and --install given: using current directory in desktop entry\n");
			g_string_append_printf(exec_cmd, "-C %s ", g_get_current_dir());
		}
		char *envs[] = {"RUN_FROM_BUILDDIR", "LD_LIBRARY_PATH", "ANDROID_APP_DATA_DIR", "ATL_PROFILE", "ATL_UGLY_ENABLE_LOCATION", "ATL_UGLY_ENABLE_MICROPHONE", "ATL_UGLY_ENABLE_WEBVIEW", "ATL_DISABLE_WINDOW_DECORATIONS", "ATL_FORCE_FULLSCREEN", "ATL_IS_AUTOMOTIVE", "ATL_IS_TELEVISION", "ATL_IS_WATCH"};
		for (int i = 0; i < ARRAY_SIZE(envs); i++) {
			if (atl_profile_launcher_env(envs[i])) {
				g_string_append_printf(exec_cmd, "%s=%s ", envs[i], atl_profile_launcher_env(envs[i]));
			}
		}
		// A packaging wrapper sets ATL_LAUNCHER to itself, so menu entries go through it.
		const char *launcher = getenv("ATL_LAUNCHER");
		g_string_append_printf(exec_cmd, "%s ", launcher && *launcher == '/' ? launcher : d->prgname);
		g_autofree char *launch_id = atl_profile_app_id(package_name);
		g_string_append_printf(exec_cmd, "--gapplication-app-id %s ", launch_id);
		if (d->apk_main_activity_class)
			g_string_append_printf(exec_cmd, "-l %s ", d->apk_main_activity_class);
		if (d->window_width)
			g_string_append_printf(exec_cmd, "-w %d ", d->window_width);
		if (d->window_height)
			g_string_append_printf(exec_cmd, "-h %d ", d->window_height);
		g_string_append_printf(exec_cmd, "%s", g_file_peek_path(dest));

		// The service file stays so a bus activation by name still starts the app, but the menu entry must not
		// ask launchers to activate through D-Bus: the application is NON_UNIQUE, so it never exports
		// org.freedesktop.Application, and KDE reports the failed Activate/ActivateAction call (menu click
		// and every desktop action) instead of falling back to Exec.
		install_dbus_service_file(launch_id, exec_cmd->str);

		GString *desktop_entry = g_string_new("[Desktop Entry]\n"
		                                      "Type=Application\n"
		                                      "StartupNotify=true\n"
		                                      "X-Purism-FormFactor=Workstation;Mobile;\n");
		g_string_append_printf(desktop_entry, "Exec=%s --uri %%u\n", exec_cmd->str);
		g_string_free(exec_cmd, TRUE);
		if (supported_mime_types)
			g_string_append_printf(desktop_entry, "MimeType=%s\n", supported_mime_types);
		if (d->no_portal) {
			gboolean ok = write_own_launcher(app_data_dir_base, package_name, app_label, icon_copy, icon_ext, desktop_entry->str);
			g_string_free(desktop_entry, TRUE);
			exit(ok ? 0 : 1);
		}
		struct dynamic_launcher_callback_data *cb_data = g_new(struct dynamic_launcher_callback_data, 1);
		cb_data->desktop_file_id = g_strdup_printf("%s.desktop", launch_id);
		cb_data->desktop_entry = g_string_free(desktop_entry, FALSE);
		printf("installing %s\n\n%s\n", cb_data->desktop_file_id, cb_data->desktop_entry);
		g_autofree char *launch_label = atl_profile_label(app_label);
		xdp_portal_dynamic_launcher_prepare_install(portal, NULL, launch_label, icon_serialized, XDP_LAUNCHER_APPLICATION, NULL, TRUE, TRUE, NULL, dynamic_launcher_ready_callback, cb_data);
		return;
	}

	if (!d->apk_instrumentation_class)
		gtk_window_set_title(GTK_WINDOW(window), package_name);
	gtk_window_set_default_size(GTK_WINDOW(window), d->window_width, d->window_height);
	g_signal_connect(window, "close-request", G_CALLBACK(app_exit), env);

	GtkWidget *header_bar = gtk_header_bar_new();
	GtkWidget *back_button = back_button_new();

	gtk_header_bar_pack_start(GTK_HEADER_BAR(header_bar), back_button);
	gtk_window_set_titlebar(GTK_WINDOW(window), header_bar);
	GtkDropTarget *drop_target = gtk_drop_target_new(G_TYPE_STRING, GDK_ACTION_COPY);
	g_signal_connect(drop_target, "drop", G_CALLBACK(on_drop), NULL);
	gtk_widget_add_controller(window, GTK_EVENT_CONTROLLER(drop_target));
	gtk_window_present(GTK_WINDOW(window));

	// set package name as application id for window icon on Wayland. Needs a {package_name}.desktop file defining the icon
	const char *app_id = g_application_get_application_id(G_APPLICATION(app));
	GdkToplevel *toplevel = GDK_TOPLEVEL(gtk_native_get_surface(GTK_NATIVE(window)));
	if (GDK_IS_WAYLAND_TOPLEVEL(toplevel) && !d->apk_instrumentation_class && !strcmp(app_id, "com.example.demo_application")) {
		g_autofree char *launch_id = atl_profile_app_id(package_name);
		gdk_wayland_toplevel_set_application_id(GDK_WAYLAND_TOPLEVEL(toplevel), launch_id);
	}

	update_config_for_window(GTK_WINDOW(window));

	if (!d->apk_instrumentation_class && app_icon_path) {
		char *app_icon_path_full = malloc(strlen(app_data_dir) + 1 + strlen(app_icon_path) + 1); // +1 for /, +1 for NULL
		sprintf(app_icon_path_full, "%s/%s", app_data_dir, app_icon_path);

		extract_from_apk(app_icon_path, app_icon_path);

		GError *error = NULL;
		GList *icon_list = g_list_append(NULL, gdk_texture_new_from_filename(app_icon_path_full, &error));
		if (error) {
			fprintf(stderr, "gdk_texture_new_from_filename: %s\n", error->message);
			g_clear_error(&error);
		}
		icon_override(window, icon_list);
		/* if Gtk sets the icon list to NULL, override it again */
		g_signal_connect_after(window, "realize", G_CALLBACK(icon_override), icon_list);
	}

	if (!d->apk_instrumentation_class) {
		activity_start(env, activity_object);

		g_timeout_add(10, G_SOURCE_FUNC(hacky_on_window_focus_changed_callback), env);
	}

	jobject input_queue_callback = g_object_get_data(G_OBJECT(window), "input_queue_callback");
	if (input_queue_callback) {
		jobject input_queue = g_object_get_data(G_OBJECT(window), "input_queue");

		J__InputQueue__Callback__onInputQueueCreated(env, input_queue_callback, input_queue);
		if ((*env)->ExceptionCheck(env))
			(*env)->ExceptionDescribe(env);
	}

	if (strcmp(app_id, "com.example.demo_application")) {
		// This would normally happen automatically, if the GApplication is not contructed with G_APPLICATION_NON_UNIQUE
		g_dbus_connection_call(g_bus_get_sync(G_BUS_TYPE_SESSION, NULL, NULL),
		                       "org.freedesktop.DBus",
		                       "/org/freedesktop/DBus",
		                       "org.freedesktop.DBus",
		                       "RequestName",
		                       g_variant_new("(su)", app_id, G_BUS_NAME_OWNER_FLAGS_NONE),
		                       G_VARIANT_TYPE("(u)"),
		                       0, -1, NULL, NULL, NULL);
	}
}

static void activate(GtkApplication *app, struct jni_callback_data *d)
{
	if (window) { // this is not the first launch, but a DBus activate request to the running app
		gtk_window_present(GTK_WINDOW(window));
		return;
	}
	fprintf(stderr, "error: usage: ./android-translation-layer [app.apk] [-l path/to/activity]\n"
	                "you can specify --help to see the list of options\n");
	exit(1);
}

static gboolean option_uri_cb(const gchar *option_name, const gchar *value, gpointer data, GError **error)
{
	fprintf(stderr, "option_uri_cb: %s %s, %p, %p\n", option_name, value, data, error);
	uri_option = g_strdup(value);
	return TRUE;
}

void init_cmd_parameters(GApplication *app, struct jni_callback_data *d)
{
	const GOptionEntry cmd_params[] = {
		/* clang-format off */
		/* long_name | short_name | flags | arg                 | arg_data                     | description                                                                                   | arg_desc */
		{ "launch-activity",  'l', 0, G_OPTION_ARG_STRING,       &d->apk_main_activity_class,   "the fully qualifed name of the activity you wish to launch (usually the apk's main activity)", "ACTIVITY_NAME" },
		{ "instrument",        0,  0, G_OPTION_ARG_STRING,       &d->apk_instrumentation_class, "the fully qualifed name of the instrumentation you wish to launch",                            "CLASS_NAME"    },
		{ "window-width",     'w', 0, G_OPTION_ARG_INT,          &d->window_width,              "window width to launch with (some apps react poorly to runtime window size adjustments)",      "WIDTH"         },
		{ "window-height",    'h', 0, G_OPTION_ARG_INT,          &d->window_height,             "window height to launch with (some apps react poorly to runtime window size adjustments)",     "HEIGHT"        },
		{ "install",          'i', 0, G_OPTION_ARG_NONE,         &d->install,                   "install .desktop file for the given apk",                                                      NULL            },
		{ "install-internal",  0 , 0, G_OPTION_ARG_NONE,         &d->install_internal,          "copy an apk to _installed_apks_ but don't create a desktop entry",                             NULL            },
		{ "no-portal",         0 , 0, G_OPTION_ARG_NONE,         &d->no_portal,                 "with --install: write the desktop entry and icon directly instead of asking the portal",      NULL            },
		{ "extra-jvm-option", 'X', 0, G_OPTION_ARG_STRING_ARRAY, &d->extra_jvm_options,         "pass an additional option directly to art (e.g -X \"-verbose:jni\")",                          "\"OPTION\""    },
		{ "extra-string-key", 'e', 0, G_OPTION_ARG_STRING_ARRAY, &d->extra_string_keys,         "pass a string extra (-e key=value)",                                                           "\"KEY=VALUE\"" },
		{ "sdk-int",           0 , 0, G_OPTION_ARG_STRING,       &d->sdk_int,                   "shorthand for -X \"-DBuild.VERSION.SDK_INT=<version>\"",                                                           "SDK_INT" },
		/* long_name | short_name | flags                     | arg                  | arg_data     | description                                                                              | arg_desc */
		{ "uri",              'u', G_OPTION_FLAG_OPTIONAL_ARG, G_OPTION_ARG_CALLBACK, option_uri_cb, "open the given URI inside the application",                                               "URI"           },
		{NULL}
		/* clang-format on */
	};

	g_application_add_main_option_entries(G_APPLICATION(app), cmd_params);
}

void init__r_debug();
void remove_ongoing_notifications();

typedef bool(apply_path_overrides_func_type)(char **);
void libc_bio_set_apply_path_overrides_func(apply_path_overrides_func_type *func);

/*
 * The main thread's stack is initialized to 128KiB by Linux.
 * When the stack grows below the allocated mapping, the kernel
 * automagically maps in more memory (as long as there is no existing
 * mapping in the way).
 * However, ART puts in a guard page of it's own in order to catch stack
 * overflows (and if they happen in Java code, it handles them gracefully).
 * When ART uses pthread_getattr_np to get the main thread's stack size,
 * glibc reports RLIMIT_STACK (minus TLS and stuff), while musl reports
 * the current stack size. Therefore on musl we have to pre-grow the stack
 * to make the kernel actually grow the mapping before ART puts in it's guard
 * page and makes further growth impossible.
 */
static void pregrow_stack()
{
	/* set RLIMIT_STACK to 8 MiB, which should fit both our 6 MiB stack and whatever
	 * the libc stores above the top of stack */
	setrlimit(RLIMIT_STACK, &(struct rlimit){8 * MiB, 8 * MiB});
	/* accessing the first element of this array will grow the stack down 6MiB */
	volatile uint8_t dummy[6 * MiB];
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wuninitialized"
	/* noop, but should generate an access because volatile */
	dummy[0] = dummy[0];
#pragma GCC diagnostic pop
}

int main(int argc, char **argv)
{
	GtkApplication *app;
	int status;

	pregrow_stack();

	/* this has to be done in the main executable, so might as well do it here */
	init__r_debug();

	// locale on android is always either C or C.UTF-8, and some apps might unbeknownst to them depend on that
	// for correct functionality
	setenv("LC_ALL", "C.UTF-8", 1);

	libc_bio_set_apply_path_overrides_func(apply_path_overrides);

	int profile_status = atl_profile_init(&argc, &argv);
	if (profile_status) {
		atl_profile_report_launch_failure(argc, argv);
		return profile_status;
	}

	if (argc == 3 && !strcmp(argv[1], "--inspect"))
		return inspect_command(argv[2], "inspect");
	if (argc == 3 && !strcmp(argv[1], "--manifest-id"))
		return inspect_command(argv[2], "manifestId");
	if (argc == 4 && !strcmp(argv[1], "--unpack-bundle"))
		return unpack_bundle_command(argv[2], argv[3]);
	if (argc > 1 && (!strcmp(argv[1], "--list") || !strcmp(argv[1], "--uninstall") ||
	                 !strcmp(argv[1], "--confirm-uninstall") || !strcmp(argv[1], "--keep-data") ||
	                 g_str_has_prefix(argv[1], "--uninstall=")))
		return parse_package_command(argc, argv);

	struct jni_callback_data *callback_data = malloc(sizeof(struct jni_callback_data));
	callback_data->apk_main_activity_class = NULL;
	callback_data->apk_instrumentation_class = NULL;
	callback_data->window_width = 960;
	callback_data->window_height = 540;
	callback_data->install = FALSE;
	callback_data->install_internal = FALSE;
	callback_data->no_portal = FALSE;
	callback_data->prgname = argv[0];
	callback_data->extra_jvm_options = NULL;
	callback_data->extra_string_keys = NULL;
	callback_data->sdk_int = NULL;

	app = gtk_application_new("com.example.demo_application", G_APPLICATION_NON_UNIQUE | G_APPLICATION_HANDLES_OPEN | G_APPLICATION_CAN_OVERRIDE_APP_ID);

	// cmdline related setup
	init_cmd_parameters(G_APPLICATION(app), callback_data);
	g_application_set_option_context_description(G_APPLICATION(app),
	    "  --list                              List installed packages as JSON\n"
	    "  --inspect FILE.apk                  Describe an APK as JSON without running it\n"
	    "  --install --no-portal FILE.apk      Install and write the menu entry directly, without the portal\n"
	    "  --uninstall PACKAGE [--keep-data]   Remove an installed package, optionally retaining its data\n"
	    "  --profile ID                        Use this Android profile (default: $ATL_PROFILE, else personal)");
	g_application_set_option_context_summary(G_APPLICATION(app), "a translation layer for running android applications natively on Linux");

	g_signal_connect(app, "activate", G_CALLBACK(activate), callback_data);
	g_signal_connect(app, "open", G_CALLBACK(open_files), callback_data);
	g_action_map_add_action_entries(G_ACTION_MAP(app), action_entries, action_entries_count, NULL);
	status = g_application_run(G_APPLICATION(app), argc, argv);
	remove_ongoing_notifications();
	g_object_unref(app);

	if (jvm) {
		JNIEnv *env = get_jni_env();
		J__System__exit(env, status);
	}

	return status;
}

/* TODO: recall what this is doing here */
const char dl_loader[] __attribute__((section(".interp"))) = "/lib/ld-linux.so.2";
