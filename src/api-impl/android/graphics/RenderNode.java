/*
 * SPDX-License-Identifier: Apache-2.0
 * Android API contract: AOSP android-15.0.0_r1,
 * graphics/java/android/graphics/RenderNode.java.
 * ATL adapter uses its existing GSK-backed hidden RenderNode implementation.
 */
package android.graphics;

/** A recorded display list and independent layout/translation properties. */
public final class RenderNode {
	private final android.view.RenderNode delegate = android.view.RenderNode.create(null, null);
	private RecordingCanvas recording;
	private boolean recorded;

	public RenderNode(String name) {}

	public boolean setPosition(int left, int top, int right, int bottom) {
		return delegate.setLeftTopRightBottom(left, top, right, bottom);
	}

	public int getLeft() { return delegate.getLeft(); }
	public int getTop() { return delegate.getTop(); }
	public int getRight() { return delegate.getRight(); }
	public int getBottom() { return delegate.getBottom(); }
	public int getWidth() { return getRight() - getLeft(); }
	public int getHeight() { return getBottom() - getTop(); }

	public boolean offsetLeftAndRight(int offset) { return delegate.offsetLeftAndRight(offset); }
	public boolean offsetTopAndBottom(int offset) { return delegate.offsetTopAndBottom(offset); }

	public float getTranslationX() { return delegate.getTranslationX(); }
	public float getTranslationY() { return delegate.getTranslationY(); }
	public boolean setTranslationX(float value) { return delegate.setTranslationX(value); }
	public boolean setTranslationY(float value) { return delegate.setTranslationY(value); }

	public boolean hasDisplayList() { return recorded; }

	public RecordingCanvas beginRecording() {
		return beginRecording(getWidth(), getHeight());
	}

	public RecordingCanvas beginRecording(int width, int height) {
		if (recording != null)
			throw new IllegalStateException("A recording is already in progress");
		if (width < 0 || height < 0)
			throw new IllegalArgumentException("Negative recording size");
		recording = delegate.startPublicRecording(width, height);
		return recording;
	}

	public void endRecording() {
		if (recording == null)
			throw new IllegalStateException("No recording in progress");
		delegate.end(recording);
		recording = null;
		recorded = true;
	}

	public void discardDisplayList() {
		if (recording != null)
			throw new IllegalStateException("Recording in progress");
		delegate.discardDisplayList();
		recorded = false;
	}

	/** ATL compositor bridge. @hide */
	public android.view.RenderNode getLegacyRenderNode() {
		return delegate;
	}
}
