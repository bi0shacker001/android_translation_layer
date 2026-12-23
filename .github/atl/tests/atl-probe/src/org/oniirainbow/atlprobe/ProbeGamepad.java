// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.content.Context;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

/**
 * Game controller checks (tracker #1019, P7).
 *
 * gamepad_api runs everywhere: the InputManager and InputDevice calls games make
 * at start-up must work and must not list phantom pads.
 * gamepad_device needs a pad. The harness sets ATL_PROBE_GAMEPAD=1 when it has
 * created a uinput virtual pad; without one the check is skipped.
 */
final class ProbeGamepad {
	private ProbeGamepad() {}

	static void run(final ProbeActivity a) {
		a.check("gamepad_api", new ProbeActivity.Check() {
			public String run() {
				InputManager im = (InputManager)a.getSystemService(Context.INPUT_SERVICE);
				if (im == null)
					return "FAIL:getSystemService(INPUT_SERVICE) returned null";
				InputManager.InputDeviceListener l = new InputManager.InputDeviceListener() {
					public void onInputDeviceAdded(int id) {}
					public void onInputDeviceChanged(int id) {}
					public void onInputDeviceRemoved(int id) {}
				};
				im.registerInputDeviceListener(l, new Handler(Looper.getMainLooper()));
				int[] ids = im.getInputDeviceIds();
				if (ids == null)
					return "FAIL:getInputDeviceIds returned null";
				int pads = 0;
				for (int id : ids) {
					InputDevice d = im.getInputDevice(id);
					if (d == null)
						return "FAIL:getInputDevice(" + id + ") returned null";
					if (isGamepad(d)) {
						pads++;
						if (d.getMotionRange(MotionEvent.AXIS_X, InputDevice.SOURCE_JOYSTICK) == null)
							return "FAIL:gamepad " + id + " has no AXIS_X range";
						if (!d.hasKeys(KeyEvent.KEYCODE_BUTTON_A)[0])
							return "FAIL:gamepad " + id + " has no BUTTON_A";
					}
				}
				im.unregisterInputDeviceListener(l);
				return ids.length + " input devices, " + pads + " gamepads";
			}
		});

		a.check("gamepad_device", new ProbeActivity.Check() {
			public String run() {
				if (!"1".equals(System.getenv("ATL_PROBE_GAMEPAD")))
					return "SKIP:no virtual pad in this run";
				InputManager im = (InputManager)a.getSystemService(Context.INPUT_SERVICE);
				long deadline = System.currentTimeMillis() + 5000;
				while (System.currentTimeMillis() < deadline) {
					for (int id : im.getInputDeviceIds()) {
						InputDevice d = im.getInputDevice(id);
						if (d != null && isGamepad(d))
							return "found " + d.getName() + " as device " + id + " controller " + d.getControllerNumber();
					}
					try {
						Thread.sleep(200);
					} catch (InterruptedException e) {
						break;
					}
				}
				return "FAIL:no gamepad listed within 5 s";
			}
		});
	}

	static boolean isGamepad(InputDevice d) {
		int s = d.getSources();
		return (s & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
		    && (s & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
	}
}
