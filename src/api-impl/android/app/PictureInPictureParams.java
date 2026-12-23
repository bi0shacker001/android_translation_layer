// SPDX-License-Identifier: GPL-3.0-only
// tracker#1019 P9: picture-in-picture parameters. ATL uses the aspect ratio to size the small window.
package android.app;

import android.graphics.Rect;
import android.util.Rational;
import java.util.List;

public final class PictureInPictureParams {

	private Rational aspectRatio;
	private Rect sourceRectHint;
	private boolean autoEnter;
	private boolean seamlessResize = true;
	private CharSequence title;
	private CharSequence subtitle;

	private PictureInPictureParams() {}

	public Rational getAspectRatio() { return aspectRatio; }
	public Rational getExpandedAspectRatio() { return null; }
	public Rect getSourceRectHint() { return sourceRectHint; }
	public List<?> getActions() { return java.util.Collections.emptyList(); }
	public CharSequence getTitle() { return title; }
	public CharSequence getSubtitle() { return subtitle; }
	public boolean isAutoEnterEnabled() { return autoEnter; }
	public boolean isSeamlessResizeEnabled() { return seamlessResize; }

	public static class Builder {
		private final PictureInPictureParams params = new PictureInPictureParams();

		public Builder() {}
		public Builder(PictureInPictureParams original) {
			if (original != null) {
				params.aspectRatio = original.aspectRatio;
				params.sourceRectHint = original.sourceRectHint;
				params.autoEnter = original.autoEnter;
				params.seamlessResize = original.seamlessResize;
				params.title = original.title;
				params.subtitle = original.subtitle;
			}
		}

		public Builder setAspectRatio(Rational aspectRatio) { params.aspectRatio = aspectRatio; return this; }
		public Builder setExpandedAspectRatio(Rational aspectRatio) { return this; }
		public Builder setActions(List<?> actions) { return this; }
		public Builder setSourceRectHint(Rect launchBounds) { params.sourceRectHint = launchBounds; return this; }
		public Builder setAutoEnterEnabled(boolean autoEnterEnabled) { params.autoEnter = autoEnterEnabled; return this; }
		public Builder setSeamlessResizeEnabled(boolean seamlessResizeEnabled) { params.seamlessResize = seamlessResizeEnabled; return this; }
		public Builder setTitle(CharSequence title) { params.title = title; return this; }
		public Builder setSubtitle(CharSequence subtitle) { params.subtitle = subtitle; return this; }
		public PictureInPictureParams build() { return new Builder(params).params; }
	}
}
