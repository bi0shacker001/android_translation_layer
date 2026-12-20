package android.graphics.drawable;

import android.content.res.Resources;

/**
 * Inflates and draws its child. The rotation itself is not applied yet: a layout that uses a
 * rotate drawable loads, and shows the drawable upright.
 */
public class RotateDrawable extends DrawableWrapper {

	public RotateDrawable() {
		super(new RotateState(null, null), null);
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
