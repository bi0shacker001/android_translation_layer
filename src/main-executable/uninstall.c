#include "uninstall.h"
#include "profile.h"

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <glib/gstdio.h>
#include <gtk/gtk.h>
#include <libportal/portal.h>
#include <sys/stat.h>
#include <unistd.h>

#define DIR_FLAGS (O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC)

// Pin every directory component, including the configured data root.
static int open_directory(const char *path)
{
	g_auto(GStrv) parts = g_strsplit(path, "/", -1);
	int fd = openat(AT_FDCWD, g_path_is_absolute(path) ? "/" : ".", DIR_FLAGS);
	for (char **part = parts; fd >= 0 && *part; part++) {
		if (!**part || !strcmp(*part, "."))
			continue;
		int next = openat(fd, *part, DIR_FLAGS);
		close(fd);
		fd = next;
	}
	return fd;
}

// Only descend via directory descriptors. Nested symlinks are unlinked as leaves.
static gboolean remove_tree(int parent, const char *name, gboolean root)
{
	struct stat st;
	if (fstatat(parent, name, &st, AT_SYMLINK_NOFOLLOW) < 0)
		return errno == ENOENT;
	if (!S_ISDIR(st.st_mode)) {
		if (!root)
			return unlinkat(parent, name, 0) == 0;
		errno = ENOTDIR;
		return FALSE;
	}

	g_autofd int fd = openat(parent, name, DIR_FLAGS);
	if (fd < 0)
		return FALSE;
	DIR *dir = fdopendir(fd);
	if (!dir)
		return FALSE;
	fd = -1; // owned by dir
	gboolean ok;
	for (;;) {
		errno = 0;
		struct dirent *entry = readdir(dir);
		if (!entry) {
			ok = errno == 0;
			break;
		}
		if (!strcmp(entry->d_name, ".") || !strcmp(entry->d_name, ".."))
			continue;
		if (!remove_tree(dirfd(dir), entry->d_name, FALSE)) {
			ok = FALSE;
			break;
		}
	}
	closedir(dir);
	return ok && unlinkat(parent, name, AT_REMOVEDIR) == 0;
}

// launch_id: the package in the personal profile, <package>.p_<id> in others (doc/Profiles.md)
static gboolean matches_install(const char *contents, const char *group, const char *launch_id, const char *apk)
{
	g_autoptr(GKeyFile) file = g_key_file_new();
	if (!g_key_file_load_from_data(file, contents, -1, G_KEY_FILE_NONE, NULL))
		return FALSE;
	g_autofree char *exec = g_key_file_get_value(file, group, "Exec", NULL);
	g_autofree char *id = g_strdup_printf(" --gapplication-app-id %s ", launch_id);
	g_autofree char *suffix = g_strconcat(" ", apk, !strcmp(group, "Desktop Entry") ? " --uri %u" : "", NULL);
	return exec && g_str_has_prefix(exec, "env ") && strstr(exec, id) && g_str_has_suffix(exec, suffix);
}

static gboolean remove_launcher(const char *launch_id, const char *apk)
{
	g_autofree char *id = g_strconcat(launch_id, ".desktop", NULL);
	// Internal installs have no launcher and may run without a session bus.
	if (!g_getenv("FLATPAK_ID")) {
		g_autofree char *path = g_build_filename(g_get_user_data_dir(), "xdg-desktop-portal", "applications", id, NULL);
		struct stat st;
		if (lstat(path, &st) < 0)
			return errno == ENOENT;
		if (!S_ISREG(st.st_mode))
			return FALSE;
	}

	g_autoptr(GError) error = NULL;
	g_autoptr(XdpPortal) portal = xdp_portal_new();
	if (!portal)
		return FALSE;
	g_autofree char *entry = xdp_portal_dynamic_launcher_get_desktop_entry(portal, id, &error);
	if (entry && !matches_install(entry, "Desktop Entry", launch_id, apk)) {
		g_printerr("Refusing to remove unrelated launcher %s\n", id);
		return FALSE;
	}
	if (!entry || !xdp_portal_dynamic_launcher_uninstall(portal, id, &error)) {
		g_printerr("Cannot remove %s: %s\n", id, error ? error->message : "portal failure");
		return FALSE;
	}
	return TRUE;
}

/* A menu entry written by --install --no-portal (doc/PackageState.md), and its icon. */
static gboolean remove_own_launcher(const char *base, const char *package, const char *launch_id, const char *apk)
{
	g_autofree char *id = g_strconcat(launch_id, ".desktop", NULL);
	g_autofree char *path = g_build_filename(g_get_user_data_dir(), "applications", id, NULL);
	struct stat st;
	if (lstat(path, &st) < 0)
		return errno == ENOENT;
	g_autofree char *contents = NULL;
	if (!S_ISREG(st.st_mode) || !g_file_get_contents(path, &contents, NULL, NULL))
		return FALSE;
	if (!strstr(contents, "\nX-Rainbow-Android-App=true\n"))
		return TRUE; // not ours; leave it alone
	if (!matches_install(contents, "Desktop Entry", launch_id, apk)) {
		g_printerr("Refusing to remove unrelated menu entry %s\n", path);
		return FALSE;
	}
	if (unlink(path))
		return FALSE;
	const char *types[] = {"png", "webp", "jpg", "svg"};
	for (int i = 0; i < G_N_ELEMENTS(types); i++) {
		g_autofree char *icon_name = g_strdup_printf("%s.icon.%s", package, types[i]);
		g_autofree char *icon = g_build_filename(base, "_registry_", icon_name, NULL);
		if (unlink(icon) && errno != ENOENT)
			return FALSE;
	}
	return TRUE;
}

static void confirmed(GObject *dialog, GAsyncResult *result, gpointer data)
{
	*(int *)data = gtk_alert_dialog_choose_finish(GTK_ALERT_DIALOG(dialog), result, NULL);
}

static gboolean confirm_removal(const char *label, gboolean keep_data)
{
	if (!gtk_init_check())
		return FALSE;
	g_autoptr(GtkAlertDialog) dialog = gtk_alert_dialog_new("Uninstall %s?", label);
	gtk_alert_dialog_set_detail(dialog, keep_data ? "Its data will be kept." : "All of its data will be deleted.");
	gtk_alert_dialog_set_buttons(dialog, (const char *[]){"Cancel", "Uninstall", NULL});
	gtk_alert_dialog_set_cancel_button(dialog, 0);
	gtk_alert_dialog_set_default_button(dialog, 0);
	int choice = -2;
	gtk_alert_dialog_choose(dialog, NULL, NULL, confirmed, &choice);
	while (choice == -2)
		g_main_context_iteration(NULL, TRUE);
	return choice == 1;
}

int uninstall_package(const char *base, const char *package, const char *label, gboolean keep_data, gboolean confirm)
{
	if (confirm && !confirm_removal(label, keep_data))
		return 2;

	g_autofree char *name = g_strconcat(package, ".apk", NULL);
	g_autofree char *apk = g_build_filename(base, "_installed_apks_", name, NULL);
	g_autofree char *data = g_strconcat(package, "_", NULL);
	g_autofree char *launch_id = atl_profile_app_id(package);
	g_autofree char *service = g_strconcat(launch_id, ".service", NULL);
	g_autofree char *services = g_build_filename(g_get_user_data_dir(), "dbus-1", "services", NULL);
	g_autofd int root = open_directory(base);
	g_autofd int installed = openat(root, "_installed_apks_", DIR_FLAGS);
	struct stat st;
	if (installed < 0 || fstatat(installed, name, &st, AT_SYMLINK_NOFOLLOW) || !S_ISREG(st.st_mode))
		return 1;
	g_autofd int app = openat(root, data, DIR_FLAGS);
	if (app < 0 && errno != ENOENT)
		return 1;

	g_autofd int bus = g_getenv("FLATPAK_ID") ? -1 : open_directory(services);
	if (bus < 0 && !g_getenv("FLATPAK_ID") && errno != ENOENT)
		return 1;
	g_autofd int file = bus < 0 ? -1 : openat(bus, service, O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
	if (file < 0 && bus >= 0 && errno != ENOENT)
		return 1;
	if (file >= 0) {
		char contents[16384];
		if (fstat(file, &st) || !S_ISREG(st.st_mode) || st.st_size >= sizeof(contents) ||
		    read(file, contents, sizeof(contents)) != st.st_size)
			return 1;
		contents[st.st_size] = 0;
		if (!matches_install(contents, "D-BUS Service", launch_id, apk)) {
			g_printerr("Refusing to remove unrelated service %s\n", service);
			return 1;
		}
	}

	if (!remove_own_launcher(base, package, launch_id, apk) || !remove_launcher(launch_id, apk))
		return 1;
	if (file >= 0 && unlinkat(bus, service, 0))
		return 1;
	if (app >= 0 && !(keep_data ? remove_tree(app, "lib", TRUE) : remove_tree(root, data, TRUE)))
		return 1;
	g_autofree char *splits = g_strconcat(package, ".splits", NULL); // doc/PackageState.md, "App bundles"
	if (!remove_tree(installed, splits, TRUE))
		return 1;
	return unlinkat(installed, name, 0) == 0 ? 0 : 1;
}
