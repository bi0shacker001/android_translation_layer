package android.app;

import android.media.AudioAttributes;
import android.net.Uri;

/** Keeps what the app set, so getNotificationChannel returns the channel it created. */
public class NotificationChannel {
	private final String id;
	private CharSequence name;
	private int importance;
	private String description;
	private String group;
	private boolean showBadge = true;
	private boolean lights;
	private int lightColor;
	private boolean vibration;
	private long[] vibrationPattern;
	private Uri sound;
	private AudioAttributes audioAttributes;
	private int lockscreenVisibility;
	private boolean bypassDnd;
	private boolean allowBubbles;

	public NotificationChannel(String id, CharSequence name, int importance) {
		this.id = id;
		this.name = name;
		this.importance = importance;
	}

	public String getId() { return id; }
	public CharSequence getName() { return name; }
	public void setName(CharSequence name) { this.name = name; }
	public int getImportance() { return importance; }
	public void setImportance(int importance) { this.importance = importance; }
	public String getDescription() { return description; }
	public void setDescription(String description) { this.description = description; }
	public String getGroup() { return group; }
	public void setGroup(String grp) { this.group = grp; }
	public boolean canShowBadge() { return showBadge; }
	public void setShowBadge(boolean a) { this.showBadge = a; }
	public int getLockscreenVisibility() { return lockscreenVisibility; }
	public void setLockscreenVisibility(int a) { this.lockscreenVisibility = a; }
	public void enableLights(boolean en) { this.lights = en; }
	public boolean shouldShowLights() { return lights; }
	public void setLightColor(int color) { this.lightColor = color; }
	public int getLightColor() { return lightColor; }
	public void setVibrationPattern(long[] pattern) { this.vibrationPattern = pattern; }
	public long[] getVibrationPattern() { return vibrationPattern; }
	public void enableVibration(boolean en) { this.vibration = en; }
	public boolean shouldVibrate() { return vibration; }
	public void setSound(Uri uri, AudioAttributes attrs) { this.sound = uri; this.audioAttributes = attrs; }
	public Uri getSound() { return sound; }
	public AudioAttributes getAudioAttributes() { return audioAttributes; }
	public void setBypassDnd(boolean bypassDnd) { this.bypassDnd = bypassDnd; }
	public boolean canBypassDnd() { return bypassDnd; }
	// Application preference only; this does not create a desktop bubble.
	public void setAllowBubbles(boolean allowBubbles) { this.allowBubbles = allowBubbles; }
	public boolean canBubble() { return allowBubbles; }
}
