# Android apps

The window that installs and manages the Android apps ATL runs, on Lavender (Fedora) and
Lilac (postmarketOS / Plasma Mobile). Design: mytop-project/tracker#1011, section 6 and
the first-build plan in its comments.

- On Fedora, Lavender Settings lists **Apps & Windows → Android apps** using the native private KCM
  installed by `onii-atl`. It loads the same QML list, app details, and install confirmation as the
  standalone window; stock KDE System Settings does not discover that private plugin.
  Alpine's standalone entry point keeps using the same screens.
  A native Settings deep link uses `lavender-settings-launch kcm_rainbow_android_apps --args "personal PACKAGE"`
  (profile ID followed by package name). Opening an installed app or reactivating
  the Settings window uses the confirmed Android1 inventory. Other profiles keep their
  existing read-only or locked list; an unknown or missing app never opens a different profile's detail.
- Qt 6 and Kirigami (QML) with a small C++ backend (`src/backend.*`). The installed
  inventory uses Android1's `ListProfiles` and `ListPackages(profile)` on the session
  bus. A locked profile is not queried, and a failed request is shown as unavailable
  rather than falling back to another profile. App names and versions come from the
  selected profile's inventory; unknown compatibility is not shown as unsupported.
- Other profiles are read-only in this window. Existing personal-profile actions
  retain the ATL command line (`--inspect`, `--install --no-portal`, `--uninstall`)
  and local settings only after Android1 confirms the active personal inventory.
  These actions cannot operate on another profile's selected row.
- Per-app settings edit the files ATL reads, as specified in `doc/PackageState.md`:
  permission answers in `_registry_/<package>.grants.json` and the WebView list in
  `~/.config/atl/webview-allowlist`.
- `rainbow-android-apps` opens the list; `rainbow-android-apps FILE.apk` opens the install
  confirm; `--app PACKAGE` opens an app's page; `--uninstall PACKAGE` asks to remove it.
- `ATL_PROGRAM` overrides the ATL command (tests use a fake one). Tests use a fresh
  private D-Bus session, with a synthetic Android1 service and no service activation.
  Fedora also loads the real KCM through KDE's plugin loader and exercises its profile selection,
  app details, permission control, install confirmation/cancel, and standalone deep link under Qt Quick.
  The package smoke test checks the real service has the synthetic personal inventory
  before checking the window. A concurrent profile lock is also handled on the client by
  invalidating the outstanding result when Android1 emits ProfilesChanged. Android1 v1
  itself does not serialize ListPackages with profile lock transitions.

Built and packaged into `onii-atl` by `.github/atl/fedora-build.sh` and
`.github/atl/apk/onii-atl/APKBUILD`; tested headless by `tests/compat/atl_compat.py` (T4).
