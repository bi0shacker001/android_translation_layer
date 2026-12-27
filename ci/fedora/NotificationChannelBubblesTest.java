// SPDX-License-Identifier: GPL-3.0-only
import android.app.NotificationChannel;

public final class NotificationChannelBubblesTest {
	public static void main(String[] args) {
		NotificationChannel channel = new NotificationChannel("vlc-test", "Test", 2);
		NotificationChannel other = new NotificationChannel("other", "Other", 2);

		check("vlc-test".equals(channel.getId()), "existing channel identity lost");
		check(channel.getImportance() == 2 && "Test".contentEquals(channel.getName()), "existing channel values lost");
		channel.setDescription("description");
		check("description".equals(channel.getDescription()), "existing channel description lost");
		check(!channel.canBubble(), "new channel unexpectedly allows bubbles");
		channel.setAllowBubbles(true);
		check(channel.canBubble(), "enabled preference was lost");
		check(!other.canBubble(), "preference leaked to another channel");
		channel.setAllowBubbles(false);
		check("vlc-test".equals(channel.getId()), "existing channel identity lost");
		check(channel.getImportance() == 2 && "Test".contentEquals(channel.getName()), "existing channel values lost");
		channel.setDescription("description");
		check("description".equals(channel.getDescription()), "existing channel description lost");
		check(!channel.canBubble(), "preference did not clear");
		System.out.println("NotificationChannel bubble preference passed");
	}

	private static void check(boolean passed, String message) {
		if (!passed) {
			throw new AssertionError(message);
		}
	}
}
