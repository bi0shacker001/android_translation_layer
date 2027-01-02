// SPDX-License-Identifier: GPL-3.0-only
package org.oniirainbow.atlprobe;

import java.lang.reflect.Method;

/** Exercises the hidden RenderNode position API used by Compose on older Android versions. */
final class ProbeRenderNode {
	static String check() throws ReflectiveOperationException {
		Class<?> type = Class.forName("android.view.RenderNode");
		Object node = type.getMethod("create", String.class, Class.forName("android.view.View"))
				.invoke(null, "bounds-probe", null);
		Method bounds = type.getMethod("setLeftTopRightBottom", int.class, int.class, int.class, int.class);
		Method tx = type.getMethod("setTranslationX", float.class);
		Method ty = type.getMethod("setTranslationY", float.class);

		// Initial placement changes size AND both coordinates.
		if (!(Boolean) bounds.invoke(node, 30, 70, 130, 120))
			return "FAIL:initial bounds not reported changed";
		String failure = expectBounds(type, node, 30, 70, 130, 120);
		if (failure != null)
			return failure;
		// Same-size movement changes both coordinates in a single call.
		if (!(Boolean) bounds.invoke(node, 45, 90, 145, 140))
			return "FAIL:same-size move not reported changed";
		if ((Boolean) bounds.invoke(node, 45, 90, 145, 140))
			return "FAIL:unchanged bounds reported changed";
		failure = expectBounds(type, node, 45, 90, 145, 140);
		if (failure != null)
			return failure;

		tx.invoke(node, 3f);
		ty.invoke(node, -8f);
		type.getMethod("offsetLeftAndRight", int.class).invoke(node, -5);
		type.getMethod("offsetTopAndBottom", int.class).invoke(node, 12);
		failure = expectBounds(type, node, 40, 102, 140, 152);
		if (failure != null)
			return failure;
		if (((Float) type.getMethod("getTranslationX").invoke(node)) != 3f ||
				((Float) type.getMethod("getTranslationY").invoke(node)) != -8f)
			return "FAIL:layout offsets overwrote property translation";

		return "initial placement, movement, no-op and independent layout/translation passed";
	}

	private static String expectBounds(Class<?> type, Object node, int left, int top, int right, int bottom)
			throws ReflectiveOperationException {
		int actualLeft = (Integer) type.getMethod("getLeft").invoke(node);
		int actualTop = (Integer) type.getMethod("getTop").invoke(node);
		int actualRight = (Integer) type.getMethod("getRight").invoke(node);
		int actualBottom = (Integer) type.getMethod("getBottom").invoke(node);
		if (actualLeft != left || actualTop != top || actualRight != right || actualBottom != bottom)
			return "FAIL:expected " + left + "," + top + "," + right + "," + bottom
					+ " but got " + actualLeft + "," + actualTop + "," + actualRight + "," + actualBottom;
		return null;
	}
}
