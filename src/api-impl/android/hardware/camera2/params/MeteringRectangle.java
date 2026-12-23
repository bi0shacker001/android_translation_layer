// SPDX-License-Identifier: GPL-3.0-only
package android.hardware.camera2.params;

import android.graphics.Point;
import android.graphics.Rect;
import android.util.Size;

public final class MeteringRectangle {
	public static final int METERING_WEIGHT_MIN = 0;
	public static final int METERING_WEIGHT_MAX = 1000;
	public static final int METERING_WEIGHT_DONT_CARE = 0;

	private final int x, y, width, height, weight;

	public MeteringRectangle(int x, int y, int width, int height, int meteringWeight) {
		this.x = x;
		this.y = y;
		this.width = width;
		this.height = height;
		this.weight = meteringWeight;
	}

	public MeteringRectangle(Point xy, Size dimensions, int meteringWeight) {
		this(xy.x, xy.y, dimensions.getWidth(), dimensions.getHeight(), meteringWeight);
	}

	public MeteringRectangle(Rect rect, int meteringWeight) {
		this(rect.left, rect.top, rect.width(), rect.height(), meteringWeight);
	}

	public int getX() {
		return x;
	}

	public int getY() {
		return y;
	}

	public int getWidth() {
		return width;
	}

	public int getHeight() {
		return height;
	}

	public int getMeteringWeight() {
		return weight;
	}

	public Point getUpperLeftPoint() {
		return new Point(x, y);
	}

	public Size getSize() {
		return new Size(width, height);
	}

	public Rect getRect() {
		return new Rect(x, y, x + width, y + height);
	}

	@Override
	public boolean equals(Object o) {
		if (!(o instanceof MeteringRectangle))
			return false;
		MeteringRectangle m = (MeteringRectangle)o;
		return x == m.x && y == m.y && width == m.width && height == m.height && weight == m.weight;
	}

	@Override
	public int hashCode() {
		return ((((x * 31) + y) * 31 + width) * 31 + height) * 31 + weight;
	}
}
