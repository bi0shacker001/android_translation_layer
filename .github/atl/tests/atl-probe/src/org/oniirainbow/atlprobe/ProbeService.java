// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import java.util.concurrent.CountDownLatch;

/** In-process service for the service_start and service_bind checks. */
public class ProbeService extends Service {
	@Override
	public int onStartCommand(Intent intent, int flags, int startId) {
		CountDownLatch l = ProbeActivity.serviceStarted;
		if (l != null)
			l.countDown();
		return START_NOT_STICKY;
	}

	@Override
	public IBinder onBind(Intent intent) {
		return new Binder();
	}
}
