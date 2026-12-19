#include <gtk/gtk.h>
#include <jni.h>
#include <stdlib.h>
#include <string.h>

#include "../defines.h"
#include "../util.h"
#include "../generated_headers/android_atl_ATLPermissions.h"

/* The permission prompt (tracker mytop-project/tracker#1007, U1): a small window, modal to
 * the app's window, with the three answers stacked full width so it fits a phone and a desktop. */

#define ALLOW 0
#define ONLY_THIS_TIME 1
#define DENY 2

extern GtkWindow *window;

static void send_answer(GtkWindow *dialog, int choice, gboolean closed)
{
	if (g_object_get_data(G_OBJECT(dialog), "answered"))
		return;
	g_object_set_data(G_OBJECT(dialog), "answered", GINT_TO_POINTER(1));
	int id = GPOINTER_TO_INT(g_object_get_data(G_OBJECT(dialog), "prompt-id"));
	JNIEnv *env = get_jni_env();
	J__ATLPermissions__onPromptAnswer(env, id, choice, closed ? JNI_TRUE : JNI_FALSE);
	if ((*env)->ExceptionCheck(env))
		(*env)->ExceptionDescribe(env);
}

static void button_clicked(GtkButton *button, GtkWindow *dialog)
{
	int choice = GPOINTER_TO_INT(g_object_get_data(G_OBJECT(button), "choice"));
	send_answer(dialog, choice, FALSE);
	gtk_window_destroy(dialog);
}

/* Closing the prompt (window close or Escape) counts as "Don't allow" for this run only. */
static gboolean close_request(GtkWindow *dialog, gpointer user_data)
{
	send_answer(dialog, DENY, TRUE);
	return FALSE;
}

static GtkWidget *answer_button(GtkWindow *dialog, const char *text, int choice)
{
	GtkWidget *button = gtk_button_new_with_label(text);
	gtk_widget_set_hexpand(button, TRUE);
	g_object_set_data(G_OBJECT(button), "choice", GINT_TO_POINTER(choice));
	g_signal_connect(button, "clicked", G_CALLBACK(button_clicked), dialog);
	return button;
}

JNIEXPORT void JNICALL Java_android_atl_ATLPermissions_nativePrompt(JNIEnv *env, jclass cls, jstring title_jstr, jstring body_jstr, jint id)
{
	const char *title = (*env)->GetStringUTFChars(env, title_jstr, NULL);
	const char *body = (*env)->GetStringUTFChars(env, body_jstr, NULL);

	GtkWindow *dialog = GTK_WINDOW(gtk_window_new());
	gtk_window_set_title(dialog, "Permission");
	gtk_window_set_modal(dialog, TRUE);
	gtk_window_set_resizable(dialog, FALSE);
	gtk_window_set_default_size(dialog, 360, -1);
	if (window)
		gtk_window_set_transient_for(dialog, window);
	g_object_set_data(G_OBJECT(dialog), "prompt-id", GINT_TO_POINTER(id));

	GtkWidget *box = gtk_box_new(GTK_ORIENTATION_VERTICAL, 12);
	gtk_widget_set_margin_top(box, 24);
	gtk_widget_set_margin_bottom(box, 24);
	gtk_widget_set_margin_start(box, 24);
	gtk_widget_set_margin_end(box, 24);

	GtkWidget *heading = gtk_label_new(NULL);
	char *markup = g_markup_printf_escaped("<span size=\"large\" weight=\"bold\">%s</span>", title);
	gtk_label_set_markup(GTK_LABEL(heading), markup);
	g_free(markup);
	gtk_label_set_wrap(GTK_LABEL(heading), TRUE);
	gtk_label_set_max_width_chars(GTK_LABEL(heading), 36);
	gtk_label_set_xalign(GTK_LABEL(heading), 0);
	gtk_box_append(GTK_BOX(box), heading);

	GtkWidget *detail = gtk_label_new(body);
	gtk_label_set_wrap(GTK_LABEL(detail), TRUE);
	gtk_label_set_max_width_chars(GTK_LABEL(detail), 36);
	gtk_label_set_xalign(GTK_LABEL(detail), 0);
	gtk_box_append(GTK_BOX(box), detail);

	GtkWidget *buttons = gtk_box_new(GTK_ORIENTATION_VERTICAL, 6);
	gtk_widget_set_margin_top(buttons, 12);
	GtkWidget *allow = answer_button(dialog, "Allow", ALLOW);
	gtk_widget_add_css_class(allow, "suggested-action");
	gtk_box_append(GTK_BOX(buttons), allow);
	gtk_box_append(GTK_BOX(buttons), answer_button(dialog, "Only this time", ONLY_THIS_TIME));
	gtk_box_append(GTK_BOX(buttons), answer_button(dialog, "Don't allow", DENY));
	gtk_box_append(GTK_BOX(box), buttons);
	gtk_window_set_child(dialog, box);

	GtkEventController *keys = gtk_shortcut_controller_new();
	gtk_shortcut_controller_add_shortcut(GTK_SHORTCUT_CONTROLLER(keys),
		gtk_shortcut_new(gtk_keyval_trigger_new(GDK_KEY_Escape, 0), gtk_named_action_new("window.close")));
	gtk_widget_add_controller(GTK_WIDGET(dialog), keys);
	g_signal_connect(dialog, "close-request", G_CALLBACK(close_request), NULL);

	gtk_window_present(dialog);

	(*env)->ReleaseStringUTFChars(env, title_jstr, title);
	(*env)->ReleaseStringUTFChars(env, body_jstr, body);
}

/* Turns on an ATL_UGLY_ENABLE_* switch in this process after the person allowed that group. */
JNIEXPORT void JNICALL Java_android_atl_ATLPermissions_nativeEnableSwitch(JNIEnv *env, jclass cls, jstring name_jstr)
{
	const char *name = (*env)->GetStringUTFChars(env, name_jstr, NULL);
	if (g_str_has_prefix(name, "ATL_UGLY_ENABLE_"))
		setenv(name, "1", 1);
	(*env)->ReleaseStringUTFChars(env, name_jstr, name);
}
