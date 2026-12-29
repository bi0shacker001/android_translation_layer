# SPDX-License-Identifier: GPL-3.0-only
cmake_minimum_required(VERSION 3.20)
project(rainbow-android-apps-kcm LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_AUTOMOC ON)
set(CMAKE_AUTORCC ON)
set(BUILD_SHARED_LIBS ON)
set(CMAKE_LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/plugins")
find_package(ECM REQUIRED NO_MODULE)
set(CMAKE_MODULE_PATH ${ECM_MODULE_PATH})
# Keep this module private to Lavender Settings; it must not appear in stock System Settings.
set(KDE_INSTALL_USE_QT_SYS_PATHS OFF CACHE BOOL "Install below the chosen prefix")
find_package(Qt6 REQUIRED COMPONENTS Core DBus Gui Widgets Qml Quick)
include(KDEInstallDirs)
set(KDE_INSTALL_PLUGINDIR "${KDE_INSTALL_LIBDIR}/lavender-settings/plugins")
find_package(KF6 REQUIRED COMPONENTS CoreAddons KCMUtils I18n)

kcmutils_add_qml_kcm(kcm_rainbow_android_apps
    SOURCES android_apps_kcm.cpp ../src/backend.cpp ../src/backend.h ../resources.qrc
    INSTALL_NAMESPACE "plasma/kcms/systemsettings"
    DISABLE_DESKTOP_FILE_GENERATION)
set_target_properties(kcm_rainbow_android_apps PROPERTIES PREFIX "")
target_include_directories(kcm_rainbow_android_apps PRIVATE ../src)
target_link_libraries(kcm_rainbow_android_apps PRIVATE
    KF6::KCMUtilsQuick KF6::CoreAddons KF6::I18n
    Qt6::Core Qt6::DBus Qt6::Gui Qt6::Widgets Qt6::Qml Qt6::Quick)

include(CTest)
if(BUILD_TESTING)
    find_package(Qt6 REQUIRED COMPONENTS Test)
    find_program(DBUS_RUN_SESSION dbus-run-session REQUIRED)
    set(ATL_KCM_TEST_ROOT "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}" CACHE PATH "Location of the native Settings plugin under test")
    function(android_apps_add_ui_test target)
        add_executable(${target} ../tests/apps_ui_test.cpp ../src/backend.cpp ../src/backend.h ${ARGN})
        target_include_directories(${target} PRIVATE ../src ../tests)
        target_link_libraries(${target} PRIVATE
            KF6::KCMUtilsQuick KF6::CoreAddons KF6::I18n
            Qt6::Test Qt6::Core Qt6::DBus Qt6::Gui Qt6::Widgets Qt6::Qml Qt6::Quick)
        add_test(NAME ${target} COMMAND "${DBUS_RUN_SESSION}"
            "--config-file=${CMAKE_CURRENT_SOURCE_DIR}/../tests/private-session.conf" -- $<TARGET_FILE:${target}>)
        set_tests_properties(${target} PROPERTIES ENVIRONMENT
            "QT_QPA_PLATFORM=offscreen;QT_QUICK_BACKEND=software;ATL_KCM_PLUGIN_ROOT=${ATL_KCM_TEST_ROOT}")
    endfunction()
    # Test the actual plugin without registering any application resources in the test executable.
    android_apps_add_ui_test(android_apps_native_kcm_test)
    add_dependencies(android_apps_native_kcm_test kcm_rainbow_android_apps)
    # Independent process registers only the standalone application's actual resource bundle.
    android_apps_add_ui_test(android_apps_standalone_ui_test ../resources.qrc)
    target_compile_definitions(android_apps_standalone_ui_test PRIVATE ATL_STANDALONE_TEST)
endif()
