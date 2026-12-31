package android.app.job;

import android.app.Service;
import android.os.Handler;
import android.os.Looper;
import android.util.Slog;

public abstract class JobService extends Service {
	private static final String TAG = "JobService";

	public abstract boolean onStartJob(JobParameters params);

	public abstract boolean onStopJob(JobParameters params);

	public void jobFinished(JobParameters params, boolean needsReschedule) {
		Slog.i(TAG, "jobFinished(" + params + ", " + needsReschedule + ") called");
		JobInfo job = params.jobInfo;
		synchronized (JobScheduler.pendingJobs) {
			if (JobScheduler.pendingJobs.get(job.getId()) != job || !job.running)
				return;
			job.running = false;
			if (!needsReschedule && job.periodicMillis == 0) {
				JobScheduler.pendingJobs.remove(job.getId());
				return;
			}
			if (job.waiting != null) {
				java.util.ArrayDeque<JobWorkItem> retry = new java.util.ArrayDeque<>(job.inFlight);
				retry.addAll(job.waiting);
				job.waiting = retry;
				job.inFlight.clear();
			}
		}
		new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
			@Override
			public void run() {
				synchronized (JobScheduler.pendingJobs) {
					if (JobScheduler.pendingJobs.get(job.getId()) != job)
						return;
					job.running = true;
				}
				if (!onStartJob(params))
					jobFinished(params, false);
			}
		}, needsReschedule ? job.initialBackoffMillis : job.periodicMillis);
	}
}
