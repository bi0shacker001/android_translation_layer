package android.view.accessibility;

import java.lang.CharSequence;

public class AccessibilityNodeInfo {
	public static final class AccessibilityAction {
		public static final AccessibilityAction ACTION_CONTEXT_CLICK = new AccessibilityAction(
		    com.android.internal.R.id.accessibilityActionContextClick, null);
		public static final AccessibilityAction ACTION_SET_PROGRESS = new AccessibilityAction(
		    com.android.internal.R.id.accessibilityActionSetProgress, null);
		public static final AccessibilityAction ACTION_SHOW_ON_SCREEN = new AccessibilityAction(
		    com.android.internal.R.id.accessibilityActionShowOnScreen, null);
		public static final AccessibilityAction ACTION_SCROLL_TO_POSITION = new AccessibilityAction(
		    com.android.internal.R.id.accessibilityActionScrollToPosition, null);
		public static final AccessibilityAction ACTION_SCROLL_UP = new AccessibilityAction(
		    com.android.internal.R.id.accessibilityActionScrollUp, null);
		public static final AccessibilityAction ACTION_SCROLL_LEFT = new AccessibilityAction(
		    com.android.internal.R.id.accessibilityActionScrollLeft, null);
		public static final AccessibilityAction ACTION_SCROLL_RIGHT = new AccessibilityAction(
		    com.android.internal.R.id.accessibilityActionScrollRight, null);
		public static final AccessibilityAction ACTION_SCROLL_DOWN = new AccessibilityAction(
		    com.android.internal.R.id.accessibilityActionScrollDown, null);
		public static final AccessibilityAction ACTION_PAGE_UP = new AccessibilityAction(
		    com.android.internal.R.id.accessibilityActionPageUp, null);
		public static final AccessibilityAction ACTION_PAGE_DOWN = new AccessibilityAction(
		    com.android.internal.R.id.accessibilityActionPageDown, null);
		public static final AccessibilityAction ACTION_PAGE_LEFT = new AccessibilityAction(
		    com.android.internal.R.id.accessibilityActionPageLeft, null);
		public static final AccessibilityAction ACTION_PAGE_RIGHT = new AccessibilityAction(
		    com.android.internal.R.id.accessibilityActionPageRight, null);
		public static final AccessibilityAction ACTION_MOVE_WINDOW = new AccessibilityAction(
		    com.android.internal.R.id.accessibilityActionMoveWindow, null);
		public static final AccessibilityAction ACTION_SHOW_TOOLTIP = new AccessibilityAction(
		    com.android.internal.R.id.accessibilityActionShowTooltip, null);
		public static final AccessibilityAction ACTION_HIDE_TOOLTIP = new AccessibilityAction(
		    com.android.internal.R.id.accessibilityActionHideTooltip, null);
		public static final AccessibilityAction ACTION_PRESS_AND_HOLD = new AccessibilityAction(
		    com.android.internal.R.id.accessibilityActionPressAndHold, null);

		private final int actionId;
		private final CharSequence label;

		public AccessibilityAction(int actionId, CharSequence label) {
			this.actionId = actionId;
			this.label = label;
		}

		public int getId() { return actionId; }

		public CharSequence getLabel() { return label; }

		@Override
		public int hashCode() { return actionId; }

		@Override
		public boolean equals(Object other) {
			return other instanceof AccessibilityAction
			        && actionId == ((AccessibilityAction) other).actionId;
		}
	}

	public class RangeInfo {
		public static final int RANGE_TYPE_INT = 0;
		public static final int RANGE_TYPE_FLOAT = 1;
		public static final int RANGE_TYPE_PERCENT = 2;
	}

	public static AccessibilityNodeInfo obtain() { return null; }

	public void setClassName(CharSequence className) {}

	public void addAction(int action) {}

	public void setCheckable(boolean checkable) {}

	public void setChecked(boolean checked) {}

	public void setClickable(boolean clickable) {}

	public void setContentDescription(CharSequence description) {}

	public void setEditable(boolean editable) {}

	public void setEnabled(boolean enabled) {}

	public void setFocusable(boolean focusable) {}

	public void setFocused(boolean focused) {}

	public void setScrollable(boolean scrollable) {}

	public void setVisibleToUser(boolean visible) {}

	public void setTextSelection(int start, int end) {}

	public void setRangeInfo(RangeInfo info) {}
}
