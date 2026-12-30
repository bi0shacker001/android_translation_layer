# SPDX-License-Identifier: GPL-3.0-only
# Android apps: the window that installs and manages Android apps run by ATL
# (mytop-project/tracker#1011). Built after ATL into the same prefix.
project('rainbow-android-apps', 'cpp', version: '0.1', default_options: ['cpp_std=c++17', 'warning_level=2'])

qt6 = import('qt6')
qt_dep = dependency('qt6', modules: ['Core', 'DBus', 'Gui', 'Widgets', 'Qml', 'Quick'])

moc = qt6.compile_moc(headers: 'src/backend.h', dependencies: qt_dep)
res = qt6.compile_resources(sources: 'resources.qrc')

backend = static_library('backend', 'src/backend.cpp', moc, dependencies: qt_dep)

confirm = static_library('confirm', 'src/confirm.cpp', dependencies: qt_dep)

apps_exe = executable('rainbow-android-apps', 'src/main.cpp', res,
  link_with: [backend, confirm], dependencies: qt_dep, install: true)

install_data('com.oniimediaworks.rainbow.AndroidApps.desktop',
  install_dir: get_option('datadir') / 'applications')

test_moc = qt6.compile_moc(sources: 'tests/backend_test.cpp', dependencies: dependency('qt6', modules: ['Core', 'Test']))
backend_test = executable('backend_test', 'tests/backend_test.cpp', test_moc,
  include_directories: 'src', link_with: backend,
  dependencies: [qt_dep, dependency('qt6', modules: ['Test'])])
# The fixture owns a fresh session bus, never a user's real Android1 service.
dbus_run_session = find_program('dbus-run-session')
private_bus = meson.current_source_dir() / 'tests/private-session.conf'
test('backend', dbus_run_session, args: ['--config-file=' + private_bus, '--', backend_test], env: ['QT_QPA_PLATFORM=offscreen'])

# The install question the runtime service asks for `atl.install`: the real dialog on Qt's
# offscreen platform, and the real executable's input and display checks.
confirm_moc = qt6.compile_moc(sources: 'tests/confirm_test.cpp', dependencies: dependency('qt6', modules: ['Core', 'Test']))
confirm_test = executable('confirm_test', 'tests/confirm_test.cpp', confirm_moc,
  include_directories: 'src', link_with: confirm,
  dependencies: [qt_dep, dependency('qt6', modules: ['Test'])])
test('confirm', confirm_test, depends: apps_exe,
  env: ['QT_QPA_PLATFORM=offscreen', 'ATL_APPS_EXECUTABLE=' + apps_exe.full_path()])
