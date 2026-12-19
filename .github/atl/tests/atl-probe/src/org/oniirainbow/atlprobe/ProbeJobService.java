// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.app.job.JobParameters;
import android.app.job.JobService;
import java.util.concurrent.CountDownLatch;

/** Counts down when a scheduled job runs, for the job_runs and job_cancel checks. */
public class ProbeJobService extends JobService {
	@Override
	public boolean onStartJob(JobParameters params) {
		CountDownLatch l = ProbeActivity.jobRan;
		if (l != null)
			l.countDown();
		return false;
	}

	@Override
	public boolean onStopJob(JobParameters params) {
		return false;
	}
}
