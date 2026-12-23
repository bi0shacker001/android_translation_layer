// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Process;
import java.util.Arrays;

/**
 * Caller lookup and Google services stub checks (tracker #1019 piece P20a). microG's services
 * identify their in-process caller through getPackagesForUid(Binder.getCallingUid()).
 */
final class ProbeGmsCaller {
	private ProbeGmsCaller() {}

	static void run(final ProbeActivity a) {
		final PackageManager pm = a.getPackageManager();

		a.check("caller_packages_for_uid", new ProbeActivity.Check() {
			public String run() throws Throwable {
				String[] calling = pm.getPackagesForUid(Binder.getCallingUid());
				String[] mine = pm.getPackagesForUid(Process.myUid());
				String[] other = pm.getPackagesForUid(Binder.getCallingUid() + 4242);
				String own = a.getPackageName();
				String detail = "calling=" + Arrays.toString(calling) + " myUid=" + Arrays.toString(mine)
				                + " other=" + Arrays.toString(other);
				boolean ok = calling != null && calling.length == 1 && own.equals(calling[0])
				             && mine != null && mine.length == 1 && own.equals(mine[0]) && other == null;
				return ok ? detail : "FAIL:" + detail;
			}
		});

		a.check("caller_name_for_uid", new ProbeActivity.Check() {
			public String run() throws Throwable {
				String name = pm.getNameForUid(Binder.getCallingUid());
				return a.getPackageName().equals(name) ? name : "FAIL:" + name;
			}
		});

		a.check("gms_stub_meta_data", new ProbeActivity.Check() {
			public String run() throws Throwable {
				ApplicationInfo ai = pm.getApplicationInfo("com.google.android.gms", PackageManager.GET_META_DATA);
				int v = ai.metaData == null ? -1 : ai.metaData.getInt("com.google.android.gms.version", -1);
				String detail = "com.google.android.gms.version=" + v + " source=" + ai.sourceDir;
				return v > 0 ? detail : "FAIL:" + detail;
			}
		});
	}
}
