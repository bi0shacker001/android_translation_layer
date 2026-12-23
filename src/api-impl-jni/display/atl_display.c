// SPDX-License-Identifier: GPL-3.0-only
// ATL display, windows and tablet mode (tracker#1019 P9).
//
// Watches the app's GtkWindow and tells android.view.Display when its size, maximized or
// fullscreen state, monitor rotation, refresh rate or the desktop's tablet mode changes.
// Display turns that into an Android configuration change. Tablet mode is read from
// KWin's org.kde.KWin.TabletModeManager, which both KDE and Lavender's compositor serve.
// Display can ask for a content box (letterboxing an app locked to the other orientation),
// picture-in-picture, and an FPS readout in the title.
//
// Test switches: ATL_TABLET_MODE=0|1 replaces the desktop's tablet mode;
// ATL_DISPLAY_ROTATION=0|1|2|3 replaces the detected rotation (Surface.ROTATION_*).

#include <stdlib.h>
#include <string.h>

#include "../defines.h"
#include "../util.h"

#include "atl_display.h"

#define DEBOUNCE_MS 80

struct atl_display {
	GtkWindow *window;
	GdkSurface *surface;
	GdkMonitor *monitor;
	guint debounce_id;

	GDBusProxy *tablet_proxy;
	gboolean tablet_mode;
	gboolean tablet_overridden;
	int rotation_override; // -1: detect

	int extra_w, extra_h; // window size minus the content area (title bar, borders)
	int avail_w, avail_h; // content area before any box
	int box_w, box_h;     // 0: fill

	gboolean pip;
	gint64 pip_since;
	int saved_w, saved_h;
	gboolean saved_maximized, saved_fullscreen;

	char *title_suffix;
};

static jclass display_class = NULL;
static jmethodID on_state_changed = NULL;
static GtkCssProvider *letterbox_css = NULL;

static struct atl_display *get_state(GtkWindow *window)
{
	return window ? g_object_get_data(G_OBJECT(window), "atl-display") : NULL;
}

static int monitor_rotation(GdkMonitor *monitor)
{
	if (!monitor)
		return 0;
	GdkRectangle geometry;
	gdk_monitor_get_geometry(monitor, &geometry);
	int width_mm = gdk_monitor_get_width_mm(monitor);
	int height_mm = gdk_monitor_get_height_mm(monitor);
	if (width_mm <= 0 || height_mm <= 0 || geometry.width == geometry.height || width_mm == height_mm)
		return 0;
	// the panel's physical shape is its natural orientation; the logical geometry is how it is shown now.
	// GDK does not say which way it turned, so a quarter turn is always reported as ROTATION_90.
	gboolean natural_landscape = width_mm > height_mm;
	gboolean now_landscape = geometry.width > geometry.height;
	return natural_landscape == now_landscape ? 0 : 1;
}

static gboolean emit_update(gpointer user_data)
{
	struct atl_display *d = user_data;
	d->debounce_id = 0;

	GtkWidget *window = GTK_WIDGET(d->window);
	int ww = gtk_widget_get_width(window);
	int wh = gtk_widget_get_height(window);
	if (ww <= 0 || wh <= 0)
		return G_SOURCE_REMOVE; // not laid out yet; the surface's first layout brings us back

	GtkWidget *child = gtk_window_get_child(d->window);
	if (child && d->box_w == 0) {
		int cw = gtk_widget_get_width(child);
		int ch = gtk_widget_get_height(child);
		if (cw > 0 && ch > 0) {
			d->extra_w = MAX(ww - cw, 0);
			d->extra_h = MAX(wh - ch, 0);
		}
	}
	d->avail_w = MAX(ww - d->extra_w, 1);
	d->avail_h = MAX(wh - d->extra_h, 1);

	gboolean maximized = FALSE, fullscreen = FALSE;
	if (d->surface && GDK_IS_TOPLEVEL(d->surface)) {
		GdkToplevelState state = gdk_toplevel_get_state(GDK_TOPLEVEL(d->surface));
		maximized = (state & GDK_TOPLEVEL_STATE_MAXIMIZED) != 0;
		fullscreen = (state & GDK_TOPLEVEL_STATE_FULLSCREEN) != 0;
	}
	// the person enlarged a picture-in-picture window: it is a normal window again
	// (ignored for a moment after entering, while the compositor is still un-maximizing it)
	if (d->pip && (maximized || fullscreen) && g_get_monotonic_time() - d->pip_since > G_USEC_PER_SEC)
		d->pip = FALSE;

	int rotation = d->rotation_override >= 0 ? d->rotation_override : monitor_rotation(d->monitor);
	float refresh = 0;
	if (d->monitor)
		refresh = gdk_monitor_get_refresh_rate(d->monitor) / 1000.0f;
	if (refresh <= 0)
		refresh = 60;

	JNIEnv *env = get_jni_env();
	if (!display_class || !env)
		return G_SOURCE_REMOVE;
	(*env)->CallStaticVoidMethod(env, display_class, on_state_changed, _INTPTR(d->window),
	                             d->avail_w, d->avail_h, maximized, fullscreen, d->pip,
	                             rotation, d->tablet_mode, refresh);
	if ((*env)->ExceptionCheck(env)) {
		(*env)->ExceptionDescribe(env);
		(*env)->ExceptionClear(env);
	}
	return G_SOURCE_REMOVE;
}

static void schedule_update(struct atl_display *d)
{
	if (!d->debounce_id)
		d->debounce_id = g_timeout_add(DEBOUNCE_MS, emit_update, d);
}

static void on_changed(gpointer instance, gpointer unused, gpointer user_data)
{
	schedule_update(user_data);
}

static void watch_monitor(struct atl_display *d, GdkMonitor *monitor)
{
	if (d->monitor == monitor)
		return;
	if (d->monitor)
		g_signal_handlers_disconnect_by_data(d->monitor, d);
	d->monitor = monitor;
	if (monitor) {
		g_signal_connect(monitor, "notify::geometry", G_CALLBACK(on_changed), d);
		g_signal_connect(monitor, "notify::refresh-rate", G_CALLBACK(on_changed), d);
		g_signal_connect(monitor, "notify::width-mm", G_CALLBACK(on_changed), d);
	}
	schedule_update(d);
}

static void on_enter_monitor(GdkSurface *surface, GdkMonitor *monitor, gpointer user_data)
{
	watch_monitor(user_data, monitor);
}

static void on_layout(GdkSurface *surface, int width, int height, gpointer user_data)
{
	schedule_update(user_data);
}

static void hook_surface(struct atl_display *d)
{
	GdkSurface *surface = gtk_native_get_surface(GTK_NATIVE(d->window));
	if (!surface || surface == d->surface)
		return;
	d->surface = surface;
	g_signal_connect(surface, "layout", G_CALLBACK(on_layout), d);
	g_signal_connect(surface, "enter-monitor", G_CALLBACK(on_enter_monitor), d);
	if (GDK_IS_TOPLEVEL(surface))
		g_signal_connect(surface, "notify::state", G_CALLBACK(on_changed), d);
	watch_monitor(d, gdk_display_get_monitor_at_surface(gdk_surface_get_display(surface), surface));
}

static void on_realize(GtkWidget *widget, gpointer user_data)
{
	hook_surface(user_data);
}

static void read_tablet_mode(struct atl_display *d)
{
	gboolean tablet = FALSE;
	GVariant *value = g_dbus_proxy_get_cached_property(d->tablet_proxy, "tabletMode");
	if (value) {
		if (g_variant_is_of_type(value, G_VARIANT_TYPE_BOOLEAN))
			tablet = g_variant_get_boolean(value);
		g_variant_unref(value);
	}
	if (tablet != d->tablet_mode) {
		d->tablet_mode = tablet;
		schedule_update(d);
	}
}

static void on_tablet_properties(GDBusProxy *proxy, GVariant *changed, GStrv invalidated, gpointer user_data)
{
	read_tablet_mode(user_data);
}

static void on_tablet_owner(GObject *proxy, GParamSpec *pspec, gpointer user_data)
{
	read_tablet_mode(user_data); // KWin (re)started or went away
}

static void tablet_proxy_ready(GObject *source, GAsyncResult *res, gpointer user_data)
{
	GtkWindow *window = user_data;
	GDBusProxy *proxy = g_dbus_proxy_new_for_bus_finish(res, NULL);
	struct atl_display *d = get_state(window);
	g_object_unref(window);
	if (!proxy)
		return; // no session bus: tablet mode stays off
	if (!d) {
		g_object_unref(proxy);
		return;
	}
	d->tablet_proxy = proxy;
	g_signal_connect(proxy, "g-properties-changed", G_CALLBACK(on_tablet_properties), d);
	g_signal_connect(proxy, "notify::g-name-owner", G_CALLBACK(on_tablet_owner), d);
	read_tablet_mode(d);
}

static void free_state(gpointer data)
{
	struct atl_display *d = data;
	if (d->debounce_id)
		g_source_remove(d->debounce_id);
	if (d->tablet_proxy) {
		g_signal_handlers_disconnect_by_data(d->tablet_proxy, d);
		g_object_unref(d->tablet_proxy);
	}
	if (d->monitor)
		g_signal_handlers_disconnect_by_data(d->monitor, d);
	if (d->surface)
		g_signal_handlers_disconnect_by_data(d->surface, d);
	g_free(d->title_suffix);
	g_free(d);
}

void atl_display_attach(JNIEnv *env, GtkWindow *window)
{
	if (!GTK_IS_WINDOW(window) || get_state(window))
		return;

	if (!display_class) {
		jclass klass = (*env)->FindClass(env, "android/view/Display");
		if (!klass) {
			(*env)->ExceptionClear(env);
			return;
		}
		display_class = (*env)->NewGlobalRef(env, klass);
		on_state_changed = (*env)->GetStaticMethodID(env, display_class, "onWindowStateChanged", "(JIIZZZIZF)V");
		if (!on_state_changed) {
			(*env)->ExceptionClear(env);
			display_class = NULL;
			return;
		}
	}
	if (!letterbox_css) {
		letterbox_css = gtk_css_provider_new();
		gtk_css_provider_load_from_string(letterbox_css, "window.ATL-letterbox { background: black; }");
		gtk_style_context_add_provider_for_display(gdk_display_get_default(), GTK_STYLE_PROVIDER(letterbox_css),
		                                           GTK_STYLE_PROVIDER_PRIORITY_APPLICATION);
	}

	struct atl_display *d = g_new0(struct atl_display, 1);
	d->window = window;
	d->rotation_override = -1;
	g_object_set_data_full(G_OBJECT(window), "atl-display", d, free_state);

	const char *rotation_env = getenv("ATL_DISPLAY_ROTATION");
	if (rotation_env && *rotation_env)
		d->rotation_override = CLAMP(atoi(rotation_env), 0, 3);

	const char *tablet_env = getenv("ATL_TABLET_MODE");
	if (tablet_env && *tablet_env) {
		d->tablet_overridden = TRUE;
		d->tablet_mode = !strcmp(tablet_env, "1") || !strcmp(tablet_env, "true");
	} else {
		g_dbus_proxy_new_for_bus(G_BUS_TYPE_SESSION, G_DBUS_PROXY_FLAGS_DO_NOT_AUTO_START, NULL,
		                         "org.kde.KWin", "/org/kde/KWin", "org.kde.KWin.TabletModeManager",
		                         NULL, tablet_proxy_ready, g_object_ref(window));
	}

	if (gtk_widget_get_realized(GTK_WIDGET(window)))
		hook_surface(d);
	g_signal_connect(window, "realize", G_CALLBACK(on_realize), d);
	schedule_update(d);
}

static void apply_box(struct atl_display *d)
{
	GtkWidget *child = gtk_window_get_child(d->window);
	if (!child)
		return;
	int mx = 0, my = 0;
	if (d->box_w > 0 && d->box_h > 0) {
		mx = MAX(d->avail_w - d->box_w, 0);
		my = MAX(d->avail_h - d->box_h, 0);
	}
	gtk_widget_set_margin_start(child, mx / 2);
	gtk_widget_set_margin_end(child, mx - mx / 2);
	gtk_widget_set_margin_top(child, my / 2);
	gtk_widget_set_margin_bottom(child, my - my / 2);
	if (mx || my)
		gtk_widget_add_css_class(GTK_WIDGET(d->window), "ATL-letterbox");
	else
		gtk_widget_remove_css_class(GTK_WIDGET(d->window), "ATL-letterbox");
}

JNIEXPORT void JNICALL Java_android_view_Display_native_1set_1content_1box(JNIEnv *env, jclass klass, jlong window, jint width, jint height)
{
	struct atl_display *d = get_state(GTK_WINDOW(_PTR(window)));
	if (!d)
		return;
	if (width >= d->avail_w && height >= d->avail_h)
		width = height = 0;
	if (d->box_w == width && d->box_h == height)
		return;
	d->box_w = width;
	d->box_h = height;
	apply_box(d);
}

JNIEXPORT void JNICALL Java_android_view_Display_native_1set_1pip(JNIEnv *env, jclass klass, jlong window, jboolean on, jint num, jint den)
{
	GtkWindow *gtk_window = GTK_WINDOW(_PTR(window));
	struct atl_display *d = get_state(gtk_window);
	if (!d || d->pip == !!on)
		return;

	if (on) {
		d->saved_w = gtk_widget_get_width(GTK_WIDGET(gtk_window));
		d->saved_h = gtk_widget_get_height(GTK_WIDGET(gtk_window));
		d->saved_maximized = gtk_window_is_maximized(gtk_window);
		d->saved_fullscreen = gtk_window_is_fullscreen(gtk_window);
		if (num <= 0 || den <= 0) {
			num = 16;
			den = 9;
		}
		int width = 320;
		if (d->monitor) {
			GdkRectangle geometry;
			gdk_monitor_get_geometry(d->monitor, &geometry);
			width = MAX(geometry.width / 4, 240);
		}
		int height = MAX(width * den / num, 120);
		if (height > width * 2) { // tall content: keep the window small
			height = width * 2;
			width = height * num / den;
		}
		d->pip = TRUE;
		d->pip_since = g_get_monotonic_time();
		gtk_window_unfullscreen(gtk_window);
		gtk_window_unmaximize(gtk_window);
		gtk_window_set_default_size(gtk_window, width, height);
	} else {
		d->pip = FALSE;
		if (d->saved_w > 0 && d->saved_h > 0)
			gtk_window_set_default_size(gtk_window, d->saved_w, d->saved_h);
		if (d->saved_maximized)
			gtk_window_maximize(gtk_window);
		if (d->saved_fullscreen)
			gtk_window_fullscreen(gtk_window);
	}
	schedule_update(d);
}

const char *atl_display_title_suffix(GtkWindow *window)
{
	struct atl_display *d = get_state(window);
	return d ? d->title_suffix : NULL;
}

JNIEXPORT void JNICALL Java_android_view_Display_native_1set_1fps(JNIEnv *env, jclass klass, jlong window, jint fps)
{
	GtkWindow *gtk_window = GTK_WINDOW(_PTR(window));
	struct atl_display *d = get_state(gtk_window);
	if (!d)
		return;
	g_free(d->title_suffix);
	d->title_suffix = fps >= 0 ? g_strdup_printf(" (%d FPS)", fps) : NULL;
	const char *base = g_object_get_data(G_OBJECT(gtk_window), "atl-base-title");
	char *title = g_strconcat(base ? base : "", d->title_suffix ? d->title_suffix : "", NULL);
	gtk_window_set_title(gtk_window, title);
	g_free(title);
}
