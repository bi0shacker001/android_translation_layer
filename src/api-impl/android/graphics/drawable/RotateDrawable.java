package android.graphics.drawable;

import android.content.res.Resources;

/**
 * Inflates and draws its child. The rotation itself is not applied yet: a layout that uses a
 * rotate drawable loads, and shows the drawable upright.
 */
public class RotateDrawable extends DrawableWrapper {

	private float fromDegrees = 0f;
	private float toDegrees = 360f;
	private float pivotX = 0.5f;
	private float pivotY = 0.5f;
	private boolean pivotXRelative = true;
	private boolean pivotYRelative = true;

	public RotateDrawable() {
		super(new RotateState(null, null), null);
	}

	public void setFromDegrees(float degrees) {
		fromDegrees = degrees;
	}

	public float getFromDegrees() {
		return fromDegrees;
	}

	public void setToDegrees(float degrees) {
		toDegrees = degrees;
	}

	public float getToDegrees() {
		return toDegrees;
	}

	public void setPivotX(float pivotX) {
		this.pivotX = pivotX;
	}

	public float getPivotX() {
		return pivotX;
	}

	public void setPivotY(float pivotY) {
		this.pivotY = pivotY;
	}

	public float getPivotY() {
		return pivotY;
	}

	public void setPivotXRelative(boolean relative) {
		pivotXRelative = relative;
	}

	public boolean isPivotXRelative() {
		return pivotXRelative;
	}

	public void setPivotYRelative(boolean relative) {
		pivotYRelative = relative;
	}

	public boolean isPivotYRelative() {
		return pivotYRelative;
	}

	static final class RotateState extends DrawableWrapper.DrawableWrapperState {

		RotateState(DrawableWrapperState orig, Resources res) {
			super(orig, res);
		}

		@Override
		public Drawable newDrawable(Resources res) {
			return new RotateDrawable();
		}
	}
}
