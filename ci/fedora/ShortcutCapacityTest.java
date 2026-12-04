// SPDX-License-Identifier: GPL-3.0-only
import android.content.pm.ShortcutManager;

public final class ShortcutCapacityTest {
	public static void main(String[] args) {
		ShortcutManager manager = new ShortcutManager();
		if (manager.getMaxShortcutCountPerActivity() != 0
				|| !manager.getDynamicShortcuts().isEmpty()) {
			throw new AssertionError("ATL must report no launcher shortcut capacity");
		}
		System.out.println("ShortcutManager launcher capacity passed");
	}
}
