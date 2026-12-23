// SPDX-License-Identifier: GPL-3.0-only
package android.hardware.camera2;

import android.util.AndroidException;

public class CameraAccessException extends AndroidException {
	public static final int CAMERA_IN_USE = 4;
	public static final int MAX_CAMERAS_IN_USE = 5;
	public static final int CAMERA_DISABLED = 1;
	public static final int CAMERA_DISCONNECTED = 2;
	public static final int CAMERA_ERROR = 3;

	private final int reason;

	public CameraAccessException(int problem) {
		super(defaultMessage(problem));
		reason = problem;
	}

	public CameraAccessException(int problem, String message) {
		super(message);
		reason = problem;
	}

	public CameraAccessException(int problem, String message, Throwable cause) {
		super(message, cause);
		reason = problem;
	}

	public CameraAccessException(int problem, Throwable cause) {
		super(defaultMessage(problem), cause);
		reason = problem;
	}

	public final int getReason() {
		return reason;
	}

	private static String defaultMessage(int problem) {
		switch (problem) {
			case CAMERA_IN_USE: return "The camera device is in use already";
			case MAX_CAMERAS_IN_USE: return "The system-wide limit for number of open cameras has been reached";
			case CAMERA_DISCONNECTED: return "The camera device is removable and has been disconnected";
			case CAMERA_DISABLED: return "The camera is disabled";
			case CAMERA_ERROR: return "The camera device is currently in the error state";
			default: return null;
		}
	}
}
