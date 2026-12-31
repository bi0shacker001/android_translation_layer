#pragma once

#include <glib.h>

/*
 * Android profiles (doc/Profiles.md, tracker #1019 piece P1).
 *
 * atl_profile_init() runs first in main(). It takes the profile from "--profile <id>" (removed
 * from argv), else ATL_PROFILE, else "personal"; checks the id, the profile base and the
 * profile record; and for a profile other than personal points ANDROID_APP_DATA_DIR at
 * <base>/profiles/<id> for this process, so every existing path in ATL (C and Java) lands in
 * the profile. It sets ATL_PROFILE to the id, which is how the Java side learns it.
 *
 * Returns 0 to go on, or the exit status: 2 for an id that is not valid or has no profile,
 * 3 for a profile that is paused or locked, or that is there but may not be opened.
 */
int atl_profile_init(int *argc, char ***argv);

/*
 * After atl_profile_init() refused: when argv carries --gapplication-app-id (every menu entry
 * and D-Bus service file ATL writes does), tell the person why through a desktop notification,
 * since nobody sees stderr there. Does nothing for a command line or when init did not refuse.
 */
void atl_profile_report_launch_failure(int argc, char **argv);

/* The profile id ("personal" when none was given). */
const char *atl_profile_id(void);
gboolean atl_profile_is_personal(void);

/* The name people see ("Work"); the id when the record has none. */
const char *atl_profile_name(void);

/*
 * GApplication id, Wayland app id, StartupWMClass and menu entry file name for a package in
 * this profile: "<package>" in personal, "<package>.p_<id>" (every '-' as '_') elsewhere.
 * Free with g_free().
 */
char *atl_profile_app_id(const char *package);

/* A menu label for this profile: "<label>" in personal, "<label> (<profile name>)" elsewhere. */
char *atl_profile_label(const char *label);

/*
 * Value of an environment variable as it should be written into a menu entry or D-Bus
 * service file that starts this app again: ANDROID_APP_DATA_DIR as it was before
 * atl_profile_init() changed it, ATL_PROFILE only outside personal, others unchanged.
 */
const char *atl_profile_launcher_env(const char *name);

