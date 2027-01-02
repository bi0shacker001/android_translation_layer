/*
 * SPDX-License-Identifier: Apache-2.0
 * Public Android API contract: AOSP android-15.0.0_r1,
 * core/java/android/window/.
 */
package android.window;

public interface OnBackInvokedDispatcher {
	int PRIORITY_DEFAULT = 0;
	int PRIORITY_OVERLAY = 1000000;

	void registerOnBackInvokedCallback(int priority, OnBackInvokedCallback callback);
	void unregisterOnBackInvokedCallback(OnBackInvokedCallback callback);
}
