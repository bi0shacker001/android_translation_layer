// SPDX-License-Identifier: GPL-3.0-only
package android.hardware.camera2.impl;

import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.Executor;

/** Runs camera callbacks on the Handler or Executor the app gave, as Android does. */
public final class ATLDispatcher {
	private final Handler handler;
	private final Executor executor;

	private ATLDispatcher(Handler handler, Executor executor) {
		this.handler = handler;
		this.executor = executor;
	}

	/** A null handler means the calling thread's looper, or the main looper when it has none. */
	public static ATLDispatcher of(Handler handler) {
		if (handler == null) {
			Looper looper = Looper.myLooper();
			handler = new Handler(looper != null ? looper : Looper.getMainLooper());
		}
		return new ATLDispatcher(handler, null);
	}

	public static ATLDispatcher of(Executor executor) {
		if (executor == null)
			throw new IllegalArgumentException("executor must not be null");
		return new ATLDispatcher(null, executor);
	}

	public void post(Runnable r) {
		if (executor != null)
			executor.execute(r);
		else
			handler.post(r);
	}
}
