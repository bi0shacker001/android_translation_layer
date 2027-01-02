/*
 * SPDX-License-Identifier: Apache-2.0
 * Android API contract: AOSP android-15.0.0_r1,
 * graphics/java/android/graphics/RecordingCanvas.java.
 */
package android.graphics;

import android.atl.GskCanvas;

/** A hardware-accelerated canvas recording to a real GSK snapshot. */
public final class RecordingCanvas extends GskCanvas {
	private final int width;
	private final int height;
	/** ATL child recording callback. @hide */
	public interface ChildRecorder {
		void add(RecordingCanvas canvas, android.view.RenderNode node);
	}

	private final ChildRecorder addChild;

	/** ATL display-list recording bridge. @hide */
	public RecordingCanvas(long snapshot, int width, int height,
	                       ChildRecorder addChild) {
		super(snapshot);
		this.width = width;
		this.height = height;
		this.addChild = addChild;
	}

	@Override
	public int getWidth() { return width; }

	@Override
	public int getHeight() { return height; }

	@Override
	public void drawPaint(Paint paint) {
		drawRect(0, 0, width, height, paint);
	}

	@Override
	public void drawRenderNode(android.view.RenderNode node) {
		addChild.add(this, node);
	}
}
