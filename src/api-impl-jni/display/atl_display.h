// SPDX-License-Identifier: GPL-3.0-only
// ATL display, windows and tablet mode (tracker#1019 P9).
#ifndef ATL_DISPLAY_H
#define ATL_DISPLAY_H

#include <gtk/gtk.h>
#include <jni.h>

/* Start watching a GtkWindow (size, maximized/fullscreen, monitor rotation, refresh rate,
 * tablet mode) and report changes to android.view.Display.onWindowStateChanged.
 * Safe to call more than once for the same window. */
void atl_display_attach(JNIEnv *env, GtkWindow *window);

/* Text shown after the window title while the FPS counter is on, or NULL. */
const char *atl_display_title_suffix(GtkWindow *window);

JNIEXPORT void JNICALL Java_android_view_Display_native_1set_1content_1box(JNIEnv *env, jclass klass, jlong window, jint width, jint height);
JNIEXPORT void JNICALL Java_android_view_Display_native_1set_1pip(JNIEnv *env, jclass klass, jlong window, jboolean on, jint num, jint den);
JNIEXPORT void JNICALL Java_android_view_Display_native_1set_1fps(JNIEnv *env, jclass klass, jlong window, jint fps);

#endif
