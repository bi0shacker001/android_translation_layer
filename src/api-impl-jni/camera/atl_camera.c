/* SPDX-License-Identifier: GPL-3.0-only */
/* Camera backend over the XDG camera portal and PipeWire. See atl_camera.h. */

#include <errno.h>
#include <inttypes.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#include <gio/gio.h>
#include <glib.h>
#include <gtk/gtk.h>

#include "atl_camera.h"

#ifdef ATL_HAS_PIPEWIRE

#include <libportal/portal.h>
#include <pipewire/pipewire.h>
#include <spa/param/buffers.h>
#include <spa/param/video/format-utils.h>
#include <spa/param/video/mjpg-utils.h>
#include <spa/param/video/raw-utils.h>
#include <spa/pod/builder.h>
#include <spa/utils/result.h>

#include <libavcodec/avcodec.h>
#include <libavutil/imgutils.h>
#include <libswscale/swscale.h>

#include "../widgets/android_view_SurfaceView.h"

#define LOG_PREFIX "ATL camera: "

/* ---------------------------------------------------------------- connection */

enum backend_choice {
	BACKEND_AUTO,
	BACKEND_PORTAL,
	BACKEND_PIPEWIRE,
	BACKEND_NONE,
};

static GMutex state_lock; /* guards the connection fields and the list cache */
static bool pw_initialized;
static struct pw_thread_loop *loop;
static struct pw_context *context;
static struct pw_core *core;
static struct spa_hook core_listener;
static bool core_failed;
static int pending_seq;
static bool round_done;

static struct atl_camera_info *cache;
static int cache_count;
static gint64 cache_time;

static enum backend_choice backend_choice(void)
{
	const char *e = getenv("ATL_CAMERA_BACKEND");
	if (!e || !*e || !strcmp(e, "auto"))
		return BACKEND_AUTO;
	if (!strcmp(e, "portal"))
		return BACKEND_PORTAL;
	if (!strcmp(e, "pipewire"))
		return BACKEND_PIPEWIRE;
	if (!strcmp(e, "none"))
		return BACKEND_NONE;
	fprintf(stderr, LOG_PREFIX "unknown ATL_CAMERA_BACKEND=%s, using auto\n", e);
	return BACKEND_AUTO;
}

/* True when xdg-desktop-portal answers for its Camera interface. */
static bool portal_has_camera_interface(void)
{
	GError *error = NULL;
	GDBusConnection *bus = g_bus_get_sync(G_BUS_TYPE_SESSION, NULL, &error);
	if (!bus) {
		g_clear_error(&error);
		return false;
	}
	GVariant *reply = g_dbus_connection_call_sync(bus, "org.freedesktop.portal.Desktop", "/org/freedesktop/portal/desktop",
	                                              "org.freedesktop.DBus.Properties", "Get",
	                                              g_variant_new("(ss)", "org.freedesktop.portal.Camera", "version"),
	                                              G_VARIANT_TYPE("(v)"), G_DBUS_CALL_FLAGS_NONE, 3000, NULL, &error);
	g_object_unref(bus);
	if (!reply) {
		g_clear_error(&error);
		return false;
	}
	g_variant_unref(reply);
	return true;
}

struct access_wait {
	GMainLoop *main_loop;
	gboolean granted;
};

static void on_access_camera(GObject *source, GAsyncResult *result, gpointer data)
{
	struct access_wait *wait = data;
	GError *error = NULL;
	wait->granted = xdp_portal_access_camera_finish(XDP_PORTAL(source), result, &error);
	if (error) {
		fprintf(stderr, LOG_PREFIX "camera portal refused access: %s\n", error->message);
		g_error_free(error);
	}
	g_main_loop_quit(wait->main_loop);
}

/*
 * Asks the camera portal for access and returns a PipeWire remote fd, or -1.
 * *state says why when it fails. Runs a private main context so it works from any thread.
 */
static int portal_camera_fd(bool may_prompt, enum atl_camera_state *state)
{
	int fd = -1;
	GError *error = NULL;
	GMainContext *ctx = g_main_context_new();
	g_main_context_push_thread_default(ctx);

	XdpPortal *portal = xdp_portal_initable_new(&error);
	if (!portal) {
		fprintf(stderr, LOG_PREFIX "cannot reach the portal: %s\n", error ? error->message : "unknown error");
		g_clear_error(&error);
		*state = ATL_CAMERA_STATE_NONE;
		goto out;
	}
	if (!xdp_portal_is_camera_present(portal)) {
		*state = ATL_CAMERA_STATE_NONE;
		goto out;
	}
	if (!may_prompt) {
		*state = ATL_CAMERA_STATE_NEEDS_ACCESS;
		goto out;
	}
	struct access_wait wait = {g_main_loop_new(ctx, FALSE), FALSE};
	xdp_portal_access_camera(portal, NULL, XDP_CAMERA_FLAG_NONE, NULL, on_access_camera, &wait);
	g_main_loop_run(wait.main_loop);
	g_main_loop_unref(wait.main_loop);
	if (!wait.granted) {
		*state = ATL_CAMERA_STATE_DENIED;
		goto out;
	}
	fd = xdp_portal_open_pipewire_remote_for_camera(portal);
	*state = fd >= 0 ? ATL_CAMERA_STATE_READY : ATL_CAMERA_STATE_NONE;
	if (fd < 0)
		fprintf(stderr, LOG_PREFIX "the portal gave no PipeWire remote\n");
out:
	if (portal)
		g_object_unref(portal);
	g_main_context_pop_thread_default(ctx);
	g_main_context_unref(ctx);
	return fd;
}

static void on_core_done(void *data, uint32_t id, int seq)
{
	if (id == PW_ID_CORE && seq == pending_seq) {
		round_done = true;
		pw_thread_loop_signal(loop, false);
	}
}

static void on_core_error(void *data, uint32_t id, int seq, int res, const char *message)
{
	fprintf(stderr, LOG_PREFIX "PipeWire error on %u: %s (%d)\n", id, message, res);
	if (id == PW_ID_CORE && res == -EPIPE) {
		core_failed = true;
		pw_thread_loop_signal(loop, false);
	}
}

static const struct pw_core_events core_events = {
	PW_VERSION_CORE_EVENTS,
	.done = on_core_done,
	.error = on_core_error,
};

/* loop locked; waits for the server to process everything sent so far */
static void roundtrip(void)
{
	round_done = false;
	pending_seq = pw_core_sync(core, PW_ID_CORE, pending_seq);
	while (!round_done && !core_failed) {
		if (pw_thread_loop_timed_wait(loop, 3) != 0) {
			fprintf(stderr, LOG_PREFIX "PipeWire did not answer in 3 s\n");
			break;
		}
	}
}

/* state_lock held */
static void disconnect_core(void)
{
	if (!core)
		return;
	pw_thread_loop_lock(loop);
	spa_hook_remove(&core_listener);
	pw_core_disconnect(core);
	core = NULL;
	core_failed = false;
	pw_thread_loop_unlock(loop);
}

/* state_lock held. Connects to PipeWire through the portal or directly. */
static enum atl_camera_state ensure_core(bool may_prompt)
{
	if (core && core_failed)
		disconnect_core();
	if (core)
		return ATL_CAMERA_STATE_READY;

	enum backend_choice choice = backend_choice();
	if (choice == BACKEND_NONE)
		return ATL_CAMERA_STATE_NONE;

	int fd = -1;
	if (choice == BACKEND_PORTAL || (choice == BACKEND_AUTO && portal_has_camera_interface())) {
		enum atl_camera_state state;
		fd = portal_camera_fd(may_prompt, &state);
		if (fd < 0)
			return state;
	}

	if (!pw_initialized) {
		pw_init(NULL, NULL);
		loop = pw_thread_loop_new("atl-camera", NULL);
		context = pw_context_new(pw_thread_loop_get_loop(loop), NULL, 0);
		if (!loop || !context || pw_thread_loop_start(loop) < 0) {
			fprintf(stderr, LOG_PREFIX "cannot start the PipeWire loop\n");
			if (fd >= 0)
				close(fd);
			return ATL_CAMERA_STATE_NONE;
		}
		pw_initialized = true;
	}

	pw_thread_loop_lock(loop);
	core_failed = false;
	core = fd >= 0 ? pw_context_connect_fd(context, fd, NULL, 0) : pw_context_connect(context, NULL, 0);
	if (core)
		pw_core_add_listener(core, &core_listener, &core_events, NULL);
	pw_thread_loop_unlock(loop);
	if (!core) {
		fprintf(stderr, LOG_PREFIX "cannot connect to PipeWire: %s\n", strerror(errno));
		return ATL_CAMERA_STATE_NONE;
	}
	return ATL_CAMERA_STATE_READY;
}

/* ---------------------------------------------------------------- listing */

struct found_node {
	uint32_t id;
	uint64_t serial;
	char name[128];
	char location[16];
	int rotation;
	bool libcamera;
	struct pw_proxy *proxy;
	struct spa_hook listener;
	int n_sizes;
	int sizes[ATL_CAMERA_MAX_SIZES][2];
};

static void add_size(struct found_node *n, int w, int h)
{
	if (w <= 0 || h <= 0 || (w & 1) || (h & 1))
		return;
	for (int i = 0; i < n->n_sizes; i++)
		if (n->sizes[i][0] == w && n->sizes[i][1] == h)
			return;
	if (n->n_sizes < ATL_CAMERA_MAX_SIZES) {
		n->sizes[n->n_sizes][0] = w;
		n->sizes[n->n_sizes][1] = h;
		n->n_sizes++;
	}
}

static const int common_sizes[][2] = {
	{3840, 2160}, {2592, 1944}, {1920, 1080}, {1600, 1200}, {1280, 960}, {1280, 720},
	{1024, 768}, {800, 600}, {640, 480}, {352, 288}, {320, 240}, {176, 144},
};

static void on_node_param(void *data, int seq, uint32_t id, uint32_t index, uint32_t next, const struct spa_pod *param)
{
	struct found_node *n = data;
	uint32_t media_type, media_subtype;
	if (!param || id != SPA_PARAM_EnumFormat)
		return;
	if (spa_format_parse(param, &media_type, &media_subtype) < 0)
		return;
	if (media_type != SPA_MEDIA_TYPE_video ||
	    (media_subtype != SPA_MEDIA_SUBTYPE_raw && media_subtype != SPA_MEDIA_SUBTYPE_mjpg))
		return;
	const struct spa_pod_prop *prop = spa_pod_find_prop(param, NULL, SPA_FORMAT_VIDEO_size);
	if (!prop)
		return;
	uint32_t n_vals, choice;
	const struct spa_pod *val = spa_pod_get_values(&prop->value, &n_vals, &choice);
	if (!val || val->type != SPA_TYPE_Rectangle || n_vals == 0)
		return;
	const struct spa_rectangle *r = SPA_POD_BODY_CONST(val);
	switch (choice) {
		case SPA_CHOICE_None:
			add_size(n, r[0].width, r[0].height);
			break;
		case SPA_CHOICE_Enum:
			for (uint32_t i = n_vals > 1 ? 1 : 0; i < n_vals; i++)
				add_size(n, r[i].width, r[i].height);
			break;
		case SPA_CHOICE_Range:
		case SPA_CHOICE_Step:
			add_size(n, r[0].width, r[0].height);
			if (n_vals >= 3)
				for (size_t i = 0; i < G_N_ELEMENTS(common_sizes); i++)
					if (common_sizes[i][0] >= (int)r[1].width && common_sizes[i][1] >= (int)r[1].height &&
					    common_sizes[i][0] <= (int)r[2].width && common_sizes[i][1] <= (int)r[2].height)
						add_size(n, common_sizes[i][0], common_sizes[i][1]);
			break;
		default:
			break;
	}
}

static const struct pw_node_events node_events = {
	PW_VERSION_NODE_EVENTS,
	.param = on_node_param,
};

static void on_registry_global(void *data, uint32_t id, uint32_t permissions, const char *type, uint32_t version,
                               const struct spa_dict *props)
{
	GPtrArray *nodes = data;
	if (strcmp(type, PW_TYPE_INTERFACE_Node) != 0 || !props)
		return;
	const char *media_class = spa_dict_lookup(props, PW_KEY_MEDIA_CLASS);
	if (!media_class || strcmp(media_class, "Video/Source") != 0)
		return;
	const char *role = spa_dict_lookup(props, PW_KEY_MEDIA_ROLE);
	const char *api = spa_dict_lookup(props, "device.api");
	bool is_libcamera = api && !strcmp(api, "libcamera");
	bool is_camera = (role && !strcmp(role, "Camera")) || is_libcamera || (api && !strcmp(api, "v4l2"));
	if (!is_camera)
		return;

	struct found_node *n = g_new0(struct found_node, 1);
	n->id = id;
	const char *serial = spa_dict_lookup(props, PW_KEY_OBJECT_SERIAL);
	n->serial = serial ? g_ascii_strtoull(serial, NULL, 10) : id;
	const char *name = spa_dict_lookup(props, PW_KEY_NODE_DESCRIPTION);
	if (!name)
		name = spa_dict_lookup(props, PW_KEY_NODE_NICK);
	if (!name)
		name = spa_dict_lookup(props, PW_KEY_NODE_NAME);
	g_strlcpy(n->name, name ? name : "Camera", sizeof(n->name));
	const char *location = spa_dict_lookup(props, "api.libcamera.location");
	g_strlcpy(n->location, location ? location : "", sizeof(n->location));
	const char *rotation = spa_dict_lookup(props, "api.libcamera.rotation");
	n->rotation = rotation ? atoi(rotation) : 0;
	n->libcamera = is_libcamera;
	g_ptr_array_add(nodes, n);
}

static const struct pw_registry_events registry_events = {
	PW_VERSION_REGISTRY_EVENTS,
	.global = on_registry_global,
};

static int compare_sizes(const void *a, const void *b)
{
	const int *x = a, *y = b;
	long area_x = (long)x[0] * x[1], area_y = (long)y[0] * y[1];
	if (area_x != area_y)
		return area_x < area_y ? 1 : -1;
	return y[0] - x[0];
}

static int compare_cameras(const void *a, const void *b)
{
	const struct atl_camera_info *x = a, *y = b;
	if (x->facing != y->facing)
		return x->facing - y->facing; /* back first, like most phones */
	return x->serial < y->serial ? -1 : x->serial > y->serial;
}

/* state_lock held, core connected */
static int enumerate(struct atl_camera_info **out)
{
	GPtrArray *nodes = g_ptr_array_new_with_free_func(g_free);
	struct spa_hook registry_listener;

	pw_thread_loop_lock(loop);
	struct pw_registry *registry = pw_core_get_registry(core, PW_VERSION_REGISTRY, 0);
	spa_zero(registry_listener);
	pw_registry_add_listener(registry, &registry_listener, &registry_events, nodes);
	roundtrip();
	spa_hook_remove(&registry_listener);

	/* libcamera also drives USB cameras, so where it runs its nodes replace the plain V4L2 ones */
	bool have_libcamera = false;
	for (guint i = 0; i < nodes->len; i++)
		have_libcamera |= ((struct found_node *)nodes->pdata[i])->libcamera;
	for (guint i = 0; i < nodes->len;) {
		struct found_node *n = nodes->pdata[i];
		if (have_libcamera && !n->libcamera)
			g_ptr_array_remove_index(nodes, i);
		else
			i++;
	}

	for (guint i = 0; i < nodes->len; i++) {
		struct found_node *n = nodes->pdata[i];
		n->proxy = pw_registry_bind(registry, n->id, PW_TYPE_INTERFACE_Node, PW_VERSION_NODE, 0);
		if (!n->proxy)
			continue;
		spa_zero(n->listener);
		pw_node_add_listener((struct pw_node *)n->proxy, &n->listener, &node_events, n);
		pw_node_enum_params((struct pw_node *)n->proxy, 0, SPA_PARAM_EnumFormat, 0, UINT32_MAX, NULL);
	}
	if (nodes->len)
		roundtrip();
	for (guint i = 0; i < nodes->len; i++) {
		struct found_node *n = nodes->pdata[i];
		if (n->proxy) {
			spa_hook_remove(&n->listener);
			pw_proxy_destroy(n->proxy);
			n->proxy = NULL;
		}
	}
	pw_proxy_destroy((struct pw_proxy *)registry);
	pw_thread_loop_unlock(loop);

	int count = nodes->len;
	struct atl_camera_info *list = g_new0(struct atl_camera_info, MAX(count, 1));
	bool gave_back = false;
	for (int i = 0; i < count; i++) {
		struct found_node *n = nodes->pdata[i];
		struct atl_camera_info *c = &list[i];
		c->serial = n->serial;
		g_strlcpy(c->name, n->name, sizeof(c->name));
		c->orientation = ((n->rotation % 360) + 360) % 360;
		if (!strcmp(n->location, "front"))
			c->facing = ATL_CAMERA_FACING_FRONT;
		else if (!strcmp(n->location, "back")) {
			c->facing = ATL_CAMERA_FACING_BACK;
			gave_back = true;
		} else
			c->facing = -1;
		if (n->n_sizes == 0)
			add_size(n, 640, 480);
		qsort(n->sizes, n->n_sizes, sizeof(n->sizes[0]), compare_sizes);
		c->n_sizes = n->n_sizes;
		memcpy(c->sizes, n->sizes, sizeof(c->sizes));
	}
	/*
	 * A camera with no known location (USB and laptop webcams) counts as the back camera when there
	 * is no other, because Camera.open() and most scanner apps only look for a back camera.
	 */
	for (int i = 0; i < count; i++)
		if (list[i].facing < 0) {
			list[i].facing = gave_back ? ATL_CAMERA_FACING_FRONT : ATL_CAMERA_FACING_BACK;
			gave_back = true;
		}
	qsort(list, count, sizeof(list[0]), compare_cameras);
	for (int i = 0; i < count; i++)
		snprintf(list[i].id, sizeof(list[i].id), "%d", i);

	g_ptr_array_unref(nodes);
	*out = list;
	return count;
}

enum atl_camera_state atl_camera_list(bool may_prompt, struct atl_camera_info **out, int *count)
{
	*out = NULL;
	*count = 0;
	g_mutex_lock(&state_lock);
	enum atl_camera_state state;
	if (cache && g_get_monotonic_time() - cache_time < 2 * G_USEC_PER_SEC) {
		state = ATL_CAMERA_STATE_READY;
	} else {
		state = ensure_core(may_prompt);
		if (state == ATL_CAMERA_STATE_READY) {
			g_free(cache);
			cache_count = enumerate(&cache);
			cache_time = g_get_monotonic_time();
		}
	}
	if (state == ATL_CAMERA_STATE_READY) {
		*count = cache_count;
		*out = g_memdup2(cache, sizeof(struct atl_camera_info) * MAX(cache_count, 1));
		if (cache_count == 0)
			state = ATL_CAMERA_STATE_NONE;
	} else if (state == ATL_CAMERA_STATE_NEEDS_ACCESS) {
		/* The portal reports a camera but only shows details after access: one generic camera. */
		struct atl_camera_info *c = g_new0(struct atl_camera_info, 1);
		g_strlcpy(c->id, "0", sizeof(c->id));
		g_strlcpy(c->name, "Camera", sizeof(c->name));
		c->facing = ATL_CAMERA_FACING_BACK;
		int generic[][2] = {{1280, 720}, {640, 480}, {320, 240}};
		c->n_sizes = G_N_ELEMENTS(generic);
		memcpy(c->sizes, generic, sizeof(generic));
		*out = c;
		*count = 1;
	}
	g_mutex_unlock(&state_lock);
	return state;
}

/* ---------------------------------------------------------------- conversion */

static enum AVPixelFormat av_format_for(uint32_t spa_format, bool *swap_uv)
{
	*swap_uv = false;
	switch (spa_format) {
		case SPA_VIDEO_FORMAT_YUY2: return AV_PIX_FMT_YUYV422;
		case SPA_VIDEO_FORMAT_UYVY: return AV_PIX_FMT_UYVY422;
		case SPA_VIDEO_FORMAT_YVYU: return AV_PIX_FMT_YVYU422;
		case SPA_VIDEO_FORMAT_NV12: return AV_PIX_FMT_NV12;
		case SPA_VIDEO_FORMAT_NV21: return AV_PIX_FMT_NV21;
		case SPA_VIDEO_FORMAT_I420: return AV_PIX_FMT_YUV420P;
		case SPA_VIDEO_FORMAT_YV12: *swap_uv = true; return AV_PIX_FMT_YUV420P;
		case SPA_VIDEO_FORMAT_RGBx: return AV_PIX_FMT_RGB0;
		case SPA_VIDEO_FORMAT_BGRx: return AV_PIX_FMT_BGR0;
		case SPA_VIDEO_FORMAT_xRGB: return AV_PIX_FMT_0RGB;
		case SPA_VIDEO_FORMAT_xBGR: return AV_PIX_FMT_0BGR;
		case SPA_VIDEO_FORMAT_RGBA: return AV_PIX_FMT_RGBA;
		case SPA_VIDEO_FORMAT_BGRA: return AV_PIX_FMT_BGRA;
		case SPA_VIDEO_FORMAT_RGB: return AV_PIX_FMT_RGB24;
		case SPA_VIDEO_FORMAT_BGR: return AV_PIX_FMT_BGR24;
		case SPA_VIDEO_FORMAT_GRAY8: return AV_PIX_FMT_GRAY8;
		default: return AV_PIX_FMT_NONE;
	}
}

static const uint32_t offered_raw_formats[] = {
	SPA_VIDEO_FORMAT_YUY2, SPA_VIDEO_FORMAT_NV12, SPA_VIDEO_FORMAT_I420, SPA_VIDEO_FORMAT_UYVY,
	SPA_VIDEO_FORMAT_YVYU, SPA_VIDEO_FORMAT_NV21, SPA_VIDEO_FORMAT_YV12, SPA_VIDEO_FORMAT_RGBx,
	SPA_VIDEO_FORMAT_BGRx, SPA_VIDEO_FORMAT_xRGB, SPA_VIDEO_FORMAT_xBGR, SPA_VIDEO_FORMAT_RGBA,
	SPA_VIDEO_FORMAT_BGRA, SPA_VIDEO_FORMAT_RGB, SPA_VIDEO_FORMAT_BGR, SPA_VIDEO_FORMAT_GRAY8,
};

struct source_image {
	const uint8_t *data[4];
	int linesize[4];
	enum AVPixelFormat format;
	int width;
	int height;
};

/* Converts src into a newly allocated buffer of format at width x height; returns its length. */
static size_t convert(struct SwsContext **sws, const struct source_image *src, enum AVPixelFormat format,
                      int width, int height, uint8_t **out, uint8_t *dst_data[4], int dst_linesize[4])
{
	*sws = sws_getCachedContext(*sws, src->width, src->height, src->format, width, height, format,
	                            SWS_BILINEAR, NULL, NULL, NULL);
	if (!*sws)
		return 0;
	int size = av_image_get_buffer_size(format, width, height, 1);
	if (size <= 0)
		return 0;
	uint8_t *buf = g_malloc(size);
	av_image_fill_arrays(dst_data, dst_linesize, buf, format, width, height, 1);
	sws_scale(*sws, src->data, src->linesize, 0, src->height, dst_data, dst_linesize);
	*out = buf;
	return size;
}

/* JPEG of src at width x height, quality 1..100. Returns NULL on failure. */
static uint8_t *encode_jpeg(struct SwsContext **sws, const struct source_image *src, int width, int height,
                            int quality, size_t *len)
{
	const AVCodec *codec = avcodec_find_encoder(AV_CODEC_ID_MJPEG);
	if (!codec) {
		fprintf(stderr, LOG_PREFIX "this FFmpeg has no JPEG encoder\n");
		return NULL;
	}
	/* Older FFmpeg wants the full-range "J" format; newer ones take plain 4:2:0 marked full range. */
	enum AVPixelFormat formats[] = {AV_PIX_FMT_YUVJ420P, AV_PIX_FMT_YUV420P};
	uint8_t *result = NULL;
	for (size_t f = 0; f < G_N_ELEMENTS(formats) && !result; f++) {
		AVCodecContext *ctx = avcodec_alloc_context3(codec);
		ctx->width = width;
		ctx->height = height;
		ctx->pix_fmt = formats[f];
		ctx->color_range = AVCOL_RANGE_JPEG;
		ctx->time_base = (AVRational){1, 30};
		ctx->flags |= AV_CODEC_FLAG_QSCALE;
		int qscale = 2 + (100 - CLAMP(quality, 1, 100)) * 29 / 99;
		ctx->global_quality = FF_QP2LAMBDA * qscale;
		if (avcodec_open2(ctx, codec, NULL) < 0) {
			avcodec_free_context(&ctx);
			continue;
		}
		AVFrame *frame = av_frame_alloc();
		frame->format = formats[f];
		frame->width = width;
		frame->height = height;
		frame->color_range = AVCOL_RANGE_JPEG;
		frame->quality = ctx->global_quality;
		uint8_t *buf = NULL;
		if (convert(sws, src, formats[f], width, height, &buf, frame->data, frame->linesize)) {
			AVPacket *pkt = av_packet_alloc();
			if (avcodec_send_frame(ctx, frame) >= 0 && avcodec_receive_packet(ctx, pkt) >= 0) {
				result = g_memdup2(pkt->data, pkt->size);
				*len = pkt->size;
			}
			av_packet_free(&pkt);
		}
		g_free(buf);
		av_frame_free(&frame);
		avcodec_free_context(&ctx);
	}
	if (!result)
		fprintf(stderr, LOG_PREFIX "JPEG encoding failed\n");
	return result;
}

/* ---------------------------------------------------------------- streams */

/* shared between a stream and the idle callbacks that draw its frames */
struct display_state {
	gint refs;
	gint pending;
};

static struct display_state *display_state_ref(struct display_state *d)
{
	g_atomic_int_inc(&d->refs);
	return d;
}

static void display_state_unref(struct display_state *d)
{
	if (g_atomic_int_dec_and_test(&d->refs))
		g_free(d);
}

struct display_job {
	GtkWidget *widget;
	GdkTexture *texture;
	struct display_state *state;
};

static gboolean display_on_main(gpointer data)
{
	struct display_job *job = data;
	surface_view_widget_set_texture(SURFACE_VIEW_WIDGET(job->widget), job->texture, FALSE);
	g_atomic_int_set(&job->state->pending, 0);
	g_object_unref(job->widget);
	display_state_unref(job->state);
	g_free(job);
	return G_SOURCE_REMOVE;
}

struct atl_camera_stream {
	struct pw_stream *stream;
	struct spa_hook listener;
	struct atl_camera_callbacks callbacks;
	void *user;
	enum pw_stream_state state;
	bool reported_error;

	/* all below: change only with the loop locked */
	int width, height; /* what the app asked for */
	int fps;
	int want_frames; /* ATL_CAMERA_FRAMES_* */
	GtkWidget *widget;
	struct display_state *display;
	int capture_width, capture_height, capture_quality;
	bool capture_pending;

	/* negotiated */
	uint32_t media_subtype;
	uint32_t spa_format;
	int source_width, source_height;

	struct SwsContext *sws_frames, *sws_display, *sws_jpeg;
	AVCodecContext *decoder;
	AVFrame *decoded;
	AVPacket *packet;
	uint8_t *packet_buf;
	unsigned int packet_buf_size;
};

static int64_t monotonic_ns(void)
{
	struct timespec ts;
	clock_gettime(CLOCK_MONOTONIC, &ts);
	return (int64_t)ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

static void report_error(struct atl_camera_stream *s, int code)
{
	if (s->reported_error)
		return;
	s->reported_error = true;
	if (s->callbacks.error)
		s->callbacks.error(s->user, code);
}

static void on_stream_state_changed(void *data, enum pw_stream_state old, enum pw_stream_state state, const char *error)
{
	struct atl_camera_stream *s = data;
	s->state = state;
	if (state == PW_STREAM_STATE_ERROR) {
		fprintf(stderr, LOG_PREFIX "stream failed: %s\n", error ? error : "unknown");
		report_error(s, ATL_CAMERA_ERROR_UNKNOWN);
	} else if (state == PW_STREAM_STATE_UNCONNECTED && old >= PW_STREAM_STATE_PAUSED) {
		report_error(s, ATL_CAMERA_ERROR_DISCONNECTED);
	}
	pw_thread_loop_signal(loop, false);
}

static void on_stream_param_changed(void *data, uint32_t id, const struct spa_pod *param)
{
	struct atl_camera_stream *s = data;
	uint32_t media_type, media_subtype;
	if (!param || id != SPA_PARAM_Format)
		return;
	if (spa_format_parse(param, &media_type, &media_subtype) < 0 || media_type != SPA_MEDIA_TYPE_video)
		return;

	if (media_subtype == SPA_MEDIA_SUBTYPE_raw) {
		struct spa_video_info_raw raw;
		if (spa_format_video_raw_parse(param, &raw) < 0)
			return;
		s->spa_format = raw.format;
		s->source_width = raw.size.width;
		s->source_height = raw.size.height;
	} else if (media_subtype == SPA_MEDIA_SUBTYPE_mjpg) {
		struct spa_video_info_mjpg mjpg;
		if (spa_format_video_mjpg_parse(param, &mjpg) < 0)
			return;
		s->source_width = mjpg.size.width;
		s->source_height = mjpg.size.height;
		if (!s->decoder) {
			const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_MJPEG);
			if (codec) {
				s->decoder = avcodec_alloc_context3(codec);
				if (avcodec_open2(s->decoder, codec, NULL) < 0)
					avcodec_free_context(&s->decoder);
			}
			if (!s->decoder)
				fprintf(stderr, LOG_PREFIX "this FFmpeg cannot decode the camera's MJPEG\n");
			s->decoded = av_frame_alloc();
			s->packet = av_packet_alloc();
		}
	} else {
		return;
	}
	s->media_subtype = media_subtype;
	fprintf(stderr, LOG_PREFIX "streaming %dx%d (%s)\n", s->source_width, s->source_height,
	        media_subtype == SPA_MEDIA_SUBTYPE_mjpg ? "MJPEG" : "raw");

	/* only buffers the CPU can read */
	uint8_t buffer[256];
	struct spa_pod_builder b = SPA_POD_BUILDER_INIT(buffer, sizeof(buffer));
	const struct spa_pod *params[1];
	params[0] = spa_pod_builder_add_object(&b, SPA_TYPE_OBJECT_ParamBuffers, SPA_PARAM_Buffers,
	                                       SPA_PARAM_BUFFERS_dataType,
	                                       SPA_POD_CHOICE_FLAGS_Int((1 << SPA_DATA_MemPtr) | (1 << SPA_DATA_MemFd)));
	pw_stream_update_params(s->stream, params, 1);
}

/* fills src from one PipeWire buffer; false when the frame cannot be used */
static bool read_source(struct atl_camera_stream *s, struct spa_buffer *buf, struct source_image *src)
{
	struct spa_data *d = &buf->datas[0];
	if (!d->data || !d->chunk || d->chunk->size == 0)
		return false;
	const uint8_t *base = (const uint8_t *)d->data + d->chunk->offset;

	if (s->media_subtype == SPA_MEDIA_SUBTYPE_mjpg) {
		if (!s->decoder)
			return false;
		av_fast_padded_malloc(&s->packet_buf, &s->packet_buf_size, d->chunk->size);
		if (!s->packet_buf)
			return false;
		memcpy(s->packet_buf, base, d->chunk->size);
		s->packet->data = s->packet_buf;
		s->packet->size = d->chunk->size;
		if (avcodec_send_packet(s->decoder, s->packet) < 0)
			return false;
		if (avcodec_receive_frame(s->decoder, s->decoded) < 0)
			return false;
		for (int i = 0; i < 4; i++) {
			src->data[i] = s->decoded->data[i];
			src->linesize[i] = s->decoded->linesize[i];
		}
		src->format = s->decoded->format;
		src->width = s->decoded->width;
		src->height = s->decoded->height;
		return true;
	}

	bool swap_uv;
	src->format = av_format_for(s->spa_format, &swap_uv);
	src->width = s->source_width;
	src->height = s->source_height;
	if (src->format == AV_PIX_FMT_NONE || src->width <= 0 || src->height <= 0)
		return false;
	if (av_image_fill_linesizes(src->linesize, src->format, src->width) < 0)
		return false;
	if (buf->n_datas > 1) {
		/* one data block per plane */
		for (uint32_t i = 0; i < buf->n_datas && i < 4; i++) {
			struct spa_data *p = &buf->datas[i];
			if (!p->data || !p->chunk)
				return false;
			src->data[i] = (const uint8_t *)p->data + p->chunk->offset;
			if (p->chunk->stride > 0)
				src->linesize[i] = p->chunk->stride;
		}
	} else {
		int stride = d->chunk->stride;
		if (stride > 0 && stride != src->linesize[0]) {
			/* chroma rows scale with the luma stride */
			int base_line = src->linesize[0];
			for (int i = 0; i < 4; i++)
				if (src->linesize[i])
					src->linesize[i] = (int)((long)src->linesize[i] * stride / base_line);
		}
		uint8_t *ptrs[4];
		int needed = av_image_fill_pointers(ptrs, src->format, src->height, (uint8_t *)base, src->linesize);
		if (needed < 0 || (uint32_t)needed > d->maxsize - d->chunk->offset)
			return false;
		for (int i = 0; i < 4; i++)
			src->data[i] = ptrs[i];
	}
	if (swap_uv) {
		const uint8_t *t = src->data[1];
		src->data[1] = src->data[2];
		src->data[2] = t;
		int l = src->linesize[1];
		src->linesize[1] = src->linesize[2];
		src->linesize[2] = l;
	}
	return true;
}

static void handle_frame(struct atl_camera_stream *s, struct spa_buffer *buf)
{
	bool display = s->widget && !g_atomic_int_get(&s->display->pending);
	int64_t ts = monotonic_ns();
	if (s->want_frames == ATL_CAMERA_FRAMES_NOTIFY && s->callbacks.frame)
		s->callbacks.frame(s->user, NULL, 0, s->width, s->height, ts);
	if (s->want_frames != ATL_CAMERA_FRAMES_DATA && !display && !s->capture_pending)
		return;
	struct source_image src = {0};
	if (!read_source(s, buf, &src))
		return;

	if (s->want_frames == ATL_CAMERA_FRAMES_DATA && s->callbacks.frame) {
		uint8_t *nv21 = NULL, *data[4];
		int linesize[4];
		size_t len = convert(&s->sws_frames, &src, AV_PIX_FMT_NV21, s->width, s->height, &nv21, data, linesize);
		if (len)
			s->callbacks.frame(s->user, nv21, len, s->width, s->height, ts);
		g_free(nv21);
	}

	if (display) {
		uint8_t *rgba = NULL, *data[4];
		int linesize[4];
		size_t len = convert(&s->sws_display, &src, AV_PIX_FMT_RGBA, src.width, src.height, &rgba, data, linesize);
		if (len) {
			GBytes *bytes = g_bytes_new_take(rgba, len);
			struct display_job *job = g_new(struct display_job, 1);
			job->texture = gdk_memory_texture_new(src.width, src.height, GDK_MEMORY_R8G8B8A8, bytes, linesize[0]);
			g_bytes_unref(bytes);
			job->widget = g_object_ref(s->widget);
			job->state = display_state_ref(s->display);
			g_atomic_int_set(&s->display->pending, 1);
			g_idle_add(display_on_main, job);
		}
	}

	if (s->capture_pending) {
		s->capture_pending = false;
		size_t len = 0;
		uint8_t *jpeg = encode_jpeg(&s->sws_jpeg, &src, s->capture_width, s->capture_height, s->capture_quality, &len);
		if (s->callbacks.jpeg)
			s->callbacks.jpeg(s->user, jpeg, jpeg ? len : 0, s->capture_width, s->capture_height, ts);
		g_free(jpeg);
	}
}

static void on_stream_process(void *data)
{
	struct atl_camera_stream *s = data;
	struct pw_buffer *b, *newest = NULL;
	/* use only the newest frame; slow apps skip frames rather than fall behind */
	while ((b = pw_stream_dequeue_buffer(s->stream))) {
		if (newest)
			pw_stream_queue_buffer(s->stream, newest);
		newest = b;
	}
	if (!newest)
		return;
	handle_frame(s, newest->buffer);
	pw_stream_queue_buffer(s->stream, newest);
}

static const struct pw_stream_events stream_events = {
	PW_VERSION_STREAM_EVENTS,
	.state_changed = on_stream_state_changed,
	.param_changed = on_stream_param_changed,
	.process = on_stream_process,
};

struct atl_camera_stream *atl_camera_stream_open(const char *id, int width, int height, int fps,
                                                 const struct atl_camera_callbacks *callbacks, void *user)
{
	struct atl_camera_info *list;
	int count;
	if (atl_camera_list(true, &list, &count) != ATL_CAMERA_STATE_READY) {
		g_free(list);
		return NULL;
	}
	uint64_t serial = 0;
	bool found = false;
	for (int i = 0; i < count; i++)
		if (!strcmp(list[i].id, id)) {
			serial = list[i].serial;
			found = true;
		}
	g_free(list);
	if (!found) {
		fprintf(stderr, LOG_PREFIX "no camera with id %s\n", id);
		return NULL;
	}

	struct atl_camera_stream *s = g_new0(struct atl_camera_stream, 1);
	s->callbacks = *callbacks;
	s->user = user;
	s->width = width > 0 ? width : 640;
	s->height = height > 0 ? height : 480;
	s->fps = fps > 0 ? fps : 30;
	s->display = g_new0(struct display_state, 1);
	s->display->refs = 1;

	g_mutex_lock(&state_lock);
	if (!core) {
		g_mutex_unlock(&state_lock);
		display_state_unref(s->display);
		g_free(s);
		return NULL;
	}
	pw_thread_loop_lock(loop);
	struct pw_properties *props = pw_properties_new(PW_KEY_MEDIA_TYPE, "Video", PW_KEY_MEDIA_CATEGORY, "Capture",
	                                                PW_KEY_MEDIA_ROLE, "Camera", NULL);
	pw_properties_setf(props, PW_KEY_TARGET_OBJECT, "%" PRIu64, serial);
	s->stream = pw_stream_new(core, "Android camera", props);
	pw_stream_add_listener(s->stream, &s->listener, &stream_events, s);

	uint8_t buffer[2048];
	struct spa_pod_builder b = SPA_POD_BUILDER_INIT(buffer, sizeof(buffer));
	const struct spa_pod *params[2];
	struct spa_pod_frame f;
	spa_pod_builder_push_object(&b, &f, SPA_TYPE_OBJECT_Format, SPA_PARAM_EnumFormat);
	spa_pod_builder_add(&b, SPA_FORMAT_mediaType, SPA_POD_Id(SPA_MEDIA_TYPE_video),
	                    SPA_FORMAT_mediaSubtype, SPA_POD_Id(SPA_MEDIA_SUBTYPE_raw), 0);
	spa_pod_builder_prop(&b, SPA_FORMAT_VIDEO_format, 0);
	struct spa_pod_frame choice;
	spa_pod_builder_push_choice(&b, &choice, SPA_CHOICE_Enum, 0);
	spa_pod_builder_id(&b, offered_raw_formats[0]); /* default */
	for (size_t i = 0; i < G_N_ELEMENTS(offered_raw_formats); i++)
		spa_pod_builder_id(&b, offered_raw_formats[i]);
	spa_pod_builder_pop(&b, &choice);
	spa_pod_builder_add(&b,
	                    SPA_FORMAT_VIDEO_size, SPA_POD_CHOICE_RANGE_Rectangle(&SPA_RECTANGLE(s->width, s->height), &SPA_RECTANGLE(1, 1), &SPA_RECTANGLE(8192, 8192)),
	                    SPA_FORMAT_VIDEO_framerate, SPA_POD_CHOICE_RANGE_Fraction(&SPA_FRACTION(s->fps, 1), &SPA_FRACTION(0, 1), &SPA_FRACTION(1000, 1)),
	                    0);
	params[0] = spa_pod_builder_pop(&b, &f);
	params[1] = spa_pod_builder_add_object(&b, SPA_TYPE_OBJECT_Format, SPA_PARAM_EnumFormat,
	                                       SPA_FORMAT_mediaType, SPA_POD_Id(SPA_MEDIA_TYPE_video),
	                                       SPA_FORMAT_mediaSubtype, SPA_POD_Id(SPA_MEDIA_SUBTYPE_mjpg),
	                                       SPA_FORMAT_VIDEO_size, SPA_POD_CHOICE_RANGE_Rectangle(&SPA_RECTANGLE(s->width, s->height), &SPA_RECTANGLE(1, 1), &SPA_RECTANGLE(8192, 8192)),
	                                       SPA_FORMAT_VIDEO_framerate, SPA_POD_CHOICE_RANGE_Fraction(&SPA_FRACTION(s->fps, 1), &SPA_FRACTION(0, 1), &SPA_FRACTION(1000, 1)));

	int res = pw_stream_connect(s->stream, PW_DIRECTION_INPUT, PW_ID_ANY,
	                            PW_STREAM_FLAG_AUTOCONNECT | PW_STREAM_FLAG_MAP_BUFFERS, params, 2);
	if (res < 0) {
		fprintf(stderr, LOG_PREFIX "cannot connect the stream: %s\n", spa_strerror(res));
		spa_hook_remove(&s->listener);
		pw_stream_destroy(s->stream);
		pw_thread_loop_unlock(loop);
		g_mutex_unlock(&state_lock);
		display_state_unref(s->display);
		g_free(s);
		return NULL;
	}
	/* wait until the format is agreed, so a camera that cannot start fails here */
	gint64 deadline = g_get_monotonic_time() + 5 * G_USEC_PER_SEC;
	while (s->state != PW_STREAM_STATE_PAUSED && s->state != PW_STREAM_STATE_STREAMING &&
	       s->state != PW_STREAM_STATE_ERROR && g_get_monotonic_time() < deadline)
		pw_thread_loop_timed_wait(loop, 1);
	bool failed = s->state == PW_STREAM_STATE_ERROR;
	if (failed) {
		spa_hook_remove(&s->listener);
		pw_stream_destroy(s->stream);
	}
	pw_thread_loop_unlock(loop);
	g_mutex_unlock(&state_lock);
	if (failed) {
		display_state_unref(s->display);
		g_free(s);
		return NULL;
	}
	return s;
}

void atl_camera_stream_set_size(struct atl_camera_stream *s, int width, int height)
{
	pw_thread_loop_lock(loop);
	if (width > 0 && height > 0) {
		s->width = width;
		s->height = height;
	}
	pw_thread_loop_unlock(loop);
}

void atl_camera_stream_set_widget(struct atl_camera_stream *s, GtkWidget *widget)
{
	pw_thread_loop_lock(loop);
	if (s->widget)
		g_object_unref(s->widget);
	s->widget = widget ? g_object_ref(widget) : NULL;
	pw_thread_loop_unlock(loop);
}

void atl_camera_stream_set_want_frames(struct atl_camera_stream *s, int mode)
{
	pw_thread_loop_lock(loop);
	s->want_frames = mode;
	pw_thread_loop_unlock(loop);
}

void atl_camera_stream_capture(struct atl_camera_stream *s, int width, int height, int quality)
{
	pw_thread_loop_lock(loop);
	s->capture_width = width > 0 ? width : s->source_width;
	s->capture_height = height > 0 ? height : s->source_height;
	if (s->capture_width <= 0 || s->capture_height <= 0) {
		s->capture_width = s->width;
		s->capture_height = s->height;
	}
	s->capture_quality = quality > 0 ? quality : 90;
	s->capture_pending = true;
	pw_thread_loop_unlock(loop);
}

void atl_camera_stream_close(struct atl_camera_stream *s)
{
	if (!s)
		return;
	g_mutex_lock(&state_lock);
	pw_thread_loop_lock(loop);
	spa_hook_remove(&s->listener);
	pw_stream_destroy(s->stream);
	if (s->widget)
		g_object_unref(s->widget);
	pw_thread_loop_unlock(loop);
	g_mutex_unlock(&state_lock);

	sws_freeContext(s->sws_frames);
	sws_freeContext(s->sws_display);
	sws_freeContext(s->sws_jpeg);
	avcodec_free_context(&s->decoder);
	av_frame_free(&s->decoded);
	av_packet_free(&s->packet);
	av_free(s->packet_buf);
	display_state_unref(s->display);
	g_free(s);
}

#else /* !ATL_HAS_PIPEWIRE: built without PipeWire, so there is never a camera */

enum atl_camera_state atl_camera_list(bool may_prompt, struct atl_camera_info **out, int *count)
{
	*out = NULL;
	*count = 0;
	return ATL_CAMERA_STATE_NONE;
}

struct atl_camera_stream *atl_camera_stream_open(const char *id, int width, int height, int fps,
                                                 const struct atl_camera_callbacks *callbacks, void *user)
{
	return NULL;
}

void atl_camera_stream_set_size(struct atl_camera_stream *s, int width, int height) {}
void atl_camera_stream_set_widget(struct atl_camera_stream *s, GtkWidget *widget) {}
void atl_camera_stream_set_want_frames(struct atl_camera_stream *s, int mode) {}
void atl_camera_stream_capture(struct atl_camera_stream *s, int width, int height, int quality) {}
void atl_camera_stream_close(struct atl_camera_stream *s) {}

#endif
