/*
 * Game controllers for Android apps (tracker #1019, piece P7).
 * See gamepad.h for the overview.
 */
#include <linux/input-event-codes.h>
#include <stdlib.h>
#include <string.h>

#include <gtk/gtk.h>
#include <libmanette.h>

#include "../defines.h"
#include "../util.h"
#include "../widgets/WrapperWidget.h"

#include "gamepad.h"

#define LOG_TAG "ATLGamepad"

/* android.view.KeyEvent */
#define KEYCODE_DPAD_UP        19
#define KEYCODE_DPAD_DOWN      20
#define KEYCODE_DPAD_LEFT      21
#define KEYCODE_DPAD_RIGHT     22
#define KEYCODE_BUTTON_A       96
#define KEYCODE_BUTTON_B       97
#define KEYCODE_BUTTON_C       98
#define KEYCODE_BUTTON_X       99
#define KEYCODE_BUTTON_Y       100
#define KEYCODE_BUTTON_Z       101
#define KEYCODE_BUTTON_L1      102
#define KEYCODE_BUTTON_R1      103
#define KEYCODE_BUTTON_L2      104
#define KEYCODE_BUTTON_R2      105
#define KEYCODE_BUTTON_THUMBL  106
#define KEYCODE_BUTTON_THUMBR  107
#define KEYCODE_BUTTON_START   108
#define KEYCODE_BUTTON_SELECT  109
#define KEYCODE_BUTTON_MODE    110
#define KEYCODE_BUTTON_1       188
#define KEYCODE_BUTTON_16      203
#define KEY_ACTION_DOWN 0
#define KEY_ACTION_UP   1

/* First id handed out to a pad. 0 is ATL's default pointer device, 1 is what
 * touch MotionEvents report and -1 is the virtual keyboard. Ids are never
 * reused within one process, as on Android. */
#define FIRST_DEVICE_ID 16

typedef struct {
	ManetteDevice *device;
	int id;
	float axes[ATL_AXIS_COUNT];
	/* d-pad held state as reported by mapped buttons, for the hat axes */
	bool dpad_up, dpad_down, dpad_left, dpad_right;
} Pad;

static ManetteMonitor *monitor = NULL;
static GHashTable *pads = NULL; /* ManetteDevice* -> Pad* */
static int next_device_id = FIRST_DEVICE_ID;
static bool started = false;
static guint start_attempts = 0;

/* ---- mapping (pure functions) ---- */

int atl_gamepad_android_keycode(unsigned int button)
{
	switch (button) {
		/* positional names: libmanette maps SDL "x" to BTN_WEST and "y" to BTN_NORTH,
		 * which is where Android puts BUTTON_X and BUTTON_Y */
		case BTN_SOUTH: return KEYCODE_BUTTON_A;
		case BTN_EAST: return KEYCODE_BUTTON_B;
		case BTN_WEST: return KEYCODE_BUTTON_X;
		case BTN_NORTH: return KEYCODE_BUTTON_Y;
		case BTN_C: return KEYCODE_BUTTON_C;
		case BTN_Z: return KEYCODE_BUTTON_Z;
		case BTN_TL: return KEYCODE_BUTTON_L1;
		case BTN_TR: return KEYCODE_BUTTON_R1;
		case BTN_TL2: return KEYCODE_BUTTON_L2;
		case BTN_TR2: return KEYCODE_BUTTON_R2;
		case BTN_THUMBL: return KEYCODE_BUTTON_THUMBL;
		case BTN_THUMBR: return KEYCODE_BUTTON_THUMBR;
		case BTN_START: return KEYCODE_BUTTON_START;
		case BTN_SELECT: return KEYCODE_BUTTON_SELECT;
		case BTN_MODE: return KEYCODE_BUTTON_MODE;
		case BTN_DPAD_UP: return KEYCODE_DPAD_UP;
		case BTN_DPAD_DOWN: return KEYCODE_DPAD_DOWN;
		case BTN_DPAD_LEFT: return KEYCODE_DPAD_LEFT;
		case BTN_DPAD_RIGHT: return KEYCODE_DPAD_RIGHT;
		default:
			/* generic joystick buttons (BTN_TRIGGER, BTN_THUMB, ...) and paddles */
			if (button >= BTN_JOYSTICK && button < BTN_JOYSTICK + 16)
				return KEYCODE_BUTTON_1 + (button - BTN_JOYSTICK);
			if (button >= BTN_TRIGGER_HAPPY && button < BTN_TRIGGER_HAPPY + 16)
				return KEYCODE_BUTTON_1 + (button - BTN_TRIGGER_HAPPY);
			return -1;
	}
}

/* Android's standard gamepad layout: left stick X/Y, right stick Z/RZ. */
int atl_gamepad_android_axis(unsigned int axis, bool *is_trigger)
{
	*is_trigger = false;
	switch (axis) {
		case ABS_X: return ATL_AXIS_X;
		case ABS_Y: return ATL_AXIS_Y;
		case ABS_RX: return ATL_AXIS_Z;
		case ABS_RY: return ATL_AXIS_RZ;
		case ABS_Z:
			*is_trigger = true;
			return ATL_AXIS_LTRIGGER;
		case ABS_RZ:
			*is_trigger = true;
			return ATL_AXIS_RTRIGGER;
		case ABS_GAS:
			*is_trigger = true;
			return ATL_AXIS_RTRIGGER;
		case ABS_BRAKE:
			*is_trigger = true;
			return ATL_AXIS_LTRIGGER;
		case ABS_HAT0X: return ATL_AXIS_HAT_X;
		case ABS_HAT0Y: return ATL_AXIS_HAT_Y;
		default: return -1;
	}
}

/* libmanette scales every absolute axis to -1..1 from the device's own range,
 * so a trigger at rest reads -1. Android wants 0..1. */
float atl_gamepad_trigger_value(double v)
{
	float t = (float)((v + 1.0) / 2.0);
	if (t < 0.f)
		t = 0.f;
	if (t > 1.f)
		t = 1.f;
	return t;
}

/* ---- delivery to Java ---- */

/* The View that should get the event: the focused widget of the active
 * window, walked up to the nearest Android view; if nothing has focus, the
 * window's top view. NULL (drop the event) when no ATL window is active,
 * because Android only delivers input to the focused window. */
static GtkWidget *find_wrapper_down(GtkWidget *widget)
{
	if (!widget)
		return NULL;
	if (WRAPPER_IS_WIDGET(widget) && WRAPPER_WIDGET(widget)->jobj)
		return widget;
	for (GtkWidget *child = gtk_widget_get_first_child(widget); child; child = gtk_widget_get_next_sibling(child)) {
		GtkWidget *found = find_wrapper_down(child);
		if (found)
			return found;
	}
	return NULL;
}

static jobject target_view(JNIEnv *env)
{
	GtkWindow *active = NULL;
	GList *toplevels = gtk_window_list_toplevels();
	for (GList *l = toplevels; l; l = l->next) {
		if (gtk_window_is_active(GTK_WINDOW(l->data)) && gtk_widget_get_visible(GTK_WIDGET(l->data))) {
			active = GTK_WINDOW(l->data);
			break;
		}
	}
	g_list_free(toplevels);
	if (!active)
		return NULL;

	GtkWidget *widget = gtk_root_get_focus(GTK_ROOT(active));
	while (widget && !(WRAPPER_IS_WIDGET(widget) && WRAPPER_WIDGET(widget)->jobj))
		widget = gtk_widget_get_parent(widget);
	if (!widget)
		widget = find_wrapper_down(gtk_window_get_child(active));
	if (!widget)
		return NULL;

	jobject view = (*env)->NewLocalRef(env, WRAPPER_WIDGET(widget)->jobj);
	return view; /* NULL if the weak ref was cleared */
}

static void check_exception(JNIEnv *env)
{
	if ((*env)->ExceptionCheck(env))
		(*env)->ExceptionDescribe(env);
}

static jlong now_ms(void)
{
	return g_get_monotonic_time() / 1000;
}

static void send_key(Pad *pad, int keycode, unsigned int scancode, bool down)
{
	JNIEnv *env = get_jni_env();
	jobject view = target_view(env);
	if (!view)
		return;
	J__InputManager__atlGamepadKey(env, view, pad->id, down ? KEY_ACTION_DOWN : KEY_ACTION_UP, keycode, scancode, now_ms());
	check_exception(env);
	(*env)->DeleteLocalRef(env, view);
}

static void send_motion(Pad *pad)
{
	JNIEnv *env = get_jni_env();
	jobject view = target_view(env);
	if (!view)
		return;
	jfloatArray axes = (*env)->NewFloatArray(env, ATL_AXIS_COUNT);
	(*env)->SetFloatArrayRegion(env, axes, 0, ATL_AXIS_COUNT, pad->axes);
	J__InputManager__atlGamepadMotion(env, view, pad->id, axes, now_ms());
	check_exception(env);
	(*env)->DeleteLocalRef(env, axes);
	(*env)->DeleteLocalRef(env, view);
}

static void update_hat_from_dpad(Pad *pad)
{
	pad->axes[ATL_AXIS_HAT_X] = (pad->dpad_right ? 1.f : 0.f) - (pad->dpad_left ? 1.f : 0.f);
	pad->axes[ATL_AXIS_HAT_Y] = (pad->dpad_down ? 1.f : 0.f) - (pad->dpad_up ? 1.f : 0.f);
}

/* ---- libmanette signal handlers ---- */

static void on_button(ManetteDevice *device, ManetteEvent *event, gboolean pressed)
{
	Pad *pad = g_hash_table_lookup(pads, device);
	guint16 button;
	if (!pad || !manette_event_get_button(event, &button))
		return;

	/* The d-pad is reported as the hat axes, like real Android pads; the
	 * Java side turns hat changes an app ignores into DPAD key events. */
	bool *dpad = NULL;
	switch (button) {
		case BTN_DPAD_UP: dpad = &pad->dpad_up; break;
		case BTN_DPAD_DOWN: dpad = &pad->dpad_down; break;
		case BTN_DPAD_LEFT: dpad = &pad->dpad_left; break;
		case BTN_DPAD_RIGHT: dpad = &pad->dpad_right; break;
	}
	if (dpad) {
		*dpad = pressed;
		update_hat_from_dpad(pad);
		send_motion(pad);
		return;
	}

	int keycode = atl_gamepad_android_keycode(button);
	if (keycode < 0)
		return;

	/* Mapped triggers arrive as buttons; keep the trigger axes in step so
	 * apps that read AXIS_LTRIGGER / AXIS_BRAKE see them too. */
	if (button == BTN_TL2 || button == BTN_TR2) {
		float v = pressed ? 1.f : 0.f;
		if (button == BTN_TL2)
			pad->axes[ATL_AXIS_LTRIGGER] = pad->axes[ATL_AXIS_BRAKE] = v;
		else
			pad->axes[ATL_AXIS_RTRIGGER] = pad->axes[ATL_AXIS_GAS] = v;
		send_key(pad, keycode, button, pressed);
		send_motion(pad);
		return;
	}

	send_key(pad, keycode, button, pressed);
}

static void on_button_press(ManetteDevice *device, ManetteEvent *event, gpointer user_data)
{
	on_button(device, event, TRUE);
}

static void on_button_release(ManetteDevice *device, ManetteEvent *event, gpointer user_data)
{
	on_button(device, event, FALSE);
}

static void on_absolute(ManetteDevice *device, ManetteEvent *event, gpointer user_data)
{
	Pad *pad = g_hash_table_lookup(pads, device);
	guint16 axis;
	gdouble value;
	bool is_trigger;
	if (!pad || !manette_event_get_absolute(event, &axis, &value))
		return;

	int android_axis = atl_gamepad_android_axis(axis, &is_trigger);
	if (android_axis < 0)
		return;

	float v = is_trigger ? atl_gamepad_trigger_value(value) : (float)CLAMP(value, -1.0, 1.0);
	if (pad->axes[android_axis] == v)
		return;
	pad->axes[android_axis] = v;
	/* Android reports triggers on both axis pairs for older apps */
	if (android_axis == ATL_AXIS_LTRIGGER)
		pad->axes[ATL_AXIS_BRAKE] = v;
	else if (android_axis == ATL_AXIS_RTRIGGER)
		pad->axes[ATL_AXIS_GAS] = v;
	send_motion(pad);
}

static void on_hat(ManetteDevice *device, ManetteEvent *event, gpointer user_data)
{
	Pad *pad = g_hash_table_lookup(pads, device);
	guint16 axis;
	gint8 value;
	bool is_trigger;
	if (!pad || !manette_event_get_hat(event, &axis, &value))
		return;

	int android_axis = atl_gamepad_android_axis(axis, &is_trigger);
	if (android_axis != ATL_AXIS_HAT_X && android_axis != ATL_AXIS_HAT_Y)
		return;
	float v = value < 0 ? -1.f : (value > 0 ? 1.f : 0.f);
	if (pad->axes[android_axis] == v)
		return;
	pad->axes[android_axis] = v;
	send_motion(pad);
}

/* "045e" style vendor and product from an SDL GUID
 * (bus16 crc16 vendor16 0 product16 0 version16 0, little endian hex). */
static int guid_word(const char *guid, int byte_offset)
{
	if (!guid || strlen(guid) < 32)
		return 0;
	char hex[5] = {guid[byte_offset * 2 + 2], guid[byte_offset * 2 + 3], guid[byte_offset * 2], guid[byte_offset * 2 + 1], 0};
	return (int)strtol(hex, NULL, 16);
}

static void add_pad(ManetteDevice *device)
{
	if (g_hash_table_contains(pads, device))
		return;

	JNIEnv *env = get_jni_env();
	Pad *pad = g_new0(Pad, 1);
	pad->device = g_object_ref(device);
	pad->id = next_device_id++;
	g_hash_table_insert(pads, device, pad);

	g_signal_connect(device, "button-press-event", G_CALLBACK(on_button_press), NULL);
	g_signal_connect(device, "button-release-event", G_CALLBACK(on_button_release), NULL);
	g_signal_connect(device, "absolute-axis-event", G_CALLBACK(on_absolute), NULL);
	g_signal_connect(device, "hat-axis-event", G_CALLBACK(on_hat), NULL);

	const char *name = manette_device_get_name(device);
	const char *guid = manette_device_get_guid(device);
	android_log_printf(ANDROID_LOG_INFO, LOG_TAG, "gamepad %d connected: %s (%s)\n", pad->id, name ? name : "?", guid ? guid : "?");

	jstring jname = _JSTRING(name ? name : "Gamepad");
	jstring jdescriptor = _JSTRING(guid ? guid : "");
	J__InputDevice__atlGamepadAdded(env, pad->id, jname, jdescriptor, guid_word(guid, 4), guid_word(guid, 8),
	                                 manette_device_has_rumble(device));
	check_exception(env);
	(*env)->DeleteLocalRef(env, jname);
	(*env)->DeleteLocalRef(env, jdescriptor);
}

static void remove_pad(ManetteDevice *device)
{
	Pad *pad = g_hash_table_lookup(pads, device);
	if (!pad)
		return;
	JNIEnv *env = get_jni_env();
	android_log_printf(ANDROID_LOG_INFO, LOG_TAG, "gamepad %d disconnected\n", pad->id);
	g_signal_handlers_disconnect_by_func(device, G_CALLBACK(on_button_press), NULL);
	g_signal_handlers_disconnect_by_func(device, G_CALLBACK(on_button_release), NULL);
	g_signal_handlers_disconnect_by_func(device, G_CALLBACK(on_absolute), NULL);
	g_signal_handlers_disconnect_by_func(device, G_CALLBACK(on_hat), NULL);
	int id = pad->id;
	g_hash_table_remove(pads, device);
	J__InputDevice__atlGamepadRemoved(env, id);
	check_exception(env);
}

static void pad_free(gpointer data)
{
	Pad *pad = data;
	g_object_unref(pad->device);
	g_free(pad);
}

static void on_device_connected(ManetteMonitor *m, ManetteDevice *device, gpointer user_data)
{
	add_pad(device);
}

static void on_device_disconnected(ManetteMonitor *m, ManetteDevice *device, gpointer user_data)
{
	remove_pad(device);
}

/* ---- start-up ---- */

static gboolean start_when_ready(gpointer user_data)
{
	if (started)
		return G_SOURCE_REMOVE;
	/* The JVM is created during GApplication activation; CLI-only runs never
	 * create one, so give up after about 30 s. */
	JNIEnv *env = NULL;
	if (!jvm || (*jvm)->GetEnv(jvm, (void **)&env, JNI_VERSION_1_6) != JNI_OK || !env) {
		if (++start_attempts > 150)
			return G_SOURCE_REMOVE;
		return G_SOURCE_CONTINUE;
	}
	atl_gamepad_start();
	return G_SOURCE_REMOVE;
}

void atl_gamepad_start(void)
{
	if (started || getenv("ATL_DISABLE_GAMEPAD"))
		return;
	started = true;

	pads = g_hash_table_new_full(g_direct_hash, g_direct_equal, NULL, pad_free);
	monitor = manette_monitor_new();
	g_signal_connect(monitor, "device-connected", G_CALLBACK(on_device_connected), NULL);
	g_signal_connect(monitor, "device-disconnected", G_CALLBACK(on_device_disconnected), NULL);

	ManetteMonitorIter *iter = manette_monitor_iterate(monitor);
	ManetteDevice *device;
	while (manette_monitor_iter_next(iter, &device))
		add_pad(device);
	manette_monitor_iter_free(iter);
}

/* Runs when the library is loaded: wait for the main loop and the JVM, so
 * pads work even in apps that never touch InputManager. */
__attribute__((constructor)) static void gamepad_schedule_start(void)
{
	if (getenv("ATL_DISABLE_GAMEPAD"))
		return;
	g_timeout_add(200, start_when_ready, NULL);
}

/* ---- JNI ---- */

JNIEXPORT void JNICALL Java_android_view_InputDevice_nativeGamepadStart(JNIEnv *env, jclass clazz)
{
	atl_gamepad_start();
}

typedef struct {
	int id;
	guint16 strong, weak, ms;
	gboolean result;
} RumbleRequest;

static gboolean do_rumble(gpointer data)
{
	RumbleRequest *r = data;
	if (!pads)
		return G_SOURCE_REMOVE;
	GHashTableIter it;
	gpointer key, value;
	g_hash_table_iter_init(&it, pads);
	while (g_hash_table_iter_next(&it, &key, &value)) {
		Pad *pad = value;
		if (pad->id == r->id && manette_device_has_rumble(pad->device)) {
			r->result = manette_device_rumble(pad->device, r->strong, r->weak, r->ms);
			break;
		}
	}
	return G_SOURCE_REMOVE;
}

static guint16 magnitude(float f)
{
	if (f <= 0.f)
		return 0;
	if (f >= 1.f)
		return G_MAXUINT16;
	return (guint16)(f * G_MAXUINT16);
}

/* Vibrator calls may come from any thread; libmanette is used only on the main context. */
JNIEXPORT jboolean JNICALL Java_android_view_InputDevice_nativeGamepadRumble(JNIEnv *env, jclass clazz, jint device_id, jfloat strong, jfloat weak, jint milliseconds)
{
	RumbleRequest *r = g_new0(RumbleRequest, 1);
	r->id = device_id;
	r->strong = magnitude(strong);
	r->weak = magnitude(weak);
	r->ms = (guint16)CLAMP(milliseconds, 0, G_MAXUINT16);
	if (g_main_context_is_owner(g_main_context_default())) {
		do_rumble(r);
		jboolean ret = r->result;
		g_free(r);
		return ret;
	}
	g_main_context_invoke_full(g_main_context_default(), G_PRIORITY_DEFAULT, do_rumble, r, g_free);
	return JNI_TRUE; /* queued; the result isn't known on this thread */
}
