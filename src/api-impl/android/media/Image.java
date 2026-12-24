// SPDX-License-Identifier: GPL-3.0-only
package android.media;

import android.graphics.Rect;
import java.nio.ByteBuffer;

/** A frame from an ImageReader (tracker #1019, P8: camera frames). */
public abstract class Image implements AutoCloseable {
	protected Image() {}

	public abstract int getFormat();

	public abstract int getWidth();

	public abstract int getHeight();

	public abstract long getTimestamp();

	public void setTimestamp(long timestamp) {}

	public int getDataSpace() {
		return 0;
	}

	public Rect getCropRect() {
		return new Rect(0, 0, getWidth(), getHeight());
	}

	public void setCropRect(Rect cropRect) {}

	public abstract Plane[] getPlanes();

	@Override
	public abstract void close();

	public static abstract class Plane {
		protected Plane() {}

		public abstract int getRowStride();

		public abstract int getPixelStride();

		public abstract ByteBuffer getBuffer();
	}
}
