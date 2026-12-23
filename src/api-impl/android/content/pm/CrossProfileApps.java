package android.content.pm;

import android.app.Activity;
import android.atl.ATLProfile;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.os.Process;
import android.os.UserHandle;
import android.util.JsonWriter;
import android.util.Slog;
import java.io.IOException;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;

/**
 * Starting this app in another Android profile (doc/Profiles.md). ATL never does that itself:
 * every start is an atl.intent.start request to the runtime service, which applies the rules
 * between profiles. Targets are the profiles the app may start itself in (UserManager).
 */
public class CrossProfileApps {
	private static final String TAG = "CrossProfileApps";

	public CrossProfileApps() {}

	/** The other profiles this app may start itself in; empty when there are none. */
	public List<UserHandle> getTargetUserProfiles() {
		List<UserHandle> result = new ArrayList<UserHandle>();
		UserHandle own = Process.myUserHandle();
		for (UserHandle other : ATLProfile.startableProfiles())
			if (!other.equals(own) && !result.contains(other))
				result.add(other);
		return result;
	}

	public void startMainActivity(ComponentName component, UserHandle targetUser) {
		Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(component);
		start(intent, targetUser);
	}

	public void startMainActivity(ComponentName component, UserHandle targetUser, Activity callingActivity, android.os.Bundle options) {
		startMainActivity(component, targetUser);
	}

	public void startActivity(Intent intent, UserHandle targetUser, Activity callingActivity) {
		start(intent, targetUser);
	}

	public void startActivity(Intent intent, UserHandle targetUser, Activity callingActivity, android.os.Bundle options) {
		start(intent, targetUser);
	}

	public void startActivity(ComponentName component, UserHandle targetUser) {
		start(new Intent().setComponent(component), targetUser);
	}

	public CharSequence getProfileSwitchingLabel(UserHandle user) {
		checkTarget(user);
		ATLProfile.Record r = ATLProfile.recordForUser(user.getIdentifier());
		return "Open in " + (r != null ? r.name : "other profile");
	}

	public Drawable getProfileSwitchingIconDrawable(UserHandle user) {
		checkTarget(user);
		return null;
	}

	/** Whether this app can reach other profiles at all: only when it has a target. */
	public boolean canInteractAcrossProfiles() {
		return !getTargetUserProfiles().isEmpty();
	}

	public boolean canRequestInteractAcrossProfiles() {
		return false;
	}

	public Intent createRequestInteractAcrossProfilesIntent() {
		throw new SecurityException("Cross-profile interaction is set by the rules between Android profiles, not by apps");
	}

	private void checkTarget(UserHandle user) {
		if (user == null || !getTargetUserProfiles().contains(user))
			throw new SecurityException("Not allowed to reach " + user + " from Android profile " + ATLProfile.id());
	}

	/** The intent as intent_json for the runtime service: action, component, categories, data. */
	static String intentJson(Intent intent) {
		StringWriter out = new StringWriter();
		try {
			JsonWriter w = new JsonWriter(out);
			w.beginObject();
			if (intent.getAction() != null)
				w.name("action").value(intent.getAction());
			if (intent.getComponent() != null)
				w.name("component").value(intent.getComponent().flattenToString());
			if (intent.getCategories() != null && !intent.getCategories().isEmpty()) {
				w.name("categories").beginArray();
				for (String c : intent.getCategories())
					w.value(c);
				w.endArray();
			}
			if (intent.getDataString() != null)
				w.name("data").value(intent.getDataString());
			w.endObject();
			w.close();
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
		return out.toString();
	}

	private void start(final Intent intent, UserHandle targetUser) {
		checkTarget(targetUser); // as on Android: a profile that is not a target is a SecurityException
		ComponentName component = intent.getComponent();
		final String pkg = component != null ? component.getPackageName() : null;
		if (pkg == null)
			throw new IllegalArgumentException("A cross-profile start needs a component in this app");
		ATLProfile.Record r = ATLProfile.recordForUser(targetUser.getIdentifier());
		if (r == null)
			throw new SecurityException("No Android profile for " + targetUser);
		final String profile = r.id;
		final String intentJson = intentJson(intent);
		// The request can wait on the person's answer; never hold the app's UI thread for it.
		new Thread(new Runnable() {
			public void run() {
				String decision = ATLProfile.request("atl.intent.start", profile, pkg, false, "intent_json", intentJson);
				if (!"allow".equals(decision))
					Slog.w(TAG, "start of " + pkg + " in Android profile " + profile + ": " + decision);
			}
		}, "atl-cross-profile").start();
	}
}
