#pragma once

#include <glib.h>

int uninstall_package(const char *base, const char *package, gboolean keep_data, gboolean confirm);
