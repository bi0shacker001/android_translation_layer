# ATL's profile-scoped su shim (tracker#1019 piece P12); spec in README.md.
# Installed next to api-impl.jar, where ATLAppSettings looks for it; copied into the
# build directory too, for runs from there.
install_data('su',
             install_dir: get_option('libdir') / 'java/dex/android_translation_layer/su-shim',
             install_mode: 'rwxr-xr-x')
configure_file(input: 'su', output: 'su', copy: true)
