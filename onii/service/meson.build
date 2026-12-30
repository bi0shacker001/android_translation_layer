# SPDX-License-Identifier: GPL-3.0-only
# The ATL runtime service (doc/RuntimeService.md, mytop-project/tracker#1019 piece P2).
# A Rust crate built with cargo; built after ATL into the same prefix, like onii/android-apps.
project('rainbow-android-service', version: '0.1.0', license: 'GPL-3.0-only', meson_version: '>=1.1')

cargo = find_program('cargo')
prefix = get_option('prefix')
bindir = prefix / get_option('bindir')
libexecdir = prefix / get_option('libexecdir')
unitdir = get_option('systemduserunitdir')
if unitdir == ''
  unitdir = prefix / 'lib' / 'systemd' / 'user'
endif

# Programs that may manage profiles and packages (doc/RuntimeService.md, "Caller identity").
callers = ':'.join([
  bindir / 'rainbow-android-apps', bindir / 'rainbow-android-ctl',
  '/usr/bin/rainbow-android-apps', '/usr/bin/rainbow-android-ctl',
  '/usr/bin/lavender-settings',
])
cargo_env = environment({
  'RAINBOW_ANDROID_ATL_DEFAULT': get_option('atl_command'),
  'RAINBOW_ANDROID_ALLOWED_CALLERS': callers,
  # The native install question for atl.install (`rainbow-android-apps --confirm-install`).
  'RAINBOW_ANDROID_APPS_DEFAULT': bindir / 'rainbow-android-apps',
})
target_dir = meson.current_build_dir() / 'cargo'

custom_target('cargo-build',
  output: ['rainbow-android-service', 'rainbow-android-ctl'],
  command: [find_program('tools/cargo-build.sh'), meson.current_source_dir(), target_dir, '@OUTDIR@'],
  env: cargo_env,
  build_by_default: true,
  build_always_stale: true,
  install: true,
  install_dir: [libexecdir, bindir])

conf = configuration_data({'LIBEXECDIR': libexecdir})
configure_file(input: 'data/com.oniimediaworks.rainbow.Android1.service.in',
  output: 'com.oniimediaworks.rainbow.Android1.service', configuration: conf,
  install_dir: get_option('datadir') / 'dbus-1' / 'services')
configure_file(input: 'data/rainbow-android-service.service.in',
  output: 'rainbow-android-service.service', configuration: conf,
  install_dir: unitdir)

# Unit tests and the headless D-Bus test (needs dbus-daemon).
test('cargo-test', cargo,
  args: ['test', '--release', '--locked', '--features', 'testing',
         '--manifest-path', meson.current_source_dir() / 'Cargo.toml', '--target-dir', target_dir],
  env: cargo_env, timeout: 900, is_parallel: false)
