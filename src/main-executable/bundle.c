#include "bundle.h"

#include <errno.h>
#include <gio/gio.h>
#include <glib/gstdio.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>

/* Leftover unpack directories older than this are removed on the next unpack. */
#define STALE_SECONDS (24 * 60 * 60)

gboolean bundle_is_bundle_path(const char *path)
{
	g_autofree char *lower = g_ascii_strdown(path, -1);
	return g_str_has_suffix(lower, ".xapk") || g_str_has_suffix(lower, ".apkm") || g_str_has_suffix(lower, ".apks");
}

static void remove_tree(const char *path)
{
	GDir *dir = g_dir_open(path, 0, NULL);
	if (dir) {
		const char *name;
		while ((name = g_dir_read_name(dir))) {
			g_autofree char *child = g_build_filename(path, name, NULL);
			if (g_file_test(child, G_FILE_TEST_IS_DIR) && !g_file_test(child, G_FILE_TEST_IS_SYMLINK))
				remove_tree(child);
			else
				g_unlink(child);
		}
		g_dir_close(dir);
	}
	g_rmdir(path);
}

static char *bundles_root(void)
{
	return g_build_filename(g_get_user_cache_dir(), "android_translation_layer", "bundles", NULL);
}

static void remove_stale(const char *root)
{
	GDir *dir = g_dir_open(root, 0, NULL);
	if (!dir)
		return;
	const char *name;
	time_t now = time(NULL);
	while ((name = g_dir_read_name(dir))) {
		g_autofree char *child = g_build_filename(root, name, NULL);
		GStatBuf st;
		if (g_lstat(child, &st) == 0 && S_ISDIR(st.st_mode) && now - st.st_mtime > STALE_SECONDS)
			remove_tree(child);
	}
	g_dir_close(dir);
}

void bundle_free(struct bundle *bundle)
{
	if (!bundle)
		return;
	if (bundle->dir)
		remove_tree(bundle->dir);
	g_free(bundle->dir);
	g_ptr_array_unref(bundle->apks);
	g_ptr_array_unref(bundle->obbs);
	g_free(bundle);
}

struct bundle *bundle_open(const char *path)
{
	g_autofree char *root = bundles_root();
	if (g_mkdir_with_parents(root, 0700) < 0) {
		fprintf(stderr, "error: can't create %s: %s\n", root, g_strerror(errno));
		return NULL;
	}
	remove_stale(root);
	g_autofree char *template = g_build_filename(root, "XXXXXX", NULL);
	if (!g_mkdtemp_full(template, 0700)) {
		fprintf(stderr, "error: can't create a directory in %s: %s\n", root, g_strerror(errno));
		return NULL;
	}
	struct bundle *bundle = g_new0(struct bundle, 1);
	bundle->dir = g_strdup(template);
	bundle->apks = g_ptr_array_new_with_free_func(g_free);
	bundle->obbs = g_ptr_array_new_with_free_func(g_free);

	g_autofree char *self = g_file_read_link("/proc/self/exe", NULL);
	g_autofree char *full = g_canonicalize_filename(path, NULL);
	char *argv[] = {self ? self : "android-translation-layer", "--unpack-bundle", full, bundle->dir, NULL};
	g_autofree char *out = NULL;
	g_autofree char *err = NULL;
	int status = 0;
	GError *error = NULL;
	printf("unpacking %s\n", path);
	if (!g_spawn_sync(NULL, argv, NULL, self ? 0 : G_SPAWN_SEARCH_PATH, NULL, NULL, &out, &err, &status, &error) ||
	    !g_spawn_check_wait_status(status, NULL)) {
		fprintf(stderr, "error: can't unpack %s%s%s\n", path, error ? ": " : "", error ? error->message : "");
		if (err) {
			/* the Java exception names the reason; print only its message lines */
			g_auto(GStrv) lines = g_strsplit(err, "\n", -1);
			for (char **line = lines; *line; line++)
				if (strstr(*line, "IOException: "))
					fprintf(stderr, "%s\n", strstr(*line, "IOException: ") + strlen("IOException: "));
		}
		g_clear_error(&error);
		bundle_free(bundle);
		return NULL;
	}
	g_auto(GStrv) lines = g_strsplit(out ? out : "", "\n", -1);
	for (char **line = lines; *line; line++) {
		if (g_str_has_prefix(*line, "base ") || g_str_has_prefix(*line, "split "))
			g_ptr_array_add(bundle->apks, g_strdup(strchr(*line, ' ') + 1));
		else if (g_str_has_prefix(*line, "obb "))
			g_ptr_array_add(bundle->obbs, g_strdup(*line + 4));
		else if (g_str_has_prefix(*line, "dropped "))
			printf("leaving out %s (native code for another CPU)\n", *line + 8);
	}
	if (bundle->apks->len == 0 || !g_str_has_prefix(lines[0], "base ")) {
		fprintf(stderr, "error: no base APK found in %s\n", path);
		bundle_free(bundle);
		return NULL;
	}
	return bundle;
}

static gint compare_strings(gconstpointer a, gconstpointer b)
{
	return strcmp(*(char *const *)a, *(char *const *)b);
}

void bundle_add_installed_splits(const char *installed_dir, const char *package, GPtrArray *list)
{
	g_autofree char *name = g_strconcat(package, ".splits", NULL);
	g_autofree char *splits = g_build_filename(installed_dir, name, NULL);
	if (g_file_test(splits, G_FILE_TEST_IS_SYMLINK))
		return;
	GDir *dir = g_dir_open(splits, 0, NULL);
	if (!dir)
		return;
	g_autoptr(GPtrArray) found = g_ptr_array_new_with_free_func(g_free);
	const char *entry;
	while ((entry = g_dir_read_name(dir))) {
		g_autofree char *path = g_build_filename(splits, entry, NULL);
		if (g_str_has_suffix(entry, ".apk") && g_file_test(path, G_FILE_TEST_IS_REGULAR) &&
		    !g_file_test(path, G_FILE_TEST_IS_SYMLINK))
			g_ptr_array_add(found, g_steal_pointer(&path));
	}
	g_dir_close(dir);
	g_ptr_array_sort(found, compare_strings);
	for (guint i = 0; i < found->len; i++)
		g_ptr_array_add(list, g_strdup(found->pdata[i]));
}

static gboolean copy_file(const char *from, const char *to)
{
	g_autoptr(GFile) src = g_file_new_for_path(from);
	g_autoptr(GFile) dest = g_file_new_for_path(to);
	GError *err = NULL;
	if (!g_file_copy(src, dest, G_FILE_COPY_OVERWRITE | G_FILE_COPY_NOFOLLOW_SYMLINKS, NULL, NULL, NULL, &err)) {
		fprintf(stderr, "error copying %s: %s\n", from, err->message);
		g_error_free(err);
		return FALSE;
	}
	return TRUE;
}

gboolean bundle_install(const char *installed_dir, const char *package, char **splits, int nsplits,
                        GPtrArray *obbs, const char *obb_dir)
{
	g_autofree char *name = g_strconcat(package, ".splits", NULL);
	g_autofree char *final = g_build_filename(installed_dir, name, NULL);
	g_autofree char *tmp_name = g_strconcat(".", package, ".splits.new", NULL);
	g_autofree char *staging = g_build_filename(installed_dir, tmp_name, NULL);
	g_autofree char *old_name = g_strconcat(".", package, ".splits.old", NULL);
	g_autofree char *old = g_build_filename(installed_dir, old_name, NULL);

	/* Copy new splits beside the old ones, then swap, so a failed copy leaves the old set. */
	remove_tree(staging);
	if (nsplits > 0) {
		if (g_mkdir(staging, 0755) < 0) {
			fprintf(stderr, "error: can't create %s: %s\n", staging, g_strerror(errno));
			return FALSE;
		}
		for (int i = 0; i < nsplits; i++) {
			g_autofree char *base = g_path_get_basename(splits[i]);
			g_autofree char *target = g_build_filename(staging, base, NULL);
			if (!g_str_has_suffix(base, ".apk") || g_file_test(target, G_FILE_TEST_EXISTS)) {
				fprintf(stderr, "error: split %s needs a unique name ending in .apk\n", splits[i]);
				remove_tree(staging);
				return FALSE;
			}
			if (!copy_file(splits[i], target)) {
				remove_tree(staging);
				return FALSE;
			}
		}
	}
	remove_tree(old);
	if (g_file_test(final, G_FILE_TEST_EXISTS) && g_rename(final, old) < 0) {
		fprintf(stderr, "error: can't replace %s: %s\n", final, g_strerror(errno));
		remove_tree(staging);
		return FALSE;
	}
	if (nsplits > 0 && g_rename(staging, final) < 0) {
		fprintf(stderr, "error: can't install splits to %s: %s\n", final, g_strerror(errno));
		g_rename(old, final);
		return FALSE;
	}
	remove_tree(old);
	for (int i = 0; i < nsplits; i++)
		printf("installed split %s\n", splits[i]);

	if (obbs && obbs->len) {
		if (g_mkdir_with_parents(obb_dir, 0755) < 0) {
			fprintf(stderr, "error: can't create %s: %s\n", obb_dir, g_strerror(errno));
			return FALSE;
		}
		for (guint i = 0; i < obbs->len; i++) {
			g_autofree char *base = g_path_get_basename(obbs->pdata[i]);
			g_autofree char *target = g_build_filename(obb_dir, base, NULL);
			if (!copy_file(obbs->pdata[i], target))
				return FALSE;
			printf("installed %s\n", target);
		}
	}
	return TRUE;
}
