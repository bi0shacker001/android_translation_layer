package android.hardware.input;

import android.app.Activity;
import android.atl.annotation.Export;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;

public class InputManager {
	public static interface InputDeviceListener {
		abstract void onInputDeviceAdded(int deviceId);
		abstract void onInputDeviceChanged(int deviceId);
		abstract void onInputDeviceRemoved(int deviceId);
	}

	private static final class ListenerEntry {
		final InputDeviceListener listener;
		final Handler handler;

		ListenerEntry(InputDeviceListener listener, Handler handler) {
			this.listener = listener;
			this.handler = handler;
		}
	}

	/* getSystemService(INPUT_SERVICE) returns a new InputManager each time, so listeners are kept per process */
	private static final ArrayList<ListenerEntry> listeners = new ArrayList<ListenerEntry>();

	public void registerInputDeviceListener(InputManager.InputDeviceListener listener, Handler handler) {
		if (listener == null)
			throw new IllegalArgumentException("listener must not be null");
		synchronized (listeners) {
			for (ListenerEntry e : listeners)
				if (e.listener == listener)
					return;
			listeners.add(new ListenerEntry(listener, handler != null ? handler : new Handler(Looper.getMainLooper())));
		}
		InputDevice.getDeviceIds(); // makes sure the gamepad monitor runs
	}

	public void unregisterInputDeviceListener(InputManager.InputDeviceListener listener) {
		synchronized (listeners) {
			for (int i = 0; i < listeners.size(); i++)
				if (listeners.get(i).listener == listener) {
					listeners.remove(i);
					return;
				}
		}
	}

	public int[] getInputDeviceIds() {
		return InputDevice.getDeviceIds();
	}

	public InputDevice getInputDevice(int id) {
		return InputDevice.getDevice(id);
	}

	/* ---- game controllers (tracker #1019, P7); called from InputDevice and gamepad.c ---- */

	private static final int CHANGE_ADDED = 0;
	private static final int CHANGE_REMOVED = 1;

	private static void notifyListeners(final int change, final int deviceId) {
		ArrayList<ListenerEntry> copy;
		synchronized (listeners) {
			copy = new ArrayList<ListenerEntry>(listeners);
		}
		for (final ListenerEntry e : copy) {
			e.handler.post(new Runnable() {
				public void run() {
					if (change == CHANGE_ADDED)
						e.listener.onInputDeviceAdded(deviceId);
					else
						e.listener.onInputDeviceRemoved(deviceId);
				}
			});
		}
	}

	public static void atlNotifyDeviceAdded(int deviceId) {
		notifyListeners(CHANGE_ADDED, deviceId);
	}

	public static void atlNotifyDeviceRemoved(int deviceId) {
		synchronized (lastHat) {
			lastHat.remove(deviceId);
		}
		notifyListeners(CHANGE_REMOVED, deviceId);
	}

	private static Activity activityOf(View view) {
		Context c = view.getContext();
		while (c != null) {
			if (c instanceof Activity)
				return (Activity)c;
			if (!(c instanceof ContextWrapper))
				return null;
			Context base = ((ContextWrapper)c).getBaseContext();
			if (base == c)
				return null;
			c = base;
		}
		return null;
	}

	/* Activity.dispatchKeyEvent, onGenericMotionEvent etc. as the app overrides
	 * them. ATL's own Activity doesn't route these yet, so a method only counts
	 * when a class outside android.app declares it. */
	private static final HashMap<String, Method> overrides = new HashMap<String, Method>();
	private static final Method NONE;
	static {
		Method none = null;
		try {
			none = Object.class.getMethod("hashCode");
		} catch (NoSuchMethodException e) {
		}
		NONE = none;
	}

	private static Method appOverride(Activity activity, String name, Class<?> param) {
		Class<?> cls = activity.getClass();
		String key = cls.getName() + "#" + name;
		synchronized (overrides) {
			Method m = overrides.get(key);
			if (m == null) {
				m = NONE;
				try {
					Method found = param == null ? null : cls.getMethod(name, param);
					if (found == null) {
						// onKeyDown / onKeyUp take (int, KeyEvent)
						found = cls.getMethod(name, int.class, KeyEvent.class);
					}
					String declaring = found.getDeclaringClass().getName();
					if (!declaring.startsWith("android.app."))
						m = found;
				} catch (NoSuchMethodException e) {
				}
				overrides.put(key, m);
			}
			return m == NONE ? null : m;
		}
	}

	private static boolean invoke(Activity activity, Method m, Object... args) {
		if (m == null)
			return false;
		try {
			Object r = m.invoke(activity, args);
			return r instanceof Boolean && (Boolean)r;
		} catch (ReflectiveOperationException e) {
			Throwable cause = e.getCause() != null ? e.getCause() : e;
			if (cause instanceof RuntimeException)
				throw (RuntimeException)cause;
			if (cause instanceof Error)
				throw (Error)cause;
			throw new RuntimeException(cause);
		}
	}

	/* Android delivers gamepad input to the focused view of the focused window;
	 * the Activity sees it first through dispatch* and last through on*. */
	public static boolean atlDispatchKey(View focused, KeyEvent event) {
		Activity activity = activityOf(focused);
		if (activity != null && invoke(activity, appOverride(activity, "dispatchKeyEvent", KeyEvent.class), event))
			return true;
		for (View v = focused; v != null;) {
			if (v.dispatchKeyEvent(event))
				return true;
			ViewParent p = v.getParent();
			v = (p instanceof View) ? (View)p : null;
		}
		if (activity != null) {
			String name = event.getAction() == KeyEvent.ACTION_DOWN ? "onKeyDown" : "onKeyUp";
			return invoke(activity, appOverride(activity, name, null), event.getKeyCode(), event);
		}
		return false;
	}

	public static boolean atlDispatchGenericMotion(View focused, MotionEvent event) {
		Activity activity = activityOf(focused);
		if (activity != null && invoke(activity, appOverride(activity, "dispatchGenericMotionEvent", MotionEvent.class), event))
			return true;
		for (View v = focused; v != null;) {
			if (v.dispatchGenericMotionEvent(event))
				return true;
			ViewParent p = v.getParent();
			v = (p instanceof View) ? (View)p : null;
		}
		if (activity != null)
			return invoke(activity, appOverride(activity, "onGenericMotionEvent", MotionEvent.class), event);
		return false;
	}

	@Export
	static boolean atlGamepadKey(View focused, int deviceId, int action, int keyCode, int scanCode, long time) {
		KeyEvent event = new KeyEvent(time, time, action, keyCode, 0, 0, deviceId, scanCode, 0,
		                              InputDevice.SOURCE_GAMEPAD);
		return atlDispatchKey(focused, event);
	}

	/* last hat position per device, for the DPAD key fallback */
	private static final HashMap<Integer, int[]> lastHat = new HashMap<Integer, int[]>();

	@Export
	static boolean atlGamepadMotion(View focused, int deviceId, float[] axes, long time) {
		MotionEvent event = MotionEvent.atlObtainJoystick(time, deviceId, InputDevice.SOURCE_JOYSTICK, axes);
		boolean handled = atlDispatchGenericMotion(focused, event);

		int hatX = Math.round(axes[MotionEvent.AXIS_HAT_X]);
		int hatY = Math.round(axes[MotionEvent.AXIS_HAT_Y]);
		int[] last;
		synchronized (lastHat) {
			last = lastHat.get(deviceId);
			if (last == null)
				last = new int[2];
			lastHat.put(deviceId, new int[] {hatX, hatY});
		}
		/* As on Android, hat moves that the app did not take come back as DPAD keys */
		if (!handled) {
			hatKeys(focused, deviceId, time, last[0], hatX, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT);
			hatKeys(focused, deviceId, time, last[1], hatY, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN);
		}
		return handled;
	}

	private static void hatKeys(View focused, int deviceId, long time, int before, int after, int negative, int positive) {
		if (before == after)
			return;
		if (before != 0)
			atlDispatchKey(focused, new KeyEvent(time, time, KeyEvent.ACTION_UP, before < 0 ? negative : positive, 0, 0,
			                                     deviceId, 0, 0, InputDevice.SOURCE_DPAD));
		if (after != 0)
			atlDispatchKey(focused, new KeyEvent(time, time, KeyEvent.ACTION_DOWN, after < 0 ? negative : positive, 0, 0,
			                                     deviceId, 0, 0, InputDevice.SOURCE_DPAD));
	}
}
