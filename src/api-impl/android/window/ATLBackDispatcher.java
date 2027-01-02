// SPDX-License-Identifier: GPL-3.0-only
package android.window;

import java.util.ArrayList;
import java.util.Objects;

/** ATL activity-local dispatcher for the committed native Back action. @hide */
public final class ATLBackDispatcher implements OnBackInvokedDispatcher {
	private static final class Entry {
		final int priority;
		final OnBackInvokedCallback callback;
		Entry(int priority, OnBackInvokedCallback callback) {
			this.priority = priority;
			this.callback = callback;
		}
	}

	private final ArrayList<Entry> callbacks = new ArrayList<>();
	private final Runnable changed;

	public ATLBackDispatcher(Runnable changed) {
		this.changed = changed;
	}

	@Override
	public void registerOnBackInvokedCallback(int priority, OnBackInvokedCallback callback) {
		Objects.requireNonNull(callback);
		if (priority < PRIORITY_DEFAULT)
			throw new IllegalArgumentException("Negative callback priority");
		synchronized (callbacks) {
			remove(callback);
			callbacks.add(new Entry(priority, callback));
		}
		changed.run();
	}

	@Override
	public void unregisterOnBackInvokedCallback(OnBackInvokedCallback callback) {
		Objects.requireNonNull(callback);
		synchronized (callbacks) {
			if (!remove(callback))
				return;
		}
		changed.run();
	}

	private boolean remove(OnBackInvokedCallback callback) {
		for (int i = 0; i < callbacks.size(); i++) {
			if (callbacks.get(i).callback == callback) {
				callbacks.remove(i);
				return true;
			}
		}
		return false;
	}

	public boolean hasCallbacks() {
		synchronized (callbacks) {
			return !callbacks.isEmpty();
		}
	}

	public boolean dispatch() {
		Entry top = null;
		synchronized (callbacks) {
			for (Entry entry : callbacks)
				if (top == null || entry.priority >= top.priority)
					top = entry;
		}
		if (top == null)
			return false;
		top.callback.onBackInvoked();
		return true;
	}
}
