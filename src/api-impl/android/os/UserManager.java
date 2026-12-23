package android.os;

import android.atl.ATLProfile;
import java.util.ArrayList;
import java.util.List;

/**
 * Users and profiles as an app sees them under ATL: each Android profile (doc/Profiles.md)
 * is one user. The app sees its own profile, plus the profiles it may start itself in under
 * the rules (none until the runtime service can answer that, see ATLProfile.startableProfiles).
 */
public class UserManager {
	public static final String DISALLOW_MODIFY_ACCOUNTS = "no_modify_accounts";
	public static final String DISALLOW_CONFIG_WIFI = "no_config_wifi";
	public static final String DISALLOW_INSTALL_APPS = "no_install_apps";
	public static final String DISALLOW_UNINSTALL_APPS = "no_uninstall_apps";
	public static final String DISALLOW_SHARE_LOCATION = "no_share_location";
	public static final String DISALLOW_DEBUGGING_FEATURES = "no_debugging_features";
	public static final String DISALLOW_CROSS_PROFILE_COPY_PASTE = "no_cross_profile_copy_paste";

	public boolean isUserUnlocked() {
		return true;
	}

	public boolean isUserUnlocked(UserHandle user) {
		return true;
	}

	public static boolean supportsMultipleUsers() {
		return false;
	}

	public long getSerialNumberForUser(UserHandle user) {
		return user.getIdentifier();
	}

	public UserHandle getUserForSerialNumber(long serialNumber) {
		for (UserHandle user : getUserProfiles())
			if (user.getIdentifier() == serialNumber)
				return user;
		return null;
	}

	/** The app's own profile first, then the profiles it may start itself in. */
	public List<UserHandle> getUserProfiles() {
		List<UserHandle> result = new ArrayList<UserHandle>();
		result.add(Process.myUserHandle());
		for (UserHandle other : ATLProfile.startableProfiles())
			if (!result.contains(other))
				result.add(other);
		return result;
	}

	public List<UserHandle> getAllProfiles() {
		return getUserProfiles();
	}

	public int getUserCount() {
		return getUserProfiles().size();
	}

	public String getUserName() {
		return ATLProfile.name();
	}

	public int getUserHandle() {
		return UserHandle.myUserId();
	}

	public boolean isSystemUser() {
		return ATLProfile.isPersonal();
	}

	public boolean isAdminUser() {
		return ATLProfile.isPersonal();
	}

	/** True in a work profile (doc/Profiles.md). */
	public boolean isManagedProfile() {
		return "work".equals(ATLProfile.kind());
	}

	public boolean isManagedProfile(int userId) {
		return userId == UserHandle.myUserId() && isManagedProfile();
	}

	/** API 30: true in any profile other than personal. */
	public boolean isProfile() {
		return !ATLProfile.isPersonal();
	}

	public boolean isGuestUser() {
		return false;
	}

	public boolean isDemoUser() {
		return false;
	}

	public boolean isUserAGoat() {
		return false;
	}

	public boolean isUserRunning(UserHandle user) {
		return user != null && user.getIdentifier() == UserHandle.myUserId();
	}

	public boolean isUserRunningOrStopping(UserHandle user) {
		return isUserRunning(user);
	}

	/** A paused work profile never runs apps, so the running app's profile is never in quiet mode. */
	public boolean isQuietModeEnabled(UserHandle user) {
		return false;
	}

	public boolean requestQuietModeEnabled(boolean enableQuietMode, UserHandle user) {
		return false;
	}

	public boolean hasUserRestriction(String restrictionKey) {
		return false;
	}

	public Bundle getUserRestrictions() {
		return new Bundle();
	}

	public Bundle getUserRestrictions(UserHandle user) {
		return new Bundle();
	}

	public Bundle getApplicationRestrictions(String packageName) {
		return new Bundle();
	}
}
