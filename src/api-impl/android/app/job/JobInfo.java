package android.app.job;

import android.content.ComponentName;
import android.net.Uri;
import android.os.PersistableBundle;

public class JobInfo {

	private ComponentName service;
	long initialBackoffMillis;
	int backoffPolicy;
	private PersistableBundle extras;
	long periodicMillis;
	long flexMillis;
	private int id;
	boolean running;
	long minLatencyMillis;

	public JobInfo() {}

	// Each scheduled occurrence owns its own running state, even when an
	// application reuses one JobInfo object in multiple namespaces.
	JobInfo(JobInfo source) {
		service = source.service;
		initialBackoffMillis = source.initialBackoffMillis;
		backoffPolicy = source.backoffPolicy;
		extras = source.extras;
		periodicMillis = source.periodicMillis;
		flexMillis = source.flexMillis;
		id = source.id;
		minLatencyMillis = source.minLatencyMillis;
	}

	public ComponentName getService() {
		return service;
	}

	public PersistableBundle getExtras() {
		return extras;
	}

	public int getId() {
		return id;
	}

	// Android JobInfo's public minimum interval and flex contract.
	public static long getMinPeriodMillis() {
		return 15 * 60 * 1000L;
	}

	public static long getMinFlexMillis() {
		return 5 * 60 * 1000L;
	}

	public boolean isPeriodic() {
		return periodicMillis != 0;
	}

	public long getIntervalMillis() {
		return periodicMillis;
	}

	public long getFlexMillis() {
		return flexMillis;
	}

	public String toString() {
		return "JobInfo{"
		     + "jobService=" + service
		     + ", initialBackoffMillis=" + initialBackoffMillis
		     + ", backoffPolicy=" + backoffPolicy
		     + ", extras=" + extras
		     + ", periodicMillis=" + periodicMillis
		     + ", id=" + id
		     + '}';
	}

	public static final class Builder {

		private JobInfo jobInfo;

		public Builder(int jobId, ComponentName jobService) {
			jobInfo = new JobInfo();
			jobInfo.id = jobId;
			jobInfo.service = jobService;
		}

		public Builder setBackoffCriteria(long initialBackoffMillis, int backoffPolicy) {
			jobInfo.initialBackoffMillis = initialBackoffMillis;
			jobInfo.backoffPolicy = backoffPolicy;
			return this;
		}

		public Builder setExtras(PersistableBundle extras) {
			jobInfo.extras = extras;
			return this;
		}

		public Builder setMinimumLatency(long minLatencyMillis) {
			jobInfo.minLatencyMillis = minLatencyMillis;
			return this;
		}

		public Builder setOverrideDeadline(long a) {
			return this;
		}

		public Builder setPeriodic(long intervalMillis) {
			return setPeriodic(intervalMillis, intervalMillis);
		}

		public Builder setPeriodic(long intervalMillis, long flexMillis) {
			long interval = Math.max(getMinPeriodMillis(), intervalMillis);
			long minimumFlex = Math.max(getMinFlexMillis(), interval / 20);
			jobInfo.periodicMillis = interval;
			jobInfo.flexMillis = Math.max(minimumFlex, flexMillis);
			return this;
		}

		public Builder setPersisted(boolean persisted) {
			return this;
		}

		public Builder setRequiredNetworkType(int networkType) {
			return this;
		}

		public Builder setRequiresCharging(boolean requires_charging) {
			return this;
		}

		public Builder setRequiresDeviceIdle(boolean requires_device_idle) {
			return this;
		}

		public Builder setRequiresBatteryNotLow(boolean requires_battery_not_low) {
			return this;
		}

		public Builder setRequiresStorageNotLow(boolean requires_storage_not_low) {
			return this;
		}

		public Builder addTriggerContentUri(TriggerContentUri triggerContentUri) {
			return this;
		}

		public JobInfo build() {
			return jobInfo;
		}
	}

	public static class TriggerContentUri {
		public TriggerContentUri(Uri uri, int flags) {}
	}
}
