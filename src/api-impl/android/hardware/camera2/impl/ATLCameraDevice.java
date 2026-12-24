// SPDX-License-Identifier: GPL-3.0-only
package android.hardware.camera2.impl;

import android.graphics.Rect;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.os.Handler;
import android.util.Range;
import android.view.Surface;
import java.util.ArrayList;
import java.util.List;

/** A camera2 device over ATL's camera backend (tracker #1019, P8). */
public final class ATLCameraDevice extends CameraDevice {
	final ATLCameraBackend.Info info;
	private final CameraDevice.StateCallback callback;
	private final ATLDispatcher dispatcher;
	private ATLCameraCaptureSession session;
	private boolean closed;

	public ATLCameraDevice(ATLCameraBackend.Info info, CameraDevice.StateCallback callback, ATLDispatcher dispatcher) {
		this.info = info;
		this.callback = callback;
		this.dispatcher = dispatcher;
	}

	/** Tells the app the device is open. */
	public void announceOpened() {
		dispatcher.post(new Runnable() {
			public void run() {
				callback.onOpened(ATLCameraDevice.this);
			}
		});
	}

	@Override
	public String getId() {
		return info.id;
	}

	private void checkOpen() throws CameraAccessException {
		synchronized (this) {
			if (closed)
				throw new IllegalStateException("CameraDevice was already closed");
		}
	}

	@Override
	public CaptureRequest.Builder createCaptureRequest(int templateType) throws CameraAccessException {
		checkOpen();
		CaptureRequest.Builder b = new CaptureRequest.Builder(templateType);
		int intent;
		switch (templateType) {
			case TEMPLATE_PREVIEW: intent = CameraMetadata.CONTROL_CAPTURE_INTENT_PREVIEW; break;
			case TEMPLATE_STILL_CAPTURE: intent = CameraMetadata.CONTROL_CAPTURE_INTENT_STILL_CAPTURE; break;
			case TEMPLATE_RECORD: intent = CameraMetadata.CONTROL_CAPTURE_INTENT_VIDEO_RECORD; break;
			case TEMPLATE_VIDEO_SNAPSHOT: intent = CameraMetadata.CONTROL_CAPTURE_INTENT_VIDEO_SNAPSHOT; break;
			case TEMPLATE_ZERO_SHUTTER_LAG: intent = CameraMetadata.CONTROL_CAPTURE_INTENT_ZERO_SHUTTER_LAG; break;
			case TEMPLATE_MANUAL: intent = CameraMetadata.CONTROL_CAPTURE_INTENT_MANUAL; break;
			default: throw new IllegalArgumentException("Unknown template " + templateType);
		}
		b.set(CaptureRequest.CONTROL_CAPTURE_INTENT, intent);
		b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
		b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON);
		b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, new Range<Integer>(15, 30));
		b.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_AUTO);
		b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, 0);
		b.set(CaptureRequest.CONTROL_AE_LOCK, false);
		b.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE);
		b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF);
		b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE);
		b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO);
		b.set(CaptureRequest.CONTROL_AWB_LOCK, false);
		b.set(CaptureRequest.CONTROL_EFFECT_MODE, CameraMetadata.CONTROL_EFFECT_MODE_OFF);
		b.set(CaptureRequest.CONTROL_SCENE_MODE, CameraMetadata.CONTROL_SCENE_MODE_DISABLED);
		b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF);
		b.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1.0f);
		b.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_FAST);
		b.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF);
		b.set(CaptureRequest.JPEG_ORIENTATION, 0);
		b.set(CaptureRequest.JPEG_QUALITY, (byte)95);
		b.set(CaptureRequest.LENS_FOCUS_DISTANCE, 0.0f);
		b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF);
		b.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_FAST);
		b.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF);
		b.set(CaptureRequest.SCALER_CROP_REGION, new Rect(0, 0, info.sizes[0][0], info.sizes[0][1]));
		return b;
	}

	@Override
	public CaptureRequest.Builder createReprocessCaptureRequest(TotalCaptureResult inputResult) throws CameraAccessException {
		throw new IllegalArgumentException("this camera does not support reprocessing");
	}

	private void startSession(List<Surface> outputs, CameraCaptureSession.StateCallback cb, ATLDispatcher d) throws CameraAccessException {
		checkOpen();
		ATLCameraCaptureSession old;
		ATLCameraCaptureSession s = new ATLCameraCaptureSession(this, outputs, cb, d);
		synchronized (this) {
			old = session;
			session = s;
		}
		if (old != null)
			old.close();
		s.configure();
	}

	@Override
	public void createCaptureSession(List<Surface> outputs, CameraCaptureSession.StateCallback callback, Handler handler)
	    throws CameraAccessException {
		startSession(outputs, callback, ATLDispatcher.of(handler));
	}

	@Override
	public void createCaptureSessionByOutputConfigurations(List<OutputConfiguration> outputConfigurations,
	                                                       CameraCaptureSession.StateCallback callback, Handler handler)
	    throws CameraAccessException {
		startSession(surfacesOf(outputConfigurations), callback, ATLDispatcher.of(handler));
	}

	@Override
	public void createCaptureSession(SessionConfiguration config) throws CameraAccessException {
		if (config.getSessionType() != SessionConfiguration.SESSION_REGULAR)
			throw new IllegalArgumentException("only regular capture sessions are supported");
		startSession(surfacesOf(config.getOutputConfigurations()), config.getStateCallback(), ATLDispatcher.of(config.getExecutor()));
	}

	@Override
	public void createConstrainedHighSpeedCaptureSession(List<Surface> outputs, CameraCaptureSession.StateCallback callback,
	                                                     Handler handler) throws CameraAccessException {
		throw new IllegalArgumentException("this camera does not support high speed video");
	}

	private static List<Surface> surfacesOf(List<OutputConfiguration> configs) {
		ArrayList<Surface> surfaces = new ArrayList<Surface>();
		for (OutputConfiguration c : configs)
			surfaces.addAll(c.getSurfaces());
		return surfaces;
	}

	void sessionClosed(ATLCameraCaptureSession s) {
		synchronized (this) {
			if (session == s)
				session = null;
		}
	}

	/** The camera failed or went away while open. */
	void reportError(final boolean disconnected) {
		dispatcher.post(new Runnable() {
			public void run() {
				if (disconnected)
					callback.onDisconnected(ATLCameraDevice.this);
				else
					callback.onError(ATLCameraDevice.this, StateCallback.ERROR_CAMERA_DEVICE);
			}
		});
	}

	@Override
	public void close() {
		ATLCameraCaptureSession s;
		synchronized (this) {
			if (closed)
				return;
			closed = true;
			s = session;
			session = null;
		}
		if (s != null)
			s.close();
		dispatcher.post(new Runnable() {
			public void run() {
				callback.onClosed(ATLCameraDevice.this);
			}
		});
	}
}
