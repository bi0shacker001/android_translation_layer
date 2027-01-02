package android.app.job;

import android.atl.ATLLoadedApp;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Slog;
import java.util.*;

public class JobScheduler {
	private static final String TAG = "JobScheduler";

	private static final Map<ATLLoadedApp, Map<String, Map<Integer, JobInfo>>> jobsByApp = new IdentityHashMap<>();
	private static IdentityHashMap<Class<? extends JobService>, JobService> runningServices = new IdentityHashMap<>();

	private final Context context;
	private final String namespace;

	public JobScheduler(Context context) {
		this(context, null);
	}

	private JobScheduler(Context context, String namespace) {
		this.context = context;
		this.namespace = namespace;
	}

	// API 34 namespace contract from AOSP android-15.0.0_r1,
	// apex/jobscheduler/framework/java/android/app/job/JobScheduler.java.
	public JobScheduler forNamespace(String namespace) {
		String trimmed = Objects.requireNonNull(namespace).trim();
		if (trimmed.isEmpty())
			throw new IllegalArgumentException("Namespace must not be empty");
		return new JobScheduler(context, trimmed);
	}

	public String getNamespace() {
		return namespace;
	}

	private Map<String, Map<Integer, JobInfo>> namespaces() {
		ATLLoadedApp app = context.get_atl_loaded_app();
		synchronized (jobsByApp) {
			Map<String, Map<Integer, JobInfo>> all = jobsByApp.get(app);
			if (all == null) {
				all = new HashMap<>();
				jobsByApp.put(app, all);
			}
			return all;
		}
	}

	private Map<Integer, JobInfo> pendingJobs() {
		Map<String, Map<Integer, JobInfo>> all = namespaces();
		synchronized (all) {
			Map<Integer, JobInfo> jobs = all.get(namespace);
			if (jobs == null) {
				jobs = Collections.synchronizedMap(new HashMap<Integer, JobInfo>());
				all.put(namespace, jobs);
			}
			return jobs;
		}
	}

	public JobInfo getPendingJob(int id) {
		return pendingJobs().get(id);
	}

	boolean isCurrent(JobInfo job) {
		return pendingJobs().get(job.getId()) == job;
	}

	void complete(JobInfo job) {
		Map<Integer, JobInfo> jobs = pendingJobs();
		synchronized (jobs) {
			if (jobs.get(job.getId()) == job)
				jobs.remove(job.getId());
		}
	}

	public Map<String, List<JobInfo>> getPendingJobsInAllNamespaces() {
		Map<String, List<JobInfo>> results = new HashMap<>();
		Map<String, Map<Integer, JobInfo>> all = namespaces();
		synchronized (all) {
			for (String name : all.keySet()) {
				List<JobInfo> jobs = new JobScheduler(context, name).getAllPendingJobs();
				if (!jobs.isEmpty())
					results.put(name, jobs);
			}
		}
		return results;
	}

	public void cancelInAllNamespaces() {
		for (String name : getPendingJobsInAllNamespaces().keySet())
			new JobScheduler(context, name).cancelAll();
	}

	/**
	 * Retrieve all jobs that have been scheduled by the calling application.
	 *
	 * @return a list of all of the app's scheduled jobs.  This includes jobs that are
	 *     currently started as well as those that are still waiting to run.
	 */
	public List<JobInfo> getAllPendingJobs() {
		Map<Integer, JobInfo> jobs = pendingJobs();
		synchronized (jobs) {
			return new ArrayList<>(jobs.values());
		}
	};

	public int enqueue(JobInfo job, JobWorkItem work) {
		return 1; //RESULT_SUCCESS
	}

	public int schedule(JobInfo info) {
		final JobInfo job = new JobInfo(Objects.requireNonNull(info));
		Slog.i(TAG, "JobScheduler.schedule() called with job: " + job);
		// As on Android, scheduling an id again replaces the earlier job.
		JobInfo old = pendingJobs().put(job.getId(), job);
		if (old != null && old.running)
			stop(old);
		new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
			@Override
			public void run() {
				if (pendingJobs().get(job.getId()) != job)
					return; // cancelled or replaced before it was due
				try {
					JobService service = serviceFor(job);
					job.running = true;
					boolean result = service.onStartJob(new JobParameters(job, JobScheduler.this));
					Slog.i(TAG, "onStartJob() returned " + result);
					if (!result && job.periodicMillis == 0 && pendingJobs().get(job.getId()) == job) {
						job.running = false;
						complete(job);
					}
				} catch (ReflectiveOperationException e) {
					e.printStackTrace();
				}
			}
		}, job.minLatencyMillis);
		return 1; //RESULT_SUCCESS
	}

	private JobService serviceFor(JobInfo job) throws ReflectiveOperationException {
		Class<? extends JobService> cls = context.get_atl_loaded_app()
		                                      .loadClass(job.getService().getClassName())
		                                      .asSubclass(JobService.class);
		JobService service = runningServices.get(cls);
		if (service == null) {
			service = cls.getConstructor().newInstance();
			ATLLoadedApp atlLoadedApp = context.get_atl_loaded_app();
			service.attachBaseContext(atlLoadedApp.createContext(null, null,
			                                                     atlLoadedApp.pkg.applicationInfo.theme));
			service.onCreate();
			runningServices.put(cls, service);
		}
		return service;
	}

	private void stop(final JobInfo job) {
		new Handler(Looper.getMainLooper()).post(new Runnable() {
			@Override
			public void run() {
				try {
					Class<?> cls = context.get_atl_loaded_app().loadClass(job.getService().getClassName());
					JobService service = runningServices.get(cls);
					if (service != null && job.running) {
						service.onStopJob(new JobParameters(job, JobScheduler.this));
						job.running = false;
					}
				} catch (ReflectiveOperationException e) {
					e.printStackTrace();
				}
			}
		});
	}

	public void cancelAll() {
		for (JobInfo job : getAllPendingJobs())
			cancel(job.getId());
	}

	public void cancel(int id) {
		JobInfo job = pendingJobs().remove(id);
		if (job != null && job.running)
			stop(job);
	}
}
