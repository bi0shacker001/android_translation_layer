// SPDX-License-Identifier: GPL-3.0-only
package android.hardware.camera2.impl;

import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.OutputConfiguration;
import android.os.Handler;
import android.view.Surface;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A camera2 capture session over one ATL camera stream (tracker #1019, P8).
 *
 * Every output Surface is one of: a SurfaceView's surface (the preview is drawn into it), a surface
 * with a registered ATLCameraBackend.FrameSink (NV21/YUV frames or a JPEG), or anything else, which
 * gets no pixels (a SurfaceTexture, until that is implemented). Results are synthesised for a
 * fixed-focus camera with automatic exposure: an AF trigger locks focus at once and precapture
 * converges at once, so the usual "wait for focus, then shoot" flows finish.
 *
 * Locking: the camera thread holds the PipeWire loop while it calls onFrame/onJpeg, and stream
 * methods wait for that loop. So stream methods are never called while holding `lock`.
 */
public final class ATLCameraCaptureSession extends CameraCaptureSession implements ATLCameraStream.Listener {
	private static final int MAX_CALLBACKS_IN_FLIGHT = 4;

	// android.graphics.ImageFormat.JPEG
	private static final int FORMAT_JPEG = 0x100;

	private static final class Request {
		final CaptureRequest request;
		final CaptureCallback callback;
		final ATLDispatcher dispatcher;
		final int sequenceId;
		final boolean jpeg; // waits for the stream's JPEG rather than a frame

		Request(CaptureRequest request, CaptureCallback callback, ATLDispatcher dispatcher, int sequenceId, boolean jpeg) {
			this.request = request;
			this.callback = callback;
			this.dispatcher = dispatcher;
			this.sequenceId = sequenceId;
			this.jpeg = jpeg;
		}
	}

	private final ATLCameraDevice device;
	private final ArrayList<Surface> outputs;
	private final StateCallback stateCallback;
	private final ATLDispatcher stateDispatcher;

	private final Object lock = new Object();
	private ATLCameraStream stream;
	private Request repeating;
	private final LinkedList<Request> pending = new LinkedList<Request>();
	private int nextSequenceId;
	private long frameNumber;
	private long lastRepeatingFrame = -1;
	private boolean closed;
	private final AtomicInteger callbacksInFlight = new AtomicInteger();

	ATLCameraCaptureSession(ATLCameraDevice device, List<Surface> outputs, StateCallback cb, ATLDispatcher dispatcher) {
		this.device = device;
		this.outputs = new ArrayList<Surface>(outputs);
		this.stateCallback = cb;
		this.stateDispatcher = dispatcher;
	}

	void configure() {
		final boolean ok = !outputs.isEmpty();
		stateDispatcher.post(new Runnable() {
			public void run() {
				if (ok) {
					stateCallback.onConfigured(ATLCameraCaptureSession.this);
					stateCallback.onReady(ATLCameraCaptureSession.this);
				} else {
					stateCallback.onConfigureFailed(ATLCameraCaptureSession.this);
				}
			}
		});
	}

	@Override
	public CameraDevice getDevice() {
		return device;
	}

	@Override
	public void prepare(final Surface surface) throws CameraAccessException {
		stateDispatcher.post(new Runnable() {
			public void run() {
				stateCallback.onSurfacePrepared(ATLCameraCaptureSession.this, surface);
			}
		});
	}

	@Override
	public void finalizeOutputConfigurations(List<OutputConfiguration> outputConfigs) throws CameraAccessException {
		synchronized (lock) {
			for (OutputConfiguration c : outputConfigs)
				for (Surface s : c.getSurfaces())
					if (!outputs.contains(s))
						outputs.add(s);
		}
	}

	@Override
	public boolean isReprocessable() {
		return false;
	}

	@Override
	public Surface getInputSurface() {
		return null;
	}

	// --- requests ---

	private void checkRequest(CaptureRequest request) {
		if (request == null)
			throw new IllegalArgumentException("request must not be null");
		if (request.getTargets().isEmpty())
			throw new IllegalArgumentException("Each request must have at least one Surface target");
		for (Surface s : request.getTargets())
			if (!outputs.contains(s))
				throw new IllegalArgumentException("CaptureRequest contains unconfigured Input/Output Surface!");
	}

	private static boolean wantsJpeg(CaptureRequest request) {
		for (Surface s : request.getTargets()) {
			ATLCameraBackend.FrameSink sink = ATLCameraBackend.sinkFor(s);
			if (sink != null && sink.getFormat() == FORMAT_JPEG)
				return true;
		}
		return false;
	}

	@Override
	public int capture(CaptureRequest request, CaptureCallback listener, Handler handler) throws CameraAccessException {
		return submit(request, listener, ATLDispatcher.of(handler), false);
	}

	@Override
	public int captureSingleRequest(CaptureRequest request, Executor executor, CaptureCallback listener) throws CameraAccessException {
		return submit(request, listener, ATLDispatcher.of(executor), false);
	}

	@Override
	public int captureBurst(List<CaptureRequest> requests, CaptureCallback listener, Handler handler) throws CameraAccessException {
		int seq = -1;
		for (CaptureRequest r : requests)
			seq = submit(r, listener, ATLDispatcher.of(handler), false);
		return seq;
	}

	@Override
	public int captureBurstRequests(List<CaptureRequest> requests, Executor executor, CaptureCallback listener) throws CameraAccessException {
		int seq = -1;
		for (CaptureRequest r : requests)
			seq = submit(r, listener, ATLDispatcher.of(executor), false);
		return seq;
	}

	@Override
	public int setRepeatingRequest(CaptureRequest request, CaptureCallback listener, Handler handler) throws CameraAccessException {
		return submit(request, listener, ATLDispatcher.of(handler), true);
	}

	@Override
	public int setSingleRepeatingRequest(CaptureRequest request, Executor executor, CaptureCallback listener) throws CameraAccessException {
		return submit(request, listener, ATLDispatcher.of(executor), true);
	}

	@Override
	public int setRepeatingBurst(List<CaptureRequest> requests, CaptureCallback listener, Handler handler) throws CameraAccessException {
		if (requests.isEmpty())
			throw new IllegalArgumentException("requests must not be empty");
		return setRepeatingRequest(requests.get(requests.size() - 1), listener, handler);
	}

	@Override
	public int setRepeatingBurstRequests(List<CaptureRequest> requests, Executor executor, CaptureCallback listener) throws CameraAccessException {
		if (requests.isEmpty())
			throw new IllegalArgumentException("requests must not be empty");
		return setSingleRepeatingRequest(requests.get(requests.size() - 1), executor, listener);
	}

	private int submit(CaptureRequest request, CaptureCallback callback, ATLDispatcher dispatcher, boolean isRepeating)
	    throws CameraAccessException {
		checkRequest(request);
		boolean jpeg = !isRepeating && wantsJpeg(request);
		Request r;
		Request replaced = null;
		synchronized (lock) {
			if (closed)
				throw new IllegalStateException("Session has been closed; further changes are illegal.");
			r = new Request(request, callback, dispatcher, nextSequenceId++, jpeg);
			if (isRepeating) {
				replaced = repeating;
				repeating = r;
			} else {
				pending.add(r);
			}
		}
		if (replaced != null)
			finishSequence(replaced, lastRepeatingFrame);
		ATLCameraStream s = ensureStream();
		applyOutputs(s);
		if (jpeg) {
			int[] size = jpegSize(request);
			Byte quality = request.get(CaptureRequest.JPEG_QUALITY);
			s.capture(size[0], size[1], quality != null ? (quality & 0xff) : 95);
		}
		postActive();
		return r.sequenceId;
	}

	private int[] jpegSize(CaptureRequest request) {
		for (Surface s : request.getTargets()) {
			ATLCameraBackend.FrameSink sink = ATLCameraBackend.sinkFor(s);
			if (sink != null && sink.getFormat() == FORMAT_JPEG)
				return new int[] {sink.getWidth(), sink.getHeight()};
		}
		return new int[] {device.info.sizes[0][0], device.info.sizes[0][1]};
	}

	/** The stream size: the largest frame-sink output, else a 720p-like preview size. */
	private int[] streamSize() {
		int w = 0, h = 0;
		for (Surface s : outputs) {
			ATLCameraBackend.FrameSink sink = ATLCameraBackend.sinkFor(s);
			if (sink != null && sink.getFormat() != FORMAT_JPEG && (long)sink.getWidth() * sink.getHeight() > (long)w * h) {
				w = sink.getWidth();
				h = sink.getHeight();
			}
		}
		if (w > 0 && h > 0)
			return new int[] {w, h};
		return device.info.closestSize(1280, 720);
	}

	private ATLCameraStream ensureStream() throws CameraAccessException {
		synchronized (lock) {
			if (stream != null)
				return stream;
		}
		int[] size = streamSize();
		ATLCameraStream s = ATLCameraStream.open(device.info.id, size[0], size[1], 30, this);
		if (s == null) {
			device.reportError(false);
			throw new CameraAccessException(CameraAccessException.CAMERA_ERROR, "the camera could not be started");
		}
		synchronized (lock) {
			if (stream == null && !closed) {
				stream = s;
				return s;
			}
		}
		s.close(); // lost a race with another submit, or closed meanwhile
		synchronized (lock) {
			if (stream == null)
				throw new IllegalStateException("Session has been closed; further changes are illegal.");
			return stream;
		}
	}

	/** Sets the preview widget and the frame mode from what the active requests target. */
	private void applyOutputs(ATLCameraStream s) {
		long widget = 0;
		boolean wantData = false;
		boolean active;
		synchronized (lock) {
			ArrayList<Request> all = new ArrayList<Request>(pending);
			if (repeating != null)
				all.add(repeating);
			active = !all.isEmpty();
			for (Request r : all)
				for (Surface t : r.request.getTargets()) {
					if (t.widget != 0 && widget == 0)
						widget = t.widget;
					ATLCameraBackend.FrameSink sink = ATLCameraBackend.sinkFor(t);
					if (sink != null && sink.getFormat() != FORMAT_JPEG)
						wantData = true;
				}
		}
		s.setWidget(widget);
		s.setFrames(wantData ? ATLCameraStream.FRAMES_DATA : active ? ATLCameraStream.FRAMES_NOTIFY : ATLCameraStream.FRAMES_NONE);
	}

	@Override
	public void stopRepeating() throws CameraAccessException {
		Request old;
		ATLCameraStream s;
		synchronized (lock) {
			if (closed)
				throw new IllegalStateException("Session has been closed; further changes are illegal.");
			old = repeating;
			repeating = null;
			s = stream;
		}
		if (old != null)
			finishSequence(old, lastRepeatingFrame);
		if (s != null)
			applyOutputs(s);
		postReadyIfIdle();
	}

	@Override
	public void abortCaptures() throws CameraAccessException {
		ArrayList<Request> aborted;
		ATLCameraStream s;
		synchronized (lock) {
			if (closed)
				throw new IllegalStateException("Session has been closed; further changes are illegal.");
			aborted = new ArrayList<Request>(pending);
			pending.clear();
			s = stream;
		}
		for (final Request r : aborted)
			if (r.callback != null)
				r.dispatcher.post(new Runnable() {
					public void run() {
						r.callback.onCaptureSequenceAborted(ATLCameraCaptureSession.this, r.sequenceId);
					}
				});
		if (s != null)
			applyOutputs(s);
		postReadyIfIdle();
	}

	@Override
	public void close() {
		ATLCameraStream s;
		synchronized (lock) {
			if (closed)
				return;
			closed = true;
			s = stream;
			stream = null;
			repeating = null;
			pending.clear();
		}
		if (s != null)
			s.close();
		device.sessionClosed(this);
		stateDispatcher.post(new Runnable() {
			public void run() {
				stateCallback.onClosed(ATLCameraCaptureSession.this);
			}
		});
	}

	// --- callbacks to the app ---

	private void postActive() {
		stateDispatcher.post(new Runnable() {
			public void run() {
				stateCallback.onActive(ATLCameraCaptureSession.this);
			}
		});
	}

	private void postReadyIfIdle() {
		boolean idle;
		synchronized (lock) {
			idle = !closed && repeating == null && pending.isEmpty();
		}
		if (idle)
			stateDispatcher.post(new Runnable() {
				public void run() {
					stateCallback.onReady(ATLCameraCaptureSession.this);
				}
			});
	}

	private void finishSequence(final Request r, final long lastFrame) {
		if (r.callback == null)
			return;
		r.dispatcher.post(new Runnable() {
			public void run() {
				if (lastFrame < 0)
					r.callback.onCaptureSequenceAborted(ATLCameraCaptureSession.this, r.sequenceId);
				else
					r.callback.onCaptureSequenceCompleted(ATLCameraCaptureSession.this, r.sequenceId, lastFrame);
			}
		});
	}

	private HashMap<String, Object> resultValues(CaptureRequest request, long timestampNs) {
		HashMap<String, Object> v = new HashMap<String, Object>(request.getValues());
		Integer afTrigger = request.get(CaptureRequest.CONTROL_AF_TRIGGER);
		Integer afMode = request.get(CaptureRequest.CONTROL_AF_MODE);
		Integer aeTrigger = request.get(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER);
		int afState;
		if (afTrigger != null && afTrigger == CameraMetadata.CONTROL_AF_TRIGGER_START)
			afState = CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED;
		else if (afMode != null && (afMode == CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE || afMode == CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO))
			afState = CameraMetadata.CONTROL_AF_STATE_PASSIVE_FOCUSED;
		else
			afState = CameraMetadata.CONTROL_AF_STATE_INACTIVE;
		Boolean aeLock = request.get(CaptureRequest.CONTROL_AE_LOCK);
		int aeState = aeLock != null && aeLock ? CameraMetadata.CONTROL_AE_STATE_LOCKED : CameraMetadata.CONTROL_AE_STATE_CONVERGED;
		Boolean awbLock = request.get(CaptureRequest.CONTROL_AWB_LOCK);
		int awbState = awbLock != null && awbLock ? CameraMetadata.CONTROL_AWB_STATE_LOCKED : CameraMetadata.CONTROL_AWB_STATE_CONVERGED;
		v.put(CaptureResult.CONTROL_AF_STATE.getName(), afState);
		v.put(CaptureResult.CONTROL_AE_STATE.getName(), aeState);
		v.put(CaptureResult.CONTROL_AWB_STATE.getName(), awbState);
		v.put(CaptureResult.FLASH_STATE.getName(), CameraMetadata.FLASH_STATE_UNAVAILABLE);
		v.put(CaptureResult.LENS_STATE.getName(), CameraMetadata.LENS_STATE_STATIONARY);
		v.put(CaptureResult.SENSOR_TIMESTAMP.getName(), timestampNs);
		v.put(CaptureResult.REQUEST_PIPELINE_DEPTH.getName(), (byte)1);
		v.put(CaptureResult.SENSOR_FRAME_DURATION.getName(), 33333333L);
		v.put(CaptureResult.SENSOR_EXPOSURE_TIME.getName(), 16666666L);
		v.put(CaptureResult.SENSOR_SENSITIVITY.getName(), 100);
		v.put(CaptureResult.LENS_FOCAL_LENGTH.getName(), 4.0f);
		v.put(CaptureResult.LENS_APERTURE.getName(), 2.0f);
		return v;
	}

	/** Posts onCaptureStarted and onCaptureCompleted for one request and frame. */
	private void complete(final Request r, final long frame, final long timestampNs, final boolean finishesSequence, boolean throttle) {
		if (r.callback == null)
			return;
		if (throttle && callbacksInFlight.get() >= MAX_CALLBACKS_IN_FLIGHT)
			return; // the app is behind: skip this frame's results
		callbacksInFlight.incrementAndGet();
		final TotalCaptureResult result = new TotalCaptureResult(r.request, resultValues(r.request, timestampNs), r.sequenceId, frame);
		r.dispatcher.post(new Runnable() {
			public void run() {
				try {
					r.callback.onCaptureStarted(ATLCameraCaptureSession.this, r.request, timestampNs, frame);
					r.callback.onCaptureCompleted(ATLCameraCaptureSession.this, r.request, result);
					if (finishesSequence)
						r.callback.onCaptureSequenceCompleted(ATLCameraCaptureSession.this, r.sequenceId, frame);
				} finally {
					callbacksInFlight.decrementAndGet();
				}
			}
		});
	}

	private static void feedSinks(CaptureRequest request, byte[] data, int width, int height, long timestampNs, boolean jpeg) {
		if (data == null)
			return;
		for (Surface t : request.getTargets()) {
			ATLCameraBackend.FrameSink sink = ATLCameraBackend.sinkFor(t);
			if (sink != null && (sink.getFormat() == FORMAT_JPEG) == jpeg)
				sink.onFrame(data, width, height, timestampNs);
		}
	}

	// --- ATLCameraStream.Listener, on the camera thread ---

	@Override
	public void onFrame(byte[] nv21, int width, int height, long timestampNs) {
		Request rep;
		ArrayList<Request> captures = new ArrayList<Request>();
		long frame;
		boolean nowIdle;
		synchronized (lock) {
			if (closed)
				return;
			frame = frameNumber++;
			rep = repeating;
			for (java.util.Iterator<Request> it = pending.iterator(); it.hasNext();) {
				Request r = it.next();
				if (!r.jpeg) {
					captures.add(r);
					it.remove();
				}
			}
			if (rep != null)
				lastRepeatingFrame = frame;
			nowIdle = !captures.isEmpty() && rep == null && pending.isEmpty();
		}
		for (Request r : captures) {
			feedSinks(r.request, nv21, width, height, timestampNs, false);
			complete(r, frame, timestampNs, true, false);
		}
		if (rep != null) {
			feedSinks(rep.request, nv21, width, height, timestampNs, false);
			complete(rep, frame, timestampNs, false, true);
		}
		if (nowIdle)
			postReadyIfIdle();
	}

	@Override
	public void onJpeg(byte[] jpeg, int width, int height, long timestampNs) {
		Request r = null;
		long frame;
		synchronized (lock) {
			if (closed)
				return;
			for (java.util.Iterator<Request> it = pending.iterator(); it.hasNext();) {
				Request p = it.next();
				if (p.jpeg) {
					r = p;
					it.remove();
					break;
				}
			}
			frame = frameNumber++;
		}
		if (r == null)
			return;
		if (jpeg == null) {
			final Request failed = r;
			final long f = frame;
			if (failed.callback != null)
				failed.dispatcher.post(new Runnable() {
					public void run() {
						failed.callback.onCaptureFailed(ATLCameraCaptureSession.this, failed.request,
						                                new android.hardware.camera2.CaptureFailure(failed.request,
						                                                                            android.hardware.camera2.CaptureFailure.REASON_ERROR, false, failed.sequenceId, f));
					}
				});
		} else {
			feedSinks(r.request, jpeg, width, height, timestampNs, true);
			complete(r, frame, timestampNs, true, false);
		}
		postReadyIfIdle();
	}

	@Override
	public void onError(int code) {
		device.reportError(code == 3);
	}
}
