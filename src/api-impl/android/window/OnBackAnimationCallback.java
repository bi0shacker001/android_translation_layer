/*
 * SPDX-License-Identifier: Apache-2.0
 * Public Android API contract: AOSP android-15.0.0_r1,
 * core/java/android/window/.
 */
package android.window;

/** Gesture progress is optional; ATL's committed native back invokes onBackInvoked. */
public interface OnBackAnimationCallback extends OnBackInvokedCallback {
	default void onBackStarted(BackEvent event) {}
	default void onBackProgressed(BackEvent event) {}
	default void onBackCancelled() {}
}
