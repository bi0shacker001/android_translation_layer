# SPDX-License-Identifier: GPL-3.0-only
Name: onii-atl
Version: 0
Release: 0.1.git%{atl_revision}%{?dist}
Summary: Experimental Android Translation Layer for Onii Rainbow
License: GPL-3.0-only AND LicenseRef-ATL-Bundled-Components
URL: https://github.com/bi0shacker001/android_translation_layer
Source0: runtime.tar.gz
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
# --list and --uninstall are only recognised as the first argument, so they go through untouched.
case "$1" in
--list|--uninstall) exec /usr/lib64/onii-atl/bin/android-translation-layer "$@" ;;
esac
exec /usr/lib64/onii-atl/bin/android-translation-layer -X -Xcompiler:/usr/lib64/onii-atl/bin/dex2oat "$@"
WRAPPER
chmod 0755 '%{buildroot}%{_bindir}/android-translation-layer'

%files
%license %{_licensedir}/%{name}
%{_bindir}/android-translation-layer
%{_libdir}/onii-atl
