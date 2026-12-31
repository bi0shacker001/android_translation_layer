package android.app.job;

import android.content.Intent;

public final class JobWorkItem {
	private final Intent intent;
	int deliveries;

	public JobWorkItem(Intent intent) {
		this.intent = intent;
	}

	public Intent getIntent() {
		return intent;
	}

	public int getDeliveryCount() {
		return deliveries;
	}
}
