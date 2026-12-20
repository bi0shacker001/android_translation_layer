package android.content;

import android.os.Bundle;

public class RestrictionsManager {
	public static final String ACTION_PERMISSION_RESPONSE_RECEIVED = "android.content.action.PERMISSION_RESPONSE_RECEIVED";
	public static final String ACTION_REQUEST_LOCAL_APPROVAL = "android.content.action.REQUEST_LOCAL_APPROVAL";
	public static final String ACTION_REQUEST_PERMISSION = "android.content.action.REQUEST_PERMISSION";

	// there is no device policy controller on this system, so no restrictions are ever set
	public Bundle getApplicationRestrictions() {
		return new Bundle();
	}

	public boolean hasRestrictionsProvider() {
		return false;
	}
}
