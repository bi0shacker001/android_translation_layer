package android.preference;

import android.app.Fragment;

/**
 * Stub, like PreferenceActivity: apps that use it start, their preference screens stay empty
 * until a real preference framework exists.
 */
public class PreferenceFragment extends Fragment {

	public interface OnPreferenceStartFragmentCallback {
		boolean onPreferenceStartFragment(PreferenceFragment caller, Preference pref);
	}

	public void addPreferencesFromResource(int resource) {}

	public Preference findPreference(CharSequence key) {
		return new ListPreference();
	}
}
