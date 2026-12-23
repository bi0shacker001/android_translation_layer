/*
 * Game controllers for Android apps (tracker #1019, piece P7).
 *
 * libmanette finds the pads, applies the SDL mapping database and reports
 * buttons, sticks and the d-pad on the GLib main context.  This file turns
 * those into Android input: each pad becomes an InputDevice with
 * SOURCE_GAMEPAD | SOURCE_JOYSTICK, buttons become KeyEvents and sticks,
 * triggers and the hat become MotionEvents, delivered to the focused window.
 *
 * Set ATL_DISABLE_GAMEPAD=1 to turn all of this off.
 */
#ifndef ATL_INPUT_GAMEPAD_H
#define ATL_INPUT_GAMEPAD_H

#include <jni.h>
#include <stdbool.h>

/* Android axis ids used for gamepads (android.view.MotionEvent.AXIS_*) */
#define ATL_AXIS_X        0
#define ATL_AXIS_Y        1
#define ATL_AXIS_Z        11
#define ATL_AXIS_RX       12
#define ATL_AXIS_RY       13
#define ATL_AXIS_RZ       14
#define ATL_AXIS_HAT_X    15
#define ATL_AXIS_HAT_Y    16
#define ATL_AXIS_LTRIGGER 17
#define ATL_AXIS_RTRIGGER 18
#define ATL_AXIS_GAS      22
#define ATL_AXIS_BRAKE    23
#define ATL_AXIS_COUNT    48

/* Starts the libmanette monitor once; safe to call any number of times. */
void atl_gamepad_start(void);

/* Pure mapping helpers, kept separate so they can be unit tested. */
int atl_gamepad_android_keycode(unsigned int linux_button);
int atl_gamepad_android_axis(unsigned int linux_axis, bool *is_trigger);
float atl_gamepad_trigger_value(double manette_value);

/* JNI entry points (declared in InputDevice.java) */
JNIEXPORT void JNICALL Java_android_view_InputDevice_nativeGamepadStart(JNIEnv *env, jclass clazz);
JNIEXPORT jboolean JNICALL Java_android_view_InputDevice_nativeGamepadRumble(JNIEnv *env, jclass clazz, jint device_id, jfloat strong, jfloat weak, jint milliseconds);

#endif
