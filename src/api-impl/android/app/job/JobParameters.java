package android.app.job;

import android.net.Uri;
import android.os.Parcelable;
import android.os.PersistableBundle;

public class JobParameters implements Parcelable {

	public static final Creator<JobParameters> CREATOR = null;

	JobInfo jobInfo;

	JobParameters(JobInfo jobInfo) {
		this.jobInfo = jobInfo;
	}

	public int getJobId() {
		return jobInfo.getId();
	}

	public JobWorkItem dequeueWork() {
		synchronized (JobScheduler.pendingJobs) {
			if (JobScheduler.pendingJobs.get(getJobId()) != jobInfo || !jobInfo.running || jobInfo.waiting == null)
				return null;
			JobWorkItem item = jobInfo.waiting.pollFirst();
			if (item != null) {
				item.deliveries++;
				jobInfo.inFlight.add(item);
			} else if (jobInfo.inFlight.isEmpty()) {
				jobInfo.running = false;
				JobScheduler.pendingJobs.remove(getJobId());
			}
			return item;
		}
	}

	public void completeWork(JobWorkItem item) {
		synchronized (JobScheduler.pendingJobs) {
			if (JobScheduler.pendingJobs.get(getJobId()) != jobInfo || !jobInfo.inFlight.remove(item))
				throw new IllegalArgumentException("Work is not active for this job");
		}
	}

	public PersistableBundle getExtras() {
		return jobInfo.getExtras();
	}

	public Uri[] getTriggeredContentUris() {
		return new Uri[0];
	}

	public String[] getTriggeredContentAuthorities() {
		return new String[0];
	}
}
