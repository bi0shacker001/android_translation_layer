# Android apps

The window that installs and manages the Android apps ATL runs, on Lavender (Fedora) and
Lilac (postmarketOS / Plasma Mobile). Design: mytop-project/tracker#1011, section 6 and
the first-build plan in its comments.

- Qt 6 and Kirigami (QML) with a small C++ backend (`src/backend.*`). No JVM in this
  process: everything that reads an APK goes through ATL's command line (`--list`,
  `--inspect`, `--install --no-portal`, `--uninstall`).
- Per-app settings edit the files ATL reads, as specified in `doc/PackageState.md`:
  permission answers in `_registry_/<package>.grants.json` and the WebView list in
  `~/.config/atl/webview-allowlist`.
- `rainbow-android-apps` opens the list; `rainbow-android-apps FILE.apk` opens the install
  confirm; `--app PACKAGE` opens an app's page; `--uninstall PACKAGE` asks to remove it.
- `ATL_PROGRAM` overrides the ATL command (tests use a fake one).

Built and packaged into `onii-atl` by `.github/atl/fedora-build.sh` and
`.github/atl/apk/onii-atl/APKBUILD`; tested headless by `tests/compat/atl_compat.py` (T4).
