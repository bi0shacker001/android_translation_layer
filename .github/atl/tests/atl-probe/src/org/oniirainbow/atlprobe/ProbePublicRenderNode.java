// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import android.graphics.RecordingCanvas;
import android.graphics.RenderNode;

/** Portable API-29 display-list contract, no hidden Android APIs. */
final class ProbePublicRenderNode {
	private ProbePublicRenderNode() {}

	static View visual(Context context) {
		return new View(context) {
			private RenderNode child;
			private RenderNode parent;
			@Override
			protected void onDraw(Canvas canvas) {
				if (!canvas.isHardwareAccelerated())
					return;
				if (parent == null) {
					child = new RenderNode("visible-child");
					child.setPosition(35, 15, 95, 55);
					RecordingCanvas childCanvas = child.beginRecording();
					childCanvas.drawColor(0xffe52d88);
					child.endRecording();
					parent = new RenderNode("visible-parent");
					parent.setPosition(0, 0, 120, 70);
					RecordingCanvas parentCanvas = parent.beginRecording();
					Paint paint = new Paint();
					paint.setColor(0xff224466);
					parentCanvas.drawRect(0, 0, 120, 70, paint);
					parentCanvas.drawRenderNode(child);
					parent.endRecording();
				}
				canvas.drawRenderNode(parent);
			}

			@Override
			protected void onDetachedFromWindow() {
				if (parent != null) {
					parent.discardDisplayList();
					child.discardDisplayList();
					parent = null;
					child = null;
				}
				super.onDetachedFromWindow();
			}
		};
	}

	static boolean check() {
		RenderNode node = new RenderNode("portable");
		if (node.hasDisplayList())
			return false;
		node.setPosition(30, 70, 130, 120);
		node.setTranslationX(3f);
		node.setTranslationY(-8f);
		node.offsetLeftAndRight(5);
		node.offsetTopAndBottom(10);
		if (node.getLeft() != 35 || node.getTop() != 80 || node.getRight() != 135
				|| node.getBottom() != 130 || node.getTranslationX() != 3f
				|| node.getTranslationY() != -8f || node.getWidth() != 100 || node.getHeight() != 50)
			return false;
		RecordingCanvas canvas = node.beginRecording();
		if (canvas.getWidth() != 100 || canvas.getHeight() != 50 || !canvas.isHardwareAccelerated())
			return false;
		try {
			node.beginRecording();
			return false;
		} catch (IllegalStateException expected) {}
		canvas.drawColor(0xff224466);
		node.endRecording();
		if (!node.hasDisplayList())
			return false;
		RenderNode parent = new RenderNode("parent");
		parent.setPosition(0, 0, 200, 200);
		RecordingCanvas parentCanvas = parent.beginRecording(200, 200);
		parentCanvas.drawRenderNode(node);
		parent.endRecording();
		if (!parent.hasDisplayList())
			return false;
		try {
			new Canvas().drawRenderNode(node);
			return false;
		} catch (IllegalArgumentException expected) {}
		parent.discardDisplayList();
		node.discardDisplayList();
		if (node.hasDisplayList() || parent.hasDisplayList())
			return false;
		try {
			node.endRecording();
			return false;
		} catch (IllegalStateException expected) {
			return true;
		}
	}
}
