// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.CrossProfileApps;
import android.os.Process;
import android.os.UserHandle;
import android.os.UserManager;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

/**
 * Android profile checks (tracker #1019 piece P1, doc/Profiles.md). The same checks run in the
 * personal profile (T2) and in a second profile (T1 profiles); the harness reads the
 * profile_identity detail to see which profile the app believed it was in.
 */
final class ProbeProfile {
	private ProbeProfile() {}

	static String profile() {
		String id = System.getenv("ATL_PROFILE");
		return id == null || id.isEmpty() ? "personal" : id;
	}

	static void run(final ProbeActivity a) {
		final UserManager um = (UserManager) a.getSystemService(Context.USER_SERVICE);

		a.check("profile_identity", new ProbeActivity.Check() {
			public String run() throws Throwable {
				UserHandle me = Process.myUserHandle();
				long user = um.getSerialNumberForUser(me);
				String files = a.getFilesDir().getAbsolutePath();
				String id = profile();
				String detail = "profile=" + id + " user=" + user + " files=" + files;
				// marker for the harness: which profile wrote into this data folder
				try (FileOutputStream out = new FileOutputStream(new File(a.getFilesDir(), "profile_marker.txt"))) {
					out.write(id.getBytes("UTF-8"));
				}
				if (id.equals("personal"))
					return user == 0 && !files.contains("/profiles/") ? detail : "FAIL:" + detail;
				return user >= 10 && files.contains("/profiles/" + id + "/") ? detail : "FAIL:" + detail;
			}
		});

		a.check("profile_user_profiles", new ProbeActivity.Check() {
			public String run() throws Throwable {
				List<UserHandle> list = um.getUserProfiles();
				UserHandle me = Process.myUserHandle();
				if (list.isEmpty() || !list.get(0).equals(me))
					return "FAIL:own profile not first: " + list;
				return list.size() + " profile(s), own first";
			}
		});

		a.check("profile_cross_profile_denied", new ProbeActivity.Check() {
			public String run() throws Throwable {
				// ATL reports the API level each app asks for, not the level it implements, so test for the class itself.
				CrossProfileApps cpa;
				try {
					cpa = a.getSystemService(CrossProfileApps.class);
				} catch (NoClassDefFoundError e) {
					return "SKIP:no CrossProfileApps class";
				}
				if (cpa == null)
					return "FAIL:no CrossProfileApps service";
				List<UserHandle> targets = cpa.getTargetUserProfiles();
				if (!targets.isEmpty())
					return "FAIL:unexpected targets with no runtime service: " + targets;
				UserHandle other = UserHandle.getUserHandleForUid(42 * 100000);
				try {
					cpa.startMainActivity(new ComponentName(a, ProbeActivity.class), other);
					return "FAIL:start in a profile that is not a target was not refused";
				} catch (SecurityException expected) {
					return "no targets; start in another profile refused";
				}
			}
		});
	}
}
