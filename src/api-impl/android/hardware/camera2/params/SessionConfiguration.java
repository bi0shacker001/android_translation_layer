// SPDX-License-Identifier: GPL-3.0-only
package android.hardware.camera2.params;

import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CaptureRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

public final class SessionConfiguration {
	public static final int SESSION_REGULAR = 0;
	public static final int SESSION_HIGH_SPEED = 1;

	private final int sessionType;
	private final List<OutputConfiguration> outputs;
	private final Executor executor;
	private final CameraCaptureSession.StateCallback stateCallback;
	private CaptureRequest sessionParameters;
	private Object inputConfiguration;

	public SessionConfiguration(int sessionType, List<OutputConfiguration> outputs, Executor executor,
	                            CameraCaptureSession.StateCallback cb) {
		this.sessionType = sessionType;
		this.outputs = new ArrayList<OutputConfiguration>(outputs);
		this.executor = executor;
		this.stateCallback = cb;
	}

	public int getSessionType() {
		return sessionType;
	}

	public List<OutputConfiguration> getOutputConfigurations() {
		return outputs;
	}

	public CameraCaptureSession.StateCallback getStateCallback() {
		return stateCallback;
	}

	public Executor getExecutor() {
		return executor;
	}

	public void setSessionParameters(CaptureRequest params) {
		sessionParameters = params;
	}

	public CaptureRequest getSessionParameters() {
		return sessionParameters;
	}
}
