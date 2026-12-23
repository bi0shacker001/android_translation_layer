// SPDX-License-Identifier: GPL-3.0-only
package android.hardware.camera2.params;

import android.util.Size;
import android.view.Surface;

/**
 * Output formats and sizes of one camera (tracker #1019, P8). Every size the PipeWire camera offers
 * is available for preview surfaces (PRIVATE), YUV_420_888 and JPEG.
 */
public final class StreamConfigurationMap {
	// android.graphics.ImageFormat values
	private static final int PRIVATE = 0x22;
	private static final int YUV_420_888 = 0x23;
	private static final int JPEG = 0x100;
	private static final int NV21 = 0x11;

	private static final long FRAME_DURATION_NS = 33333333L; // 30 fps

	private final Size[] sizes;

	/** @hide */
	public StreamConfigurationMap(Size[] sizes) {
		this.sizes = sizes.clone();
	}

	public int[] getOutputFormats() {
		return new int[] {PRIVATE, YUV_420_888, JPEG};
	}

	public int[] getValidOutputFormatsForInput(int inputFormat) {
		return new int[0];
	}

	public int[] getInputFormats() {
		return new int[0];
	}

	public Size[] getInputSizes(int format) {
		return null;
	}

	public boolean isOutputSupportedFor(int format) {
		return format == PRIVATE || format == YUV_420_888 || format == JPEG;
	}

	public static <T> boolean isOutputSupportedFor(Class<T> klass) {
		if (klass == null)
			throw new NullPointerException("klass must not be null");
		String name = klass.getName();
		return name.equals("android.graphics.SurfaceTexture") || name.equals("android.view.SurfaceHolder") ||
		    name.equals("android.view.SurfaceView") || name.equals("android.media.ImageReader") ||
		    name.equals("android.media.MediaRecorder") || name.equals("android.media.MediaCodec") ||
		    name.equals("android.renderscript.Allocation");
	}

	public boolean isOutputSupportedFor(Surface surface) {
		return surface != null;
	}

	public Size[] getOutputSizes(int format) {
		return isOutputSupportedFor(format) ? sizes.clone() : null;
	}

	public <T> Size[] getOutputSizes(Class<T> klass) {
		return isOutputSupportedFor(klass) ? sizes.clone() : null;
	}

	public Size[] getHighResolutionOutputSizes(int format) {
		return new Size[0];
	}

	public Size[] getHighSpeedVideoSizes() {
		return new Size[0];
	}

	public long getOutputMinFrameDuration(int format, Size size) {
		return FRAME_DURATION_NS;
	}

	public <T> long getOutputMinFrameDuration(Class<T> klass, Size size) {
		return FRAME_DURATION_NS;
	}

	public long getOutputStallDuration(int format, Size size) {
		return format == JPEG ? FRAME_DURATION_NS : 0;
	}

	public <T> long getOutputStallDuration(Class<T> klass, Size size) {
		return 0;
	}

	@Override
	public String toString() {
		StringBuilder b = new StringBuilder("StreamConfiguration(");
		for (Size s : sizes)
			b.append('[').append(s.getWidth()).append('x').append(s.getHeight()).append(']');
		return b.append(')').toString();
	}
}
