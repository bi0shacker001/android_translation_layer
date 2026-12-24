// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.TotalCaptureResult;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Camera checks (tracker #1019, P8).
 *
 * The CI harness has no camera and denies CAMERA, so camera_list, camera1_denied, camera2_denied
 * and camera2_unknown_id test the "no camera" and "not allowed" paths everywhere. The frame,
 * picture and camera2 checks need a camera and the permission (a device, or a PipeWire test
 * source with CAMERA granted) and are skipped otherwise.
 */
final class ProbeCamera {
	private ProbeCamera() {}

	/** Camera callbacks need a looper that is not blocked by the waiting check. */
	private static Handler cameraThread() {
		HandlerThread t = new HandlerThread("atl-probe-camera");
		t.start();
		return new Handler(t.getLooper());
	}

	static void run(final ProbeActivity a) {
		final boolean granted = a.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
		final CameraManager cm = (CameraManager)a.getSystemService(Context.CAMERA_SERVICE);

		a.check("camera_list", new ProbeActivity.Check() {
			public String run() throws Throwable {
				if (cm == null)
					return "FAIL:getSystemService(CAMERA_SERVICE) returned null";
				int n = Camera.getNumberOfCameras();
				String[] ids = cm.getCameraIdList();
				if (n < 0 || ids == null)
					return "FAIL:count " + n + ", ids " + Arrays.toString(ids);
				if (ids.length != n)
					return "FAIL:Camera reports " + n + " but camera2 lists " + Arrays.toString(ids);
				for (int i = 0; i < n; i++) {
					Camera.CameraInfo info = new Camera.CameraInfo();
					Camera.getCameraInfo(i, info);
					if (info.facing != Camera.CameraInfo.CAMERA_FACING_BACK && info.facing != Camera.CameraInfo.CAMERA_FACING_FRONT)
						return "FAIL:camera " + i + " facing " + info.facing;
				}
				return n + " camera(s) " + Arrays.toString(ids) + (granted ? ", CAMERA granted" : ", CAMERA denied");
			}
		});

		a.check("camera_feature", new ProbeActivity.Check() {
			public String run() throws Throwable {
				PackageManager pm = a.getPackageManager();
				boolean any = pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY);
				int n = Camera.getNumberOfCameras();
				if (any != (n > 0))
					return "FAIL:FEATURE_CAMERA_ANY=" + any + " with " + n + " camera(s)";
				if (pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH))
					return "FAIL:reports a flash";
				return "FEATURE_CAMERA_ANY=" + any + ", FEATURE_CAMERA=" + pm.hasSystemFeature(PackageManager.FEATURE_CAMERA) +
				    ", FEATURE_CAMERA_FRONT=" + pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT);
			}
		});

		a.check("camera1_denied", new ProbeActivity.Check() {
			public String run() throws Throwable {
				if (granted)
					return "SKIP:CAMERA is granted here";
				if (Camera.getNumberOfCameras() == 0 && Camera.open() != null)
					return "FAIL:Camera.open() returned a camera with no camera present";
				try {
					Camera c = Camera.open(0);
					c.release();
					return "FAIL:Camera.open(0) succeeded without the CAMERA permission";
				} catch (RuntimeException e) {
					return "refused: " + e.getMessage();
				}
			}
		});

		a.check("camera2_denied", new ProbeActivity.Check() {
			public String run() throws Throwable {
				if (granted)
					return "SKIP:CAMERA is granted here";
				try {
					cm.openCamera("0", new CameraDevice.StateCallback() {
						public void onOpened(CameraDevice d) {
							d.close();
						}
						public void onDisconnected(CameraDevice d) {}
						public void onError(CameraDevice d, int e) {}
					}, cameraThread());
					return "FAIL:openCamera succeeded without the CAMERA permission";
				} catch (SecurityException e) {
					return "SecurityException, as on Android";
				}
			}
		});

		a.check("camera2_unknown_id", new ProbeActivity.Check() {
			public String run() throws Throwable {
				try {
					cm.getCameraCharacteristics("no-such-camera");
					return "FAIL:characteristics returned for an unknown id";
				} catch (IllegalArgumentException e) {
					return "IllegalArgumentException, as on Android";
				}
			}
		});

		a.check("camera1_preview_frame", new ProbeActivity.Check() {
			public String run() throws Throwable {
				if (!granted || Camera.getNumberOfCameras() == 0)
					return "SKIP:needs a camera and the CAMERA permission";
				final Handler h = cameraThread();
				final AtomicReference<Camera> cam = new AtomicReference<Camera>();
				final AtomicReference<String> problem = new AtomicReference<String>();
				final CountDownLatch frame = new CountDownLatch(1);
				final CountDownLatch picture = new CountDownLatch(1);
				final int[] size = new int[2];
				final byte[][] jpeg = new byte[1][];
				final AtomicReference<byte[]> got = new AtomicReference<byte[]>();
				h.post(new Runnable() {
					public void run() {
						try {
							Camera c = Camera.open(0);
							cam.set(c);
							Camera.Parameters p = c.getParameters();
							List<Camera.Size> sizes = p.getSupportedPreviewSizes();
							Camera.Size s = sizes.get(sizes.size() - 1);
							p.setPreviewSize(s.width, s.height);
							c.setParameters(p);
							size[0] = s.width;
							size[1] = s.height;
							c.setOneShotPreviewCallback(new Camera.PreviewCallback() {
								public void onPreviewFrame(byte[] data, Camera camera) {
									got.set(data);
									frame.countDown();
								}
							});
							c.startPreview();
						} catch (RuntimeException e) {
							problem.set(e.toString());
							frame.countDown();
						}
					}
				});
				boolean arrived = frame.await(8, TimeUnit.SECONDS);
				try {
					if (problem.get() != null)
						return "FAIL:" + problem.get();
					if (!arrived || got.get() == null)
						return "FAIL:no preview frame in 8 s";
					int expected = size[0] * size[1] * 3 / 2;
					if (got.get().length != expected)
						return "FAIL:NV21 frame of " + got.get().length + " bytes, expected " + expected;
					h.post(new Runnable() {
						public void run() {
							try {
								cam.get().takePicture(null, null, new Camera.PictureCallback() {
									public void onPictureTaken(byte[] data, Camera camera) {
										jpeg[0] = data;
										picture.countDown();
									}
								});
							} catch (RuntimeException e) {
								problem.set(e.toString());
								picture.countDown();
							}
						}
					});
					if (!picture.await(8, TimeUnit.SECONDS))
						return "FAIL:frame ok (" + size[0] + "x" + size[1] + "), but no picture in 8 s";
					if (problem.get() != null)
						return "FAIL:frame ok, takePicture: " + problem.get();
					if (jpeg[0] == null || jpeg[0].length < 4 || (jpeg[0][0] & 0xff) != 0xff || (jpeg[0][1] & 0xff) != 0xd8)
						return "FAIL:frame ok, picture is not a JPEG";
					return size[0] + "x" + size[1] + " NV21 frame, " + jpeg[0].length + "-byte JPEG";
				} finally {
					h.post(new Runnable() {
						public void run() {
							if (cam.get() != null)
								cam.get().release();
							h.getLooper().quitSafely();
						}
					});
				}
			}
		});

		a.check("camera2_capture_results", new ProbeActivity.Check() {
			public String run() throws Throwable {
				if (!granted || cm.getCameraIdList().length == 0)
					return "SKIP:needs a camera and the CAMERA permission";
				final Handler h = cameraThread();
				final String id = cm.getCameraIdList()[0];
				final CountDownLatch done = new CountDownLatch(1);
				final AtomicReference<String> result = new AtomicReference<String>();
				final AtomicReference<CameraDevice> dev = new AtomicReference<CameraDevice>();
				// a Surface with no pixels: results still flow, which is what this checks
				final Surface target = new Surface(new SurfaceTexture(0));
				cm.openCamera(id, new CameraDevice.StateCallback() {
					public void onOpened(final CameraDevice d) {
						dev.set(d);
						try {
							d.createCaptureSession(Arrays.asList(target), new CameraCaptureSession.StateCallback() {
								public void onConfigured(CameraCaptureSession s) {
									try {
										CaptureRequest.Builder b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
										b.addTarget(target);
										s.setRepeatingRequest(b.build(), new CameraCaptureSession.CaptureCallback() {
											public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r, TotalCaptureResult res) {
												if (result.compareAndSet(null, "result for frame " + res.getFrameNumber()))
													done.countDown();
											}
										}, h);
									} catch (Exception e) {
										result.compareAndSet(null, "FAIL:" + e);
										done.countDown();
									}
								}
								public void onConfigureFailed(CameraCaptureSession s) {
									result.compareAndSet(null, "FAIL:session configuration failed");
									done.countDown();
								}
							}, h);
						} catch (Exception e) {
							result.compareAndSet(null, "FAIL:" + e);
							done.countDown();
						}
					}
					public void onDisconnected(CameraDevice d) {
						result.compareAndSet(null, "FAIL:camera disconnected");
						done.countDown();
					}
					public void onError(CameraDevice d, int error) {
						result.compareAndSet(null, "FAIL:camera error " + error);
						done.countDown();
					}
				}, h);
				try {
					if (!done.await(8, TimeUnit.SECONDS))
						return "FAIL:no capture result in 8 s";
					return result.get();
				} finally {
					h.post(new Runnable() {
						public void run() {
							if (dev.get() != null)
								dev.get().close();
							h.getLooper().quitSafely();
						}
					});
				}
			}
		});
	}
}
