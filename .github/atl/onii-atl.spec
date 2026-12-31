# SPDX-License-Identifier: GPL-3.0-only
Name: onii-atl
Version: 0
Release: 0.1.git%{atl_revision}%{?dist}
Summary: Experimental Android Translation Layer for Onii Rainbow
License: GPL-3.0-only AND LicenseRef-ATL-Bundled-Components
URL: https://github.com/bi0shacker001/android_translation_layer
Source0: runtime.tar.gz
# The Android apps window loads these QML modules at run time.
Requires: ca-certificates
Requires: kf6-kirigami kf6-kcmutils qt6-qtdeclarative qt6-qtwayland
%global debug_package %{nil}

%description
Experimental Fedora package for the Android Translation Layer and its private
runtime. The bundled component terms are documented in the installed license
directory. Not a claim of general Android app compatibility.

%install
mkdir -p '%{buildroot}%{_bindir}' '%{buildroot}%{_libdir}/onii-atl' '%{buildroot}%{_licensedir}/%{name}'
tar -xf '%{SOURCE0}' -C '%{buildroot}%{_libdir}/onii-atl'
mv '%{buildroot}%{_libdir}/onii-atl/atl-licenses/'* '%{buildroot}%{_licensedir}/%{name}/'
rmdir '%{buildroot}%{_libdir}/onii-atl/atl-licenses'
cat > '%{buildroot}%{_bindir}/android-translation-layer' <<'WRAPPER'
#!/bin/sh
export LD_LIBRARY_PATH=/usr/lib64/onii-atl/lib:/usr/lib64/onii-atl/lib/art:/usr/lib64/onii-atl/lib/java/dex/android_translation_layer/natives
# ART starts the compiler by the bare name "dex2oat" and cannot find it; without this every app runs
# uncompiled and the boot image is never built.
# Menu entries start apps through this wrapper, not the private binary, so they get the paths above.
export ATL_LAUNCHER=/usr/bin/android-translation-layer
# ATL removes profile selectors before choosing its native command. Find the same
# first remaining argument without changing argv: the binary validates the profile.
profile_value_pending=false
for argument in "$@"; do
    if "$profile_value_pending"; then
        profile_value_pending=false
        continue
    fi
    case "$argument" in
    --profile) profile_value_pending=true ;;
    --profile=*) ;;
    --list|--inspect|--unpack-bundle|--uninstall|--confirm-uninstall|--keep-data|--uninstall=*)
        exec /usr/lib64/onii-atl/bin/android-translation-layer "$@" ;;
    *) break ;;
    esac
done
exec /usr/lib64/onii-atl/bin/android-translation-layer -X -Xcompiler:/usr/lib64/onii-atl/bin/dex2oat -X -Djavax.net.ssl.trustStore=/etc/pki/java/cacerts "$@"
WRAPPER
chmod 0755 '%{buildroot}%{_bindir}/android-translation-layer'
ln -s ../%{_lib}/onii-atl/bin/rainbow-android-apps '%{buildroot}%{_bindir}/rainbow-android-apps'
mkdir -p '%{buildroot}%{_datadir}/applications'
mv '%{buildroot}%{_libdir}/onii-atl/share/applications/com.oniimediaworks.rainbow.AndroidApps.desktop' '%{buildroot}%{_datadir}/applications/'
# Lavender's private Settings plugin path is already searched by lavender-settings only.
mkdir -p '%{buildroot}%{_libdir}/lavender-settings/plugins/plasma/kcms/systemsettings'
mv '%{buildroot}%{_libdir}/onii-atl/lib/lavender-settings/plugins/plasma/kcms/systemsettings/kcm_rainbow_android_apps.so' '%{buildroot}%{_libdir}/lavender-settings/plugins/plasma/kcms/systemsettings/'
# The ATL runtime service (tracker #1019 P2): command-line client, D-Bus activation, user unit.
ln -s ../%{_lib}/onii-atl/bin/rainbow-android-ctl '%{buildroot}%{_bindir}/rainbow-android-ctl'
mkdir -p '%{buildroot}%{_datadir}/dbus-1/services' '%{buildroot}%{_prefix}/lib/systemd/user'
mv '%{buildroot}%{_libdir}/onii-atl/share/dbus-1/services/com.oniimediaworks.rainbow.Android1.service' '%{buildroot}%{_datadir}/dbus-1/services/'
mv '%{buildroot}%{_libdir}/onii-atl/lib/systemd/user/rainbow-android-service.service' '%{buildroot}%{_prefix}/lib/systemd/user/'

%files
%license %{_licensedir}/%{name}
%{_bindir}/android-translation-layer
%{_bindir}/rainbow-android-apps
%{_datadir}/applications/com.oniimediaworks.rainbow.AndroidApps.desktop
%{_libdir}/onii-atl
%{_libdir}/lavender-settings/plugins/plasma/kcms/systemsettings/kcm_rainbow_android_apps.so
%{_bindir}/rainbow-android-ctl
%{_datadir}/dbus-1/services/com.oniimediaworks.rainbow.Android1.service
%{_prefix}/lib/systemd/user/rainbow-android-service.service
