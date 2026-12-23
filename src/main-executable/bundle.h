#pragma once

#include <glib.h>

/* App bundles (XAPK, APKM, APKS) and installed split APKs.
 * Specification: doc/PackageState.md, "App bundles". Tracked in mytop-project/tracker#1019 (P15). */

struct bundle {
	char *dir;   /* temporary directory the bundle was unpacked into */
	GPtrArray *apks; /* base APK first, then splits (char *) */
	GPtrArray *obbs; /* OBB files (char *) */
};

/* Whether a path names a bundle file by its extension (.xapk, .apkm, .apks). */
gboolean bundle_is_bundle_path(const char *path);

/* Unpack a bundle by running this executable with --unpack-bundle. NULL on failure (reason printed). */
struct bundle *bundle_open(const char *path);
void bundle_free(struct bundle *bundle);

/* Split APKs installed beside <installed_dir>/<package>.apk, sorted; appended to list. */
void bundle_add_installed_splits(const char *installed_dir, const char *package, GPtrArray *list);

/* Replace the installed splits of a package with splits[] (may be empty), and copy OBB files
 * into obb_dir. FALSE on failure (reason printed). */
gboolean bundle_install(const char *installed_dir, const char *package, char **splits, int nsplits,
                        GPtrArray *obbs, const char *obb_dir);
