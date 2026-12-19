package android.app.job;

import android.atl.ATLLoadedApp;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Slog;
import java.util.*;

public class JobScheduler {
	private static final String TAG = "JobScheduler";

	static Map<Integer, JobInfo> pendingJobs = new HashMap<>();
	private static IdentityHashMap<Class<? extends JobService>, JobService> runningServices = new IdentityHashMap<>();

	private final Context context;

	public JobScheduler(Context context) {
		this.context = context;
	}

	/**
	 * Retrieve all jobs that have been scheduled by the calling application.
	 *
	 * @return a list of all of the app's scheduled jobs.  This includes jobs that are
	 *     currently started as well as those that are still waiting to run.
	 */
	public List<JobInfo> getAllPendingJobs() {
		return new ArrayList<>(pendingJobs.values());
	};

	public int enqueue(JobInfo job, JobWorkItem work) {
		return 1; //RESULT_SUCCESS
	}

	public int schedule(final JobInfo job) {
		Slog.i(TAG, "JobScheduler.schedule() called with job: " + job);
		// As on Android, scheduling an id again replaces the earlier job.
		JobInfo old = pendingJobs.put(job.getId(), job);
		if (old != null && old.running)
			stop(old);
		new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
			@Override
			public void run() {
				if (pendingJobs.get(job.getId()) != job)
					return; // cancelled or replaced before it was due
				try {
					JobService service = serviceFor(job);
					job.running = true;
					boolean result = service.onStartJob(new JobParameters(job));
					Slog.i(TAG, "onStartJob() returned " + result);
					if (!result && job.periodicMillis == 0 && pendingJobs.get(job.getId()) == job) {
						job.running = false;
						pendingJobs.remove(job.getId());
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
						service.onStopJob(new JobParameters(job));
						job.running = false;
					}
				} catch (ReflectiveOperationException e) {
					e.printStackTrace();
				}
			}
		});
	}

	public void cancelAll() {
		for (JobInfo job : new ArrayList<>(pendingJobs.values()))
			cancel(job.getId());
	}

	public void cancel(int id) {
		JobInfo job = pendingJobs.remove(id);
		if (job != null && job.running)
			stop(job);
	}
}
