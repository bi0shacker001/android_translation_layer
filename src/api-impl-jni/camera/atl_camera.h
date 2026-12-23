/* SPDX-License-Identifier: GPL-3.0-only */
/*
 * Camera backend for android.hardware.Camera and android.hardware.camera2 (tracker #1019, P8).
 *
 * Cameras are PipeWire video sources. ATL reaches PipeWire through the XDG camera portal when a
 * portal with the Camera interface is running, so the desktop's own camera permission and privacy
 * indicator apply. With no such portal (plain sessions, CI), it connects to the PipeWire daemon
 * directly. ATL_CAMERA_BACKEND=portal|pipewire|none forces one path.
 *
 * Frames are converted to what Android apps expect: NV21 for preview callbacks, RGBA textures for a
 * SurfaceView, JPEG for still capture.
 */
#ifndef ATL_CAMERA_H
#define ATL_CAMERA_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include <gtk/gtk.h>

#define ATL_CAMERA_MAX_SIZES 48

/* android.hardware.Camera.CameraInfo facing values */
#define ATL_CAMERA_FACING_BACK  0
#define ATL_CAMERA_FACING_FRONT 1

/* what atl_camera_status() reports */
enum atl_camera_state {
	ATL_CAMERA_STATE_NONE = 0,         /* no camera, or no backend */
	ATL_CAMERA_STATE_READY = 1,        /* cameras listed with their real details */
	ATL_CAMERA_STATE_NEEDS_ACCESS = 2, /* the portal reports a camera, details come after access */
	ATL_CAMERA_STATE_DENIED = 3,       /* the portal refused access */
};

/* error codes passed to atl_camera_callbacks.error; values match android.hardware.Camera */
#define ATL_CAMERA_ERROR_UNKNOWN 1
#define ATL_CAMERA_ERROR_EVICTED 2
#define ATL_CAMERA_ERROR_DISCONNECTED 3

struct atl_camera_info {
	char id[16];
	char name[128];
	uint64_t serial;
	int facing;
	int orientation;
	int n_sizes;
	int sizes[ATL_CAMERA_MAX_SIZES][2]; /* largest first */
};

/*
 * Lists the cameras. may_prompt allows the portal to ask the person for camera access (callers pass
 * true only once the app holds Android's CAMERA permission). Returns the state; *out is a newly
 * allocated array the caller frees with g_free.
 */
enum atl_camera_state atl_camera_list(bool may_prompt, struct atl_camera_info **out, int *count);

struct atl_camera_callbacks {
	/* NV21, width x height as requested at open, while frames are wanted (ATL_CAMERA_FRAMES_DATA);
	 * with ATL_CAMERA_FRAMES_NOTIFY, nv21 is NULL and len 0: only "a frame arrived" */
	void (*frame)(void *user, const uint8_t *nv21, size_t len, int width, int height, int64_t timestamp_ns);
	/* one JPEG per atl_camera_stream_capture() */
	void (*jpeg)(void *user, const uint8_t *jpeg, size_t len, int width, int height, int64_t timestamp_ns);
	/* the stream failed or the camera went away */
	void (*error)(void *user, int code);
};

struct atl_camera_stream;

/* Opens camera id at about width x height. NULL when the camera cannot be opened. */
struct atl_camera_stream *atl_camera_stream_open(const char *id, int width, int height, int fps,
                                                 const struct atl_camera_callbacks *callbacks, void *user);
/* Changes the size frames are delivered at (preview size changes while open). */
void atl_camera_stream_set_size(struct atl_camera_stream *stream, int width, int height);
/* SurfaceViewWidget to draw the preview into, or NULL. */
void atl_camera_stream_set_widget(struct atl_camera_stream *stream, GtkWidget *surface_view_widget);
#define ATL_CAMERA_FRAMES_NONE 0
#define ATL_CAMERA_FRAMES_NOTIFY 1
#define ATL_CAMERA_FRAMES_DATA 2
void atl_camera_stream_set_want_frames(struct atl_camera_stream *stream, int mode);
/* Encodes the next frame as a JPEG of width x height; quality 1..100. */
void atl_camera_stream_capture(struct atl_camera_stream *stream, int width, int height, int quality);
/* Stops the stream; no callback runs after this returns. */
void atl_camera_stream_close(struct atl_camera_stream *stream);

#endif
