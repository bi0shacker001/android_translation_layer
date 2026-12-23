package android.view;

import android.atl.annotation.Export;
import android.hardware.input.InputManager;
import android.os.Vibrator;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

public class InputDevice {

	public static final int SOURCE_CLASS_MASK = 0x000000ff;
	public static final int SOURCE_CLASS_NONE = 0x00000000;
	public static final int SOURCE_CLASS_BUTTON = 0x00000001;
	public static final int SOURCE_CLASS_POINTER = 0x00000002;
	public static final int SOURCE_CLASS_TRACKBALL = 0x00000004;
	public static final int SOURCE_CLASS_POSITION = 0x00000008;
	public static final int SOURCE_CLASS_JOYSTICK = 0x00000010;
	/* not an AOSP name, kept because existing code uses it; same value as SOURCE_GAMEPAD */
	public static final int SOURCE_CLASS_GAMEPAD = 0x00000400 | SOURCE_CLASS_BUTTON;
	public static final int SOURCE_UNKNOWN = 0x00000000;
	public static final int SOURCE_KEYBOARD = 0x00000100 | SOURCE_CLASS_BUTTON;
	public static final int SOURCE_DPAD = 0x00000200 | SOURCE_CLASS_BUTTON;
	public static final int SOURCE_GAMEPAD = 0x00000400 | SOURCE_CLASS_BUTTON;
	public static final int SOURCE_TOUCHSCREEN = 0x00001000 | SOURCE_CLASS_POINTER;
	public static final int SOURCE_MOUSE = 0x00002000 | SOURCE_CLASS_POINTER;
	public static final int SOURCE_STYLUS = 0x00004000 | SOURCE_CLASS_POINTER;
	public static final int SOURCE_TRACKBALL = 0x00010000 | SOURCE_CLASS_TRACKBALL;
	public static final int SOURCE_TOUCHPAD = 0x00100000 | SOURCE_CLASS_POSITION;
	public static final int SOURCE_JOYSTICK = 0x01000000 | SOURCE_CLASS_JOYSTICK;
	public static final int SOURCE_ANY = 0xffffff00;

	public static final int KEYBOARD_TYPE_NONE = 0;
	public static final int KEYBOARD_TYPE_NON_ALPHABETIC = 1;
	public static final int KEYBOARD_TYPE_ALPHABETIC = 2;

	/* Android key codes a standard gamepad has (KeyEvent.KEYCODE_*) */
	private static final int[] GAMEPAD_KEYS = {
		19, 20, 21, 22, // DPAD_UP, DOWN, LEFT, RIGHT
		96, 97, 99, 100, // BUTTON_A, B, X, Y
		102, 103, 104, 105, // BUTTON_L1, R1, L2, R2
		106, 107, 108, 109, 110 // BUTTON_THUMBL, THUMBR, START, SELECT, MODE
	};
	/* Android axes a standard gamepad reports (MotionEvent.AXIS_*) */
	private static final int[] STICK_AXES = {0, 1, 11, 14}; // X, Y, Z, RZ
	private static final int[] TRIGGER_AXES = {17, 18, 22, 23}; // LTRIGGER, RTRIGGER, GAS, BRAKE
	private static final int[] HAT_AXES = {15, 16}; // HAT_X, HAT_Y

	/* Game controllers found by libmanette (tracker #1019, P7), by device id */
	private static final TreeMap<Integer, InputDevice> gamepads = new TreeMap<Integer, InputDevice>();
	private static final InputDevice defaultDevice = new InputDevice();

	private final boolean gamepad;
	private final int id;
	private final String name;
	private final String descriptor;
	private final int vendorId;
	private final int productId;
	private final boolean hasRumble;
	private int controllerNumber;
	private final ArrayList<MotionRange> motionRanges = new ArrayList<MotionRange>();
	private Vibrator vibrator;

	private InputDevice() {
		this.gamepad = false;
		this.id = 0;
		this.name = "FIXME-name";
		this.descriptor = "FIXME-descriptor";
		this.vendorId = 0x420;
		this.productId = 0x69;
		this.hasRumble = false;
	}

	private InputDevice(int id, String name, String descriptor, int vendorId, int productId, boolean hasRumble) {
		this.gamepad = true;
		this.id = id;
		this.name = name;
		this.descriptor = descriptor;
		this.vendorId = vendorId;
		this.productId = productId;
		this.hasRumble = hasRumble;
		for (int axis : STICK_AXES)
			motionRanges.add(new MotionRange(axis, SOURCE_JOYSTICK, -1f, 1f, 0.1f, 0.01f));
		for (int axis : TRIGGER_AXES)
			motionRanges.add(new MotionRange(axis, SOURCE_JOYSTICK, 0f, 1f, 0f, 0.01f));
		for (int axis : HAT_AXES)
			motionRanges.add(new MotionRange(axis, SOURCE_JOYSTICK, -1f, 1f, 0f, 0f));
	}

	public static int[] getDeviceIds() {
		ensureGamepadsStarted();
		synchronized (gamepads) {
			int[] ids = new int[1 + gamepads.size()];
			ids[0] = 0;
			int i = 1;
			for (Integer id : gamepads.keySet())
				ids[i++] = id;
			return ids;
		}
	}

	public static InputDevice getDevice(int id) {
		ensureGamepadsStarted();
		synchronized (gamepads) {
			InputDevice pad = gamepads.get(id);
			if (pad != null)
				return pad;
		}
		/* touch, mouse and keyboard all still share one made-up device */
		return defaultDevice;
	}

	public int getId() {
		return id;
	}

	public int getControllerNumber() {
		return controllerNumber;
	}

	public int getProductId() {
		return productId;
	}

	public int getVendorId() {
		return vendorId;
	}

	public String getName() {
		return name;
	}

	public String getDescriptor() {
		return descriptor;
	}

	public boolean isVirtual() {
		return false;
	}

	public boolean isExternal() {
		return gamepad;
	}

	public boolean isEnabled() {
		return true;
	}

	public int getKeyboardType() {
		return gamepad ? KEYBOARD_TYPE_NON_ALPHABETIC : KEYBOARD_TYPE_ALPHABETIC;
	}

	public int getSources() {
		if (gamepad)
			return SOURCE_GAMEPAD | SOURCE_JOYSTICK | SOURCE_DPAD;
		return 2 | 4098 /* SOURCE_CLASS_POINTER | SOURCE_TOUCHSCREEN */; // FIXME
	}

	public boolean supportsSource(int source) {
		if (gamepad)
			return (getSources() & source) == source;
		return true;
	}

	public boolean[] hasKeys(int... keys) {
		boolean[] ret = new boolean[keys.length];
		for (int i = 0; i < keys.length; i++) {
			if (!gamepad) {
				ret[i] = true; // FIXME: we pretend the default device can do literally everything
				continue;
			}
			for (int k : GAMEPAD_KEYS)
				if (k == keys[i])
					ret[i] = true;
		}
		return ret;
	}

	public List<InputDevice.MotionRange> getMotionRanges() {
		return new ArrayList<InputDevice.MotionRange>(motionRanges);
	}

	public MotionRange getMotionRange(int axis) {
		if (!gamepad)
			return new MotionRange(axis);
		for (MotionRange range : motionRanges)
			if (range.axis == axis)
				return range;
		return null;
	}

	public MotionRange getMotionRange(int axis, int source) {
		if (!gamepad)
			return new MotionRange(axis);
		for (MotionRange range : motionRanges)
			if (range.axis == axis && range.source == source)
				return range;
		return null;
	}

	public Vibrator getVibrator() {
		synchronized (this) {
			if (vibrator == null)
				vibrator = gamepad ? new GamepadVibrator(id, hasRumble) : new Vibrator();
			return vibrator;
		}
	}

	public boolean hasMicrophone() {
		return false;
	}

	@Override
	public String toString() {
		return "Input Device " + id + ": " + name;
	}

	public static final class MotionRange {
		int axis;
		int source;
		float min;
		float max;
		float flat;
		float fuzz;

		/* used for ATL's default device, which pretends to have every axis */
		public MotionRange(int axis) {
			this(axis, SOURCE_TOUCHSCREEN, 0f, 1f, 0f, 0f);
		}

		MotionRange(int axis, int source, float min, float max, float flat, float fuzz) {
			this.axis = axis;
			this.source = source;
			this.min = min;
			this.max = max;
			this.flat = flat;
			this.fuzz = fuzz;
		}

		public int getAxis() {
			return axis;
		}

		public int getSource() {
			return source;
		}

		public boolean isFromSource(int source) {
			return (this.source & source) == source;
		}

		public float getMin() {
			return min;
		}

		public float getMax() {
			return max;
		}

		public float getRange() {
			return max - min;
		}

		public float getFlat() {
			return flat;
		}

		public float getFuzz() {
			return fuzz;
		}

		public float getResolution() {
			return 0f;
		}
	}

	/* Rumble through libmanette. Vibrator's own constructor looks for a phone
	 * vibration motor; that is harmless here, every method used is overridden. */
	private static final class GamepadVibrator extends Vibrator {
		private final int deviceId;
		private final boolean hasRumble;

		GamepadVibrator(int deviceId, boolean hasRumble) {
			this.deviceId = deviceId;
			this.hasRumble = hasRumble;
		}

		@Override
		public boolean hasVibrator() {
			return hasRumble;
		}

		@Override
		public void vibrate(long millis) {
			if (hasRumble)
				nativeGamepadRumble(deviceId, 1f, 1f, (int)Math.min(millis, 0xffff));
		}

		@Override
		public void cancel() {
			super.cancel();
			if (hasRumble)
				nativeGamepadRumble(deviceId, 0f, 0f, 0);
		}
	}

	/* ---- called from src/api-impl-jni/input/gamepad.c ---- */

	private static boolean gamepadsStarted;

	private static void ensureGamepadsStarted() {
		if (gamepadsStarted)
			return;
		gamepadsStarted = true;
		try {
			nativeGamepadStart();
		} catch (UnsatisfiedLinkError e) {
			// natives not loaded (host-side tools)
		}
	}

	@Export
	static void atlGamepadAdded(int id, String name, String descriptor, int vendorId, int productId, boolean hasRumble) {
		InputDevice device = new InputDevice(id, name, descriptor, vendorId, productId, hasRumble);
		synchronized (gamepads) {
			/* lowest free controller number, starting at 1, as Android does */
			int number = 1;
			boolean taken = true;
			while (taken) {
				taken = false;
				for (InputDevice other : gamepads.values())
					if (other.controllerNumber == number) {
						taken = true;
						number++;
						break;
					}
			}
			device.controllerNumber = number;
			gamepads.put(id, device);
		}
		InputManager.atlNotifyDeviceAdded(id);
	}

	@Export
	static void atlGamepadRemoved(int id) {
		synchronized (gamepads) {
			gamepads.remove(id);
		}
		InputManager.atlNotifyDeviceRemoved(id);
	}

	private static native void nativeGamepadStart();
	private static native boolean nativeGamepadRumble(int deviceId, float strong, float weak, int milliseconds);
}
