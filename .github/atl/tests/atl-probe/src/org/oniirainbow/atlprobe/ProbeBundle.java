// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStreamReader;

/**
 * Checks for app bundles (tracker #1019, P15). CI installs the probe a second time as
 * org.oniirainbow.atlprobe.bundle from an XAPK with a configuration split that carries an
 * asset, a split for another CPU that must be left out, and an OBB file.
 */
final class ProbeBundle {
	private ProbeBundle() {}

	static void run(final ProbeActivity a) {
		final boolean bundle = a.getPackageName().endsWith(".bundle");
		a.check("bundle_split_asset", new ProbeActivity.Check() {
			public String run() throws Throwable {
				if (!bundle)
					return "SKIP:not installed from the test bundle";
				BufferedReader in = new BufferedReader(new InputStreamReader(a.getAssets().open("atl_split_probe.txt"), "UTF-8"));
				try {
					String line = in.readLine();
					return "split-ok".equals(line) ? "asset from config.en split read" : "FAIL:asset says " + line;
				} finally {
					in.close();
				}
			}
		});
		a.check("bundle_obb", new ProbeActivity.Check() {
			public String run() throws Throwable {
				if (!bundle)
					return "SKIP:not installed from the test bundle";
				File dir = a.getObbDir();
				File obb = new File(dir, "main.1." + a.getPackageName() + ".obb");
				if (!obb.isFile())
					return "FAIL:no " + obb;
				BufferedReader in = new BufferedReader(new FileReader(obb));
				try {
					String line = in.readLine();
					return "obb-ok".equals(line) ? obb.getName() + " in " + dir : "FAIL:OBB says " + line;
				} finally {
					in.close();
				}
			}
		});
	}
}
