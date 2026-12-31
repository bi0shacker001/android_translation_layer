#include "profile.h"

#include <errno.h>
#include <gio/gio.h>
#include <fcntl.h>
#include <glib/gstdio.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define DIR_FLAGS (O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC)
#define RECORD_MAX (64 * 1024)

static char *profile_id = NULL;
static char *profile_name = NULL;
static char *original_data_dir = NULL; // ANDROID_APP_DATA_DIR before init, NULL if unset
/* Why atl_profile_init() refused, for atl_profile_report_launch_failure(): "invalid", "missing",
 * "denied", "paused", "locked" or "inactive". NULL when it did not refuse. */
static const char *failure = NULL;

/* doc/Profiles.md "Identity": 1 to 32 of a-z 0-9 '-', starting with a letter. */
static gboolean valid_id(const char *id)
{
	size_t n = strlen(id);
	if (n < 1 || n > 32 || id[0] < 'a' || id[0] > 'z')
		return FALSE;
	for (size_t i = 0; i < n; i++)
		if (!((id[i] >= 'a' && id[i] <= 'z') || (id[i] >= '0' && id[i] <= '9') || id[i] == '-'))
			return FALSE;
	return TRUE;
}

/*
 * Reads the string members of the top-level object of a profile record (doc/Profiles.md).
 * Only what ATL needs at start-up: nested values are skipped, numbers are kept as text.
 * Returns NULL if the text is not one JSON object.
 */
static void skip_ws(const char **p)
{
	while (**p == ' ' || **p == '\t' || **p == '\n' || **p == '\r')
		(*p)++;
}

static char *parse_string(const char **p)
{
	if (**p != '"')
		return NULL;
	(*p)++;
	GString *out = g_string_new(NULL);
	while (**p && **p != '"') {
		char c = *(*p)++;
		if ((unsigned char)c < 0x20)
			goto fail;
		if (c != '\\') {
			g_string_append_c(out, c);
			continue;
		}
		c = *(*p)++;
		switch (c) {
			case '"': case '\\': case '/': g_string_append_c(out, c); break;
			case 'b': g_string_append_c(out, '\b'); break;
			case 'f': g_string_append_c(out, '\f'); break;
			case 'n': g_string_append_c(out, '\n'); break;
			case 'r': g_string_append_c(out, '\r'); break;
			case 't': g_string_append_c(out, '\t'); break;
			case 'u': {
				char hex[5] = {0};
				for (int i = 0; i < 4; i++) {
					if (!g_ascii_isxdigit(**p))
						goto fail;
					hex[i] = *(*p)++;
				}
				gunichar u = strtoul(hex, NULL, 16);
				if (u >= 0xd800 && u <= 0xdfff)
					u = 0xfffd; // surrogate pairs never occur in names we write; replace rather than decode
				g_string_append_unichar(out, u);
				break;
			}
			default:
				goto fail;
		}
	}
	if (**p != '"')
		goto fail;
	(*p)++;
	return g_string_free(out, FALSE);
fail:
	g_string_free(out, TRUE);
	return NULL;
}

static gboolean skip_value(const char **p, int depth)
{
	skip_ws(p);
	if (depth > 16)
		return FALSE;
	if (**p == '"') {
		g_autofree char *s = parse_string(p);
		return s != NULL;
	}
	if (**p == '{' || **p == '[') {
		char close = **p == '{' ? '}' : ']';
		gboolean object = **p == '{';
		(*p)++;
		skip_ws(p);
		if (**p == close) {
			(*p)++;
			return TRUE;
		}
		for (;;) {
			if (object) {
				g_autofree char *k = parse_string(p);
				skip_ws(p);
				if (!k || *(*p)++ != ':')
					return FALSE;
			}
			if (!skip_value(p, depth + 1))
				return FALSE;
			skip_ws(p);
			if (**p == ',') {
				(*p)++;
				skip_ws(p);
				continue;
			}
			if (**p != close)
				return FALSE;
			(*p)++;
			return TRUE;
		}
	}
	const char *start = *p;
	while (**p && strchr("0123456789+-.eEtruefalsn", **p))
		(*p)++;
	return *p != start;
}

static GHashTable *parse_record(const char *text)
{
	const char *p = text;
	skip_ws(&p);
	if (*p++ != '{')
		return NULL;
	GHashTable *members = g_hash_table_new_full(g_str_hash, g_str_equal, g_free, g_free);
	skip_ws(&p);
	if (*p == '}')
		goto done;
	for (;;) {
		char *key = parse_string(&p);
		skip_ws(&p);
		if (!key || *p++ != ':') {
			g_free(key);
			goto fail;
		}
		skip_ws(&p);
		const char *start = p;
		if (*p == '"') {
			char *value = parse_string(&p);
			if (!value) {
				g_free(key);
				goto fail;
			}
			g_hash_table_replace(members, key, value);
		} else {
			if (!skip_value(&p, 1)) {
				g_free(key);
				goto fail;
			}
			if (*start != '{' && *start != '[')
				g_hash_table_replace(members, key, g_strndup(start, p - start));
			else
				g_free(key);
		}
		skip_ws(&p);
		if (*p == ',') {
			p++;
			skip_ws(&p);
			continue;
		}
		if (*p != '}')
			goto fail;
		break;
	}
done:
	p++;
	skip_ws(&p);
	if (*p)
		goto fail;
	return members;
fail:
	g_hash_table_destroy(members);
	return NULL;
}

/* Reads <root>/_profiles_/<id>.json without following symbolic links. NULL if absent or unreadable;
 * *denied is set when the directory or file exists but this process may not open it. */
static char *read_record(int root, const char *id, gboolean *denied)
{
	g_autofd int dir = openat(root, "_profiles_", DIR_FLAGS);
	if (dir < 0) {
		*denied = errno == EACCES || errno == EPERM;
		return NULL;
	}
	g_autofree char *name = g_strconcat(id, ".json", NULL);
	g_autofd int fd = openat(dir, name, O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
	if (fd < 0)
		*denied = errno == EACCES || errno == EPERM;
	struct stat st;
	if (fd < 0 || fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_size <= 0 || st.st_size > RECORD_MAX)
		return NULL;
	char *text = g_malloc(st.st_size + 1);
	ssize_t got = 0;
	while (got < st.st_size) {
		ssize_t r = read(fd, text + got, st.st_size - got);
		if (r <= 0) {
			g_free(text);
			return NULL;
		}
		got += r;
	}
	text[got] = 0;
	return text;
}

/* The data root itself may be a link the person made; what is inside it is opened without following links. */
static int open_root(const char *path)
{
	return open(path, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
}

/*
 * The data root (the personal profile base). An ATL process in another profile exports it as
 * ATL_DATA_ROOT, because its ANDROID_APP_DATA_DIR then names the profile base; ATL processes it
 * starts (bundle unpacking, a second app) inherit both and must not nest the profile again.
 */
static char *data_root(void)
{
	const char *inherited = g_getenv("ATL_DATA_ROOT");
	if (inherited && *inherited)
		return g_canonicalize_filename(inherited, NULL);
	const char *configured = g_getenv("ANDROID_APP_DATA_DIR");
	if (configured && *configured)
		return g_canonicalize_filename(configured, NULL);
	return g_build_filename(g_get_home_dir(), ".local", "share", "android_translation_layer", NULL);
}

/* Takes "--profile ID" / "--profile=ID" out of argv. Returns the value, or NULL. */
static char *take_option(int *argc, char ***argv, gboolean *bad)
{
	char *value = NULL;
	int out = 1;
	for (int i = 1; i < *argc; i++) {
		char *arg = (*argv)[i];
		if (!strcmp(arg, "--")) {
			// everything after "--" belongs to the app
			for (; i < *argc; i++)
				(*argv)[out++] = (*argv)[i];
			break;
		}
		if (!strcmp(arg, "--profile")) {
			if (value || i + 1 >= *argc) {
				*bad = TRUE;
				return value;
			}
			value = (*argv)[++i];
			continue;
		}
		if (g_str_has_prefix(arg, "--profile=")) {
			if (value) {
				*bad = TRUE;
				return value;
			}
			value = arg + strlen("--profile=");
			continue;
		}
		(*argv)[out++] = arg;
	}
	(*argv)[out] = NULL;
	*argc = out;
	return value;
}

int atl_profile_init(int *argc, char ***argv)
{
	const char *inherited_root = g_getenv("ATL_DATA_ROOT");
	const char *env_data_dir = inherited_root && *inherited_root ? inherited_root : g_getenv("ANDROID_APP_DATA_DIR");
	original_data_dir = env_data_dir ? g_strdup(env_data_dir) : NULL;

	gboolean bad = FALSE;
	const char *requested = take_option(argc, argv, &bad);
	if (bad) {
		fprintf(stderr, "error: --profile takes one profile id, given once\n");
		failure = "invalid";
		return 2;
	}
	if (!requested) {
		const char *env = g_getenv("ATL_PROFILE");
		requested = env && *env ? env : "personal";
	}
	if (!valid_id(requested)) {
		fprintf(stderr, "error: \"%s\" is not a valid Android profile id\n", requested);
		failure = "invalid";
		return 2;
	}
	profile_id = g_strdup(requested);
	g_setenv("ATL_PROFILE", profile_id, TRUE);
	g_autofree char *root_path = data_root();
	if (!strcmp(profile_id, "personal")) {
		profile_name = g_strdup("Personal");
		if (inherited_root && *inherited_root) { // started from another profile's process
			g_setenv("ANDROID_APP_DATA_DIR", root_path, TRUE);
			g_unsetenv("ATL_DATA_ROOT");
		}
		return 0;
	}

	// A profile that is there but that this process may not open (EACCES, EPERM) is refused like
	// a paused one (status 3), not reported as missing (doc/Profiles.md, "Entering a profile").
	gboolean denied = FALSE;
	g_autofd int root = open_root(root_path);
	if (root < 0)
		denied = errno == EACCES || errno == EPERM;
	g_autofd int profiles = root < 0 ? -1 : openat(root, "profiles", DIR_FLAGS);
	if (root >= 0 && profiles < 0)
		denied = errno == EACCES || errno == EPERM;
	g_autofd int base = profiles < 0 ? -1 : openat(profiles, profile_id, DIR_FLAGS);
	if (profiles >= 0 && base < 0)
		denied = errno == EACCES || errno == EPERM;
	g_autofree char *text = root < 0 ? NULL : read_record(root, profile_id, &denied);
	g_autoptr(GHashTable) record = text ? parse_record(text) : NULL;
	if (denied) {
		fprintf(stderr, "error: Android profile \"%s\" can't be opened: permission denied\n", profile_id);
		failure = "denied";
		return 3;
	}
	if (base < 0 || !record) {
		fprintf(stderr, "error: there is no Android profile \"%s\"\n", profile_id);
		failure = "missing";
		return 2;
	}
	const char *id = g_hash_table_lookup(record, "id");
	if (id && strcmp(id, profile_id)) {
		fprintf(stderr, "error: the record of Android profile \"%s\" names another profile\n", profile_id);
		failure = "missing";
		return 2;
	}
	const char *name = g_hash_table_lookup(record, "name");
	profile_name = g_strdup(name && *name ? name : profile_id);
	g_strdelimit(profile_name, "\n\r\t", ' ');
	const char *state = g_hash_table_lookup(record, "state");
	if (state && strcmp(state, "active")) {
		failure = !strcmp(state, "paused") ? "paused" : !strcmp(state, "locked") ? "locked" : "inactive";
		fprintf(stderr, "error: Android profile \"%s\" is %s\n", profile_id, !strcmp(failure, "inactive") ? "not active" : failure);
		return 3;
	}

	g_autofree char *profile_base = g_build_filename(root_path, "profiles", profile_id, NULL);
	g_setenv("ANDROID_APP_DATA_DIR", profile_base, TRUE);
	g_setenv("ATL_DATA_ROOT", root_path, TRUE);
	return 0;
}

const char *atl_profile_id(void)
{
	return profile_id ? profile_id : "personal";
}

gboolean atl_profile_is_personal(void)
{
	return !strcmp(atl_profile_id(), "personal");
}

const char *atl_profile_name(void)
{
	return profile_name ? profile_name : "Personal";
}

char *atl_profile_app_id(const char *package)
{
	if (atl_profile_is_personal())
		return g_strdup(package);
	char *id = g_strdup_printf("%s.p_%s", package, atl_profile_id());
	for (char *c = id + strlen(package); *c; c++)
		if (*c == '-')
			*c = '_';
	return id;
}

char *atl_profile_label(const char *label)
{
	if (atl_profile_is_personal())
		return g_strdup(label);
	return g_strdup_printf("%s (%s)", label, atl_profile_name());
}

const char *atl_profile_launcher_env(const char *name)
{
	if (!strcmp(name, "ANDROID_APP_DATA_DIR"))
		return original_data_dir;
	if (!strcmp(name, "ATL_PROFILE"))
		return atl_profile_is_personal() ? NULL : atl_profile_id();
	return getenv(name);
}

/* The Name of the menu entry this tool wrote for app_id, or NULL (only entries marked as ours). */
static char *own_entry_name(const char *app_id)
{
	if (!g_application_id_is_valid(app_id))
		return NULL;
	g_autofree char *file = g_strconcat(app_id, ".desktop", NULL);
	g_autofree char *path = g_build_filename(g_get_user_data_dir(), "applications", file, NULL);
	g_autoptr(GKeyFile) entry = g_key_file_new();
	if (!g_key_file_load_from_file(entry, path, G_KEY_FILE_NONE, NULL)
	    || !g_key_file_get_boolean(entry, G_KEY_FILE_DESKTOP_GROUP, "X-Rainbow-Android-App", NULL))
		return NULL;
	char *name = g_key_file_get_string(entry, G_KEY_FILE_DESKTOP_GROUP, G_KEY_FILE_DESKTOP_KEY_NAME, NULL);
	if (name && !*name)
		g_clear_pointer(&name, g_free);
	return name;
}

void atl_profile_report_launch_failure(int argc, char **argv)
{
	const char *app_id = NULL;
	for (int i = 1; i < argc; i++) {
		if (!strcmp(argv[i], "--gapplication-app-id") && i + 1 < argc)
			app_id = argv[++i];
		else if (g_str_has_prefix(argv[i], "--gapplication-app-id="))
			app_id = argv[i] + strlen("--gapplication-app-id=");
	}
	// Only a start from a menu entry or D-Bus service file (they always pass the app id) has
	// nobody watching stderr; a command line keeps its one line there.
	if (!failure || !app_id)
		return;
	g_autofree char *label = own_entry_name(app_id);
	g_autofree char *summary = label ? g_strdup_printf("Can't open %s", label) : g_strdup("Can't open this Android app");
	const char *who = profile_name ? profile_name : profile_id ? profile_id : "?";
	g_autofree char *body = NULL;
	if (!strcmp(failure, "paused"))
		body = g_strdup_printf("%s is paused. Resume it in Android apps to open this app.", who);
	else if (!strcmp(failure, "locked"))
		body = g_strdup_printf("%s is locked. Unlock it to open this app.", who);
	else if (!strcmp(failure, "inactive"))
		body = g_strdup_printf("%s is not active.", who);
	else if (!strcmp(failure, "denied"))
		body = g_strdup_printf("Its Android profile \u201c%s\u201d can't be opened: permission denied.", who);
	else if (!strcmp(failure, "missing"))
		body = g_strdup_printf("Its Android profile \u201c%s\u201d no longer exists.", who);
	else
		body = g_strdup("Its menu entry names an Android profile that isn't valid.");
	g_autofree char *escaped = g_markup_escape_text(body, -1);

	g_autoptr(GDBusConnection) bus = g_bus_get_sync(G_BUS_TYPE_SESSION, NULL, NULL);
	if (!bus)
		return;
	GVariantBuilder hints;
	g_variant_builder_init(&hints, G_VARIANT_TYPE_VARDICT);
	g_variant_builder_add(&hints, "{sv}", "desktop-entry", g_variant_new_string("com.oniimediaworks.rainbow.AndroidApps"));
	g_variant_builder_add(&hints, "{sv}", "x-rainbow-android-app-id", g_variant_new_string(app_id));
	g_variant_builder_add(&hints, "{sv}", "x-rainbow-android-profile-failure", g_variant_new_string(failure));
	g_autoptr(GError) error = NULL;
	g_autoptr(GVariant) reply = g_dbus_connection_call_sync(
	    bus, "org.freedesktop.Notifications", "/org/freedesktop/Notifications", "org.freedesktop.Notifications", "Notify",
	    g_variant_new("(susssasa{sv}i)", "Android apps", 0, "application-vnd.android.package-archive", summary, escaped,
	                  NULL, &hints, -1),
	    G_VARIANT_TYPE("(u)"), G_DBUS_CALL_FLAGS_NONE, 3000, NULL, &error);
	if (!reply)
		fprintf(stderr, "note: could not show a notification: %s\n", error->message);
}
