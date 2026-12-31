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
  the Settings window uses the confirmed Android1 inventory. An unlocked, active profile opens
  its own detail page; a paused profile is listed read-only and a locked one is unavailable; an
  unknown or missing app never opens a different profile's detail.
- Qt 6 and Kirigami (QML) with a small C++ backend (`src/backend.*`). The installed
  inventory uses Android1's `ListProfiles` and `ListPackages(profile)` on the session
  bus. A locked profile is not queried, and a failed request is shown as unavailable
  rather than falling back to another profile. App names and versions come from the
  selected profile's inventory; unknown compatibility is not shown as unsupported.
- Package actions go to Android1 for the selected profile, and only while that profile is
  unlocked and active (`Backend::packageActions`): `Inspect` and `Install` with the file as a
  D-Bus file descriptor, `Uninstall`, `Launch`, `ClearCache`, `ClearData` and `GetStorage`.
  The window never runs the ATL command line and never reads another profile's files.
  `Backend::personalActions` is separate and stays Personal-only: permission answers, the
  WebView list and icons, which this window still reads and writes directly.
- A file is inspected for one profile and pinned: the profile, the file's identity
  (device, inode, size, mtime) and the SHA-256 the service computed from the bytes it read. Install
  re-opens the file, refuses it if the identity moved, and sends `expectedSha256` so the service
  refuses other bytes. Selecting a profile or refreshing discards the pin. The service keeps
  enforcing signer and version rules; the window only shows its verdict.
- An install reports success only from the service's own terminal `OperationProgress` receipt
  for the operation id the `Install` reply named, and only for the inspected package. Receipts
  that arrive before that reply are held; `PackagesChanged` only reloads the list.
- Clearing data and cache needs the explicit confirmation (`clearData(package, true)`); the
  service then requires an installed app in an active profile, and stops and waits for the
  app before it deletes anything but `lib/`.
- Limits of what is real today: files are the only install source (there is no store, catalog,
  download, provider or update check, so the window never says an update is available); ATL's
  Android `PackageInstaller` installs one APK per session through the service's `atl.install`
  request (see `--confirm-install` below), and the intent broker is empty, so apps cannot hand
  off to other apps; "Open" for a non-Personal profile needs an ATL
  with `--profile` (without it the service keeps data apart with a profile data base) and an
  install there can finish without a menu entry (`menuEntry: false` in the receipt); sizes are
  APK + `lib/`, data, and `/tmp/atl_cache/<app id>`, nothing else; permission and web content
  settings are not shown for other profiles.
- Per-app settings edit the files ATL reads, as specified in `doc/PackageState.md`:
  permission answers in `_registry_/<package>.grants.json` and the WebView list in
  `~/.config/atl/webview-allowlist`.
- Add from file takes an `.apk` or a local app bundle (`.xapk`, `.apkm`, `.apks`; the service
  recognises a bundle by content, `doc/PackageState.md` "App bundles"). A bundle goes through the
  same pinned inspection, signer and version checks and one atomic install as an APK. Bundles
  with OBB files or splits of other versions come back from `Inspect` as `unsupported` with a
  reason and are not offered; an encrypted bundle is not readable and is reported as such.
- `rainbow-android-apps` opens the list; `rainbow-android-apps FILE` (an APK or a bundle) opens the install
  confirm; `--app PACKAGE` opens an app's page; `--uninstall PACKAGE` asks to remove it. Both
  take `--profile ID` (default `personal`), which is what every menu entry's App info and
  Uninstall actions pass. When that profile is missing, paused or locked, or the app isn't
  installed there, the list stays open and says why instead of opening another profile's copy.
- `rainbow-android-apps --confirm-install` is the question the runtime service asks before it
  installs an APK an Android app requested (`doc/RuntimeService.md`, `atl.install`). It takes
  no other argument; the service writes the metadata it reviewed as JSON on standard input.
  It shows a native dialog whose default and Escape answer are Cancel, prints `allow` (exit 0)
  or `cancelled` (exit 10), and exits 11 for input it does not accept and 12 when there is no
  display. `tests/confirm_test.cpp` shows the real dialog on Qt's offscreen platform and
  answers it, and runs the built program for its input and display checks.
- Tests use a fresh private D-Bus session, with a synthetic Android1 service
  (`tests/inventory_fixture.h`) and no service activation; there is no ATL command to fake.
  The service's own session-bus test (`onii/service/tests/dbus_session.rs`) covers storage,
  the pinned install, paused/locked refusal and the stop-before-clear rule.
  Fedora also loads the real KCM through KDE's plugin loader and exercises its profile selection,
  app details, permission control, install confirmation/cancel, and standalone deep link under Qt Quick.
  The package smoke test checks the real service has the synthetic personal inventory
  before checking the window. A concurrent profile lock is also handled on the client by
  invalidating the outstanding result when Android1 emits ProfilesChanged. Android1 v1
  itself does not serialize ListPackages with profile lock transitions.

Built and packaged into `onii-atl` by `.github/atl/fedora-build.sh` and
`.github/atl/apk/onii-atl/APKBUILD`; tested headless by `tests/compat/atl_compat.py` (T4).
