// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.app.job.JobParameters;
import android.app.job.JobWorkItem;
import android.app.job.JobService;
import java.util.concurrent.CountDownLatch;

/** Counts down when a scheduled job runs, for the job_runs and job_cancel checks. */
public class ProbeJobService extends JobService {
	static volatile String queueResult;

	private String drain(JobParameters params) {
		JobWorkItem first = params.dequeueWork();
		JobWorkItem second = params.dequeueWork();
		if (first == null || second == null || !"first".equals(first.getIntent().getAction())
		    || !"second".equals(second.getIntent().getAction()) || first.getDeliveryCount() != 1)
			return "FAIL:queue lost or reordered work";
		params.completeWork(second);
		try {
			params.completeWork(second);
			return "FAIL:duplicate completion accepted";
		} catch (IllegalArgumentException expected) {
			// Still have one active item.
		}
		params.completeWork(first);
		return params.dequeueWork() == null ? "delivered and completed both items" : "FAIL:extra work";
	}

	@Override
	public boolean onStartJob(JobParameters params) {
		if (params.getJobId() == 13)
			queueResult = drain(params);
		CountDownLatch l = ProbeActivity.jobRan;
		if (l != null)
			l.countDown();
		return params.getJobId() == 13;
	}

	@Override
	public boolean onStopJob(JobParameters params) {
		return false;
	}
}
