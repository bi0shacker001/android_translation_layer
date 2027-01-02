// SPDX-License-Identifier: GPL-3.0-only
// Test-only persistent wlroots virtual pointer for an isolated headless seat.
#define _POSIX_C_SOURCE 200809L
#include <linux/input-event-codes.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <wayland-client.h>
#include "wlr-virtual-pointer-client.h"

static struct zwlr_virtual_pointer_manager_v1 *manager;
static struct wl_seat *seat;

static void global_added(void *data, struct wl_registry *registry, uint32_t name,
                         const char *interface, uint32_t version)
{
    (void)data;
    (void)version;
    if (!strcmp(interface, zwlr_virtual_pointer_manager_v1_interface.name))
        manager = wl_registry_bind(registry, name, &zwlr_virtual_pointer_manager_v1_interface, 1);
    else if (!strcmp(interface, wl_seat_interface.name) && !seat)
        seat = wl_registry_bind(registry, name, &wl_seat_interface, 1);
}

static void global_removed(void *data, struct wl_registry *registry, uint32_t name)
{
    (void)data;
    (void)registry;
    (void)name;
}

static uint32_t now_ms(void)
{
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (uint32_t)((uint64_t)t.tv_sec * 1000 + t.tv_nsec / 1000000);
}

static int sync_pause(struct wl_display *display)
{
    if (wl_display_roundtrip(display) < 0)
        return -1;
    const struct timespec delay = { .tv_sec = 0, .tv_nsec = 100000000 };
    nanosleep(&delay, NULL);
    return 0;
}

int main(void)
{
    // Never connect implicitly to a host desktop. The test sets both variables
    // itself for its newly launched, private compositor.
    if (!getenv("GITHUB_ACTIONS") || strcmp(getenv("GITHUB_ACTIONS"), "true")
        || !getenv("ATL_TEST_VIRTUAL_POINTER") || !getenv("WAYLAND_DISPLAY")
        || !getenv("XDG_RUNTIME_DIR"))
        return 2;
    struct wl_display *display = wl_display_connect(NULL);
    if (!display)
        return 2;
    struct wl_registry *registry = wl_display_get_registry(display);
    const struct wl_registry_listener listener = { global_added, global_removed };
    wl_registry_add_listener(registry, &listener, NULL);
    if (wl_display_roundtrip(display) < 0 || !manager)
        return 2;
    struct zwlr_virtual_pointer_v1 *pointer = zwlr_virtual_pointer_manager_v1_create_virtual_pointer(manager, seat);
    if (sync_pause(display) < 0)
        return 2;
    puts("READY");
    fflush(stdout);
    char line[128];
    while (fgets(line, sizeof line, stdin)) {
        unsigned x, y, w, h;
        if (sscanf(line, "%u %u %u %u", &x, &y, &w, &h) != 4
            || !w || !h || x >= w || y >= h)
            return 2;
        zwlr_virtual_pointer_v1_motion_absolute(pointer, now_ms(), x, y, w, h);
        zwlr_virtual_pointer_v1_frame(pointer);
        if (sync_pause(display) < 0)
            return 2;
        zwlr_virtual_pointer_v1_button(pointer, now_ms(), BTN_LEFT, WL_POINTER_BUTTON_STATE_PRESSED);
        zwlr_virtual_pointer_v1_frame(pointer);
        if (sync_pause(display) < 0)
            return 2;
        zwlr_virtual_pointer_v1_button(pointer, now_ms(), BTN_LEFT, WL_POINTER_BUTTON_STATE_RELEASED);
        zwlr_virtual_pointer_v1_frame(pointer);
        if (sync_pause(display) < 0)
            return 2;
        puts("CLICK_SENT");
        fflush(stdout);
    }
    zwlr_virtual_pointer_v1_destroy(pointer);
    zwlr_virtual_pointer_manager_v1_destroy(manager);
    wl_registry_destroy(registry);
    if (seat)
        wl_seat_destroy(seat);
    wl_display_disconnect(display);
    return 0;
}
