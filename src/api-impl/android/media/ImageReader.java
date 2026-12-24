// SPDX-License-Identifier: GPL-3.0-only
package android.media;

import android.graphics.ImageFormat;
import android.hardware.camera2.impl.ATLCameraBackend;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.util.LinkedList;
import java.util.concurrent.Executor;

/**
 * Reads frames written to its Surface (tracker #1019, P8). Today only the camera writes to it:
 * camera2 sends NV21 frames (handed out as YUV_420_888 or NV21) and JPEG stills through
 * ATLCameraBackend's FrameSink. A frame that arrives while maxImages are in use is dropped.
 */
public class ImageReader implements AutoCloseable {

	public interface OnImageAvailableListener {
		void onImageAvailable(ImageReader reader);
	}

	private final int width;
	private final int height;
	private final int format;
	private final int maxImages;
	private final Surface surface;
	private final Object lock = new Object();
	private final LinkedList<FrameImage> queued = new LinkedList<FrameImage>();
	private int acquired;
	private boolean closed;
	private OnImageAvailableListener listener;
	private Handler listenerHandler;
	private Executor listenerExecutor;

	protected ImageReader(int width, int height, int format, int maxImages, long usage) {
		if (width < 1 || height < 1)
			throw new IllegalArgumentException("The image dimensions must be positive");
		if (maxImages < 1)
			throw new IllegalArgumentException("Maximum outstanding image count must be at least 1");
		if (format == ImageFormat.NV21)
			throw new IllegalArgumentException("NV21 format is not supported");
		this.width = width;
		this.height = height;
		this.format = format;
		this.maxImages = maxImages;
		this.surface = new Surface();
		ATLCameraBackend.registerSurfaceSink(surface, new ATLCameraBackend.FrameSink() {
			public int getFormat() {
				return ImageReader.this.format;
			}

			public int getWidth() {
				return ImageReader.this.width;
			}

			public int getHeight() {
				return ImageReader.this.height;
			}

			public void onFrame(byte[] data, int w, int h, long timestampNs) {
				deliver(data, w, h, timestampNs);
			}
		});
	}

	public static ImageReader newInstance(int width, int height, int format, int maxImages) {
		return new ImageReader(width, height, format, maxImages, 0);
	}

	public static ImageReader newInstance(int width, int height, int format, int maxImages, long usage) {
		return new ImageReader(width, height, format, maxImages, usage);
	}

	public int getWidth() {
		return width;
	}

	public int getHeight() {
		return height;
	}

	public int getImageFormat() {
		return format;
	}

	public int getHardwareBufferFormat() {
		return format;
	}

	public int getMaxImages() {
		return maxImages;
	}

	public long getUsage() {
		return 0;
	}

	public Surface getSurface() {
		return surface;
	}

	/** Camera thread: queue one frame and tell the listener. */
	private void deliver(byte[] data, int w, int h, long timestampNs) {
		final OnImageAvailableListener l;
		final Handler handler;
		final Executor executor;
		synchronized (lock) {
			if (closed || acquired + queued.size() >= maxImages)
				return;
			queued.add(new FrameImage(data, w, h, timestampNs));
			l = listener;
			handler = listenerHandler;
			executor = listenerExecutor;
		}
		if (l == null)
			return;
		Runnable r = new Runnable() {
			public void run() {
				synchronized (lock) {
					if (closed)
						return;
				}
				l.onImageAvailable(ImageReader.this);
			}
		};
		if (executor != null)
			executor.execute(r);
		else
			handler.post(r);
	}

	public Image acquireLatestImage() {
		synchronized (lock) {
			checkOpen();
			if (queued.isEmpty())
				return null;
			while (queued.size() > 1)
				queued.removeFirst();
			return take();
		}
	}

	public Image acquireNextImage() {
		synchronized (lock) {
			checkOpen();
			if (queued.isEmpty())
				return null;
			return take();
		}
	}

	private Image take() {
		if (acquired >= maxImages)
			throw new IllegalStateException("maxImages (" + maxImages + ") has already been acquired, call #close before acquiring more.");
		acquired++;
		FrameImage image = queued.removeFirst();
		image.open = true;
		return image;
	}

	private void checkOpen() {
		if (closed)
			throw new IllegalStateException("ImageReader is closed");
	}

	public void setOnImageAvailableListener(OnImageAvailableListener listener, Handler handler) {
		synchronized (lock) {
			this.listener = listener;
			this.listenerExecutor = null;
			if (listener == null) {
				this.listenerHandler = null;
			} else {
				Looper looper = handler != null ? handler.getLooper() : Looper.myLooper();
				if (looper == null)
					throw new IllegalArgumentException("handler is null but the current thread is not a looper");
				this.listenerHandler = handler != null ? handler : new Handler(looper);
			}
		}
	}

	public void setOnImageAvailableListener(OnImageAvailableListener listener, Executor executor) {
		if (executor == null)
			throw new IllegalArgumentException("executor must not be null");
		synchronized (lock) {
			this.listener = listener;
			this.listenerExecutor = executor;
			this.listenerHandler = null;
		}
	}

	public void discardFreeBuffers() {
		synchronized (lock) {
			queued.clear();
		}
	}

	@Override
	public void close() {
		synchronized (lock) {
			if (closed)
				return;
			closed = true;
			queued.clear();
			listener = null;
		}
		ATLCameraBackend.unregisterSurfaceSink(surface);
		surface.release();
	}

	@Override
	protected void finalize() throws Throwable {
		close();
		super.finalize();
	}

	private final class FrameImage extends Image {
		private final byte[] data;
		private final int w, h;
		private long timestamp;
		boolean open;
		private Plane[] planes;

		FrameImage(byte[] data, int w, int h, long timestamp) {
			this.data = data;
			this.w = w;
			this.h = h;
			this.timestamp = timestamp;
		}

		private void check() {
			if (!open)
				throw new IllegalStateException("Image is already closed");
		}

		@Override
		public int getFormat() {
			check();
			return format;
		}

		@Override
		public int getWidth() {
			check();
			return w;
		}

		@Override
		public int getHeight() {
			check();
			return h;
		}

		@Override
		public long getTimestamp() {
			check();
			return timestamp;
		}

		@Override
		public void setTimestamp(long timestamp) {
			check();
			this.timestamp = timestamp;
		}

		@Override
		public Plane[] getPlanes() {
			check();
			if (planes == null)
				planes = makePlanes();
			return planes.clone();
		}

		private Plane[] makePlanes() {
			if (format == ImageFormat.JPEG)
				return new Plane[] {new BufferPlane(ByteBuffer.wrap(data), 0, 0)};
			if (format != ImageFormat.YUV_420_888)
				return new Plane[0];
			// NV21 as YUV_420_888: Y, then interleaved V/U; U and V planes share it with pixel stride 2
			int ySize = w * h;
			int vuSize = data.length - ySize;
			Plane y = new BufferPlane(ByteBuffer.wrap(data, 0, ySize).slice(), w, 1);
			Plane u = new BufferPlane(ByteBuffer.wrap(data, ySize + 1, vuSize - 1).slice(), w, 2);
			Plane v = new BufferPlane(ByteBuffer.wrap(data, ySize, vuSize - 1).slice(), w, 2);
			return new Plane[] {y, u, v};
		}

		@Override
		public void close() {
			synchronized (lock) {
				if (!open)
					return;
				open = false;
				acquired--;
			}
		}
	}

	private static final class BufferPlane extends Image.Plane {
		private final ByteBuffer buffer;
		private final int rowStride;
		private final int pixelStride;

		BufferPlane(ByteBuffer buffer, int rowStride, int pixelStride) {
			this.buffer = buffer;
			this.rowStride = rowStride;
			this.pixelStride = pixelStride;
		}

		@Override
		public int getRowStride() {
			return rowStride;
		}

		@Override
		public int getPixelStride() {
			return pixelStride;
		}

		@Override
		public ByteBuffer getBuffer() {
			return buffer;
		}
	}
}
