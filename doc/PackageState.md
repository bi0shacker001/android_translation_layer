# Package state on disk

Specification of the files ATL keeps per installed package. Anything that reads or
writes them (ATL itself, an installer service, a settings page) follows this file;
change it here first. Tracked in mytop-project/tracker#1007.

All paths are under the data base: `$ANDROID_APP_DATA_DIR`, default
`~/.local/share/android_translation_layer/`. Changing desktops or XDG_DATA_HOME does not change this
root. Desktop menu entries still follow XDG_DATA_HOME. Existing custom XDG trees are left intact.
To reuse one, set ANDROID_APP_DATA_DIR to the old android_translation_layer directory for both the
session service and clients. Do not merge profile trees while ATL is running.

With Android profiles (`doc/Profiles.md`), every per-package path below is relative to
the **profile base**: the data base itself for the `personal` profile, and
`<data base>/profiles/<id>/` for any other.

| Path | Written by | Meaning |
|---|---|---|
| `_installed_apks_/<package>.apk` | `--install`, `--install-internal` | The installed APK. The file name is always the manifest package name. |
| `<package>_/` | ATL | The app's data: Android's `/data/data/<package>` and its shared storage. |
| `<package>_/lib/` | ATL | Native libraries extracted from the APK. Removed by `--uninstall --keep-data`. |
| `_registry_/<package>.json` | the runtime service (not ATL), `doc/RuntimeService.md` | The package record (below). |
| `_registry_/<package>.settings.json` | a settings page, through the runtime service | Per-app device and display settings (below). |
| `_installed_apks_/<package>.splits/*.apk` | `--install`, `--install-internal` | Split APKs of an app installed from a bundle (below). Loaded after the base APK, in name order. Removed by `--uninstall`. |
| `_registry_/<package>.grants.json` | ATL's permission prompt, a settings page | Runtime permission answers (below). |
| `_registry_/<package>.icon.<png\|webp\|jpg\|svg>` | `--install --no-portal` | The menu icon. Removed by `--uninstall`. |

Outside the data base:

| Path | Written by | Meaning |
|---|---|---|
| `$XDG_DATA_HOME/applications/<package>.desktop` | `--install --no-portal` | Menu entry, marked `X-Rainbow-Android-App=true`. `--uninstall` removes it only when that mark is there and its `Exec` names this package and APK. |
| `$XDG_DATA_HOME/dbus-1/services/<package>.service` | `--install` | D-Bus activation of the app. |
| `$XDG_CONFIG_HOME/atl/webview-allowlist` | a settings page | Packages allowed to use WebView, one per line, `#` comments. |
| `/tmp/atl_cache/<package>/` | ATL | The app's cache directory. Clearing it is always safe. |

`--install` without `--no-portal` asks the XDG desktop portal to add the menu entry,
which shows its own confirmation; the portal keeps that entry in its own directory.

The installer reads the base manifest before creating the package directory. An APK
launched directly outside the installed directory uses `_standalone_/<package>_/`.
Renaming the file does not change the package ID. Legacy loose APK data moves only
when the destination does not already exist.

## `_registry_/<package>.grants.json`, version 1

```json
{
  "version": 1,
  "grants": {
    "android.permission.RECORD_AUDIO": { "state": "granted" },
    "android.permission.CAMERA": { "state": "denied", "denials": 2 }
  }
}
```

- `state`: `granted` or `denied`. A permission not listed has not been asked.
- `denials`: how many times the person chose "Don't allow". At 2 or more ATL stops
  asking and answers denied without a prompt.
- "Only this time" is never written; it lasts until the app's process ends.
- Unknown keys are kept when the file is rewritten. Writers replace the file
  atomically (write a temporary file in `_registry_/`, then rename).
- A file that cannot be parsed is treated as empty, and is not overwritten until the
  next answer is given.
- Readers must not follow symbolic links for `_registry_` or the file.

## `--inspect FILE.apk`, version 1

Prints one JSON object describing the APK. It reads the manifest, signatures and file
list, and never runs the APK's code. Exit status 1 and no output when the file is not an
Android app.

```json
{
  "version": 1,
  "path": "/home/me/Downloads/app.apk",
  "packageName": "org.example.app",
  "label": "Example",
  "versionName": "2.1",
  "versionCode": 21,
  "minSdk": 21,
  "targetSdk": 34,
  "size": 4194304,
  "permissions": ["android.permission.INTERNET"],
  "abis": ["arm64-v8a", "x86_64"],
  "nativeAbi": "x86_64",
  "cannotRun": null,
  "signers": ["<sha-256 of each signing certificate, lower-case hex>"],
  "playIntegrity": false,
  "iconType": "png",
  "icon": "<base64>",
  "installed": { "versionName": "2.0", "versionCode": 20, "signers": ["..."] },
  "verdict": "update"
}
```

- `abis` lists the native-code folders in the APK; empty means Java only.
- `cannotRun` is a sentence when the APK has native code but none for `nativeAbi`.
- `playIntegrity` is true when the code names a Play Integrity or SafetyNet client;
  such apps usually refuse to run outside Google-certified Android.
- `icon` and `iconType` are present only for a raster icon (adaptive and vector icons
  are drawn at install time).
- `installed` is present when the package is installed.
- `verdict` is one of `install`, `update`, `reinstall`, `downgrade`,
  `signer-mismatch` (different or no signers than the installed copy) or `cannot-run`.
  A manager must refuse `signer-mismatch` and `downgrade`. The runtime service adds
  `unsupported` (with a `refusal` sentence) for a set it will not install, such as a bundle
  with OBB files; see "App bundles".

## `--list`

Prints a JSON array, one object per installed package: `packageName`, `label`,
`versionName`, `versionCode`, `abis` (as in `--inspect`) and `runsHere` (false when the
APK has native code but none for this machine).

## `_registry_/<package>.json`, version 1

Written only by the runtime service; read by ATL, the Android apps window and settings.

```json
{
  "version": 1,
  "packageName": "org.example.app",
  "label": "Example",
  "versionName": "2.1",
  "versionCode": 21,
  "apkSha256": "<lower-case hex>",
  "signers": ["<sha-256 of each signing certificate>"],
  "abis": ["arm64-v8a", "x86_64"],
  "source": "file",
  "firstInstallTime": "2026-12-23T23:00:00Z",
  "lastUpdateTime": "2026-12-23T23:00:00Z",
  "lastUpdateCheck": null,
  "previousVersionCode": null,
  "updatePolicy": "ask",
  "updateState": null
}
```

- `source`: `file`, `link`, `catalog:<id>` or `app:<package>` (installed by that app,
  for example a store running under ATL). Shown as the install source.
- `signers` is pinned at first install; every later update from any source must match.
- `updatePolicy`: `ask` or `auto`. `updateState`: `null` or the step an interrupted
  update reached (tracker#1011 section 5), so it can resume or roll back.
- Same rules as the grants file: unknown keys kept, atomic replace, no symbolic links.

## `_registry_/<package>.settings.json`, version 1

Per-app settings. Every key is optional; a missing key means ATL's default behaviour.

```json
{
  "version": 1,
  "device": { "type": "tablet", "model": "Pixel Tablet", "manufacturer": "Google" },
  "reportWifi": true,
  "mouseAsTouch": false,
  "density": 320,
  "resolution": { "width": 1920, "height": 1080, "scale": "fit" },
  "frameCap": 60,
  "fpsCounter": false,
  "eco": false,
  "su": false
}
```

- `device.type`: `phone`, `tablet`, `tv`, `watch` or `car`. `tv`, `watch` and `car`
  answer the same checks as `ATL_IS_TELEVISION`, `ATL_IS_WATCH` and `ATL_IS_AUTOMOTIVE`;
  those environment variables, when set, override the file for that run. `model` and
  `manufacturer` replace `Build.MODEL` and `Build.MANUFACTURER` (and `Build.DEVICE`,
  `Build.PRODUCT` follow `model`, lower-cased, spaces as `_`).
- `reportWifi`: `ConnectivityManager` reports the active network as Wi-Fi.
- `mouseAsTouch`: mouse buttons and motion are delivered as touch events.
- `density`: dots per inch reported in `DisplayMetrics`; `resolution`: a fixed app
  resolution drawn into the window, `scale` `fit` (letterbox) or `fill` (crop).
- `frameCap`: highest frames per second the app is driven at (0 or missing: the
  display's rate); `fpsCounter`: draw a frame-rate counter over the app; `eco`: lower the
  cap and CPU weight while the window is not focused.
- `su`: the app may use the profile-scoped `su` shim (tracker#1019 section 4.10). Never
  host root.
- Same rules as the grants file: unknown keys kept, atomic replace, no symbolic links.

## App bundles

One app shipped as several APKs: a **base** APK plus **split** APKs (configuration splits
for a CPU, screen density or language, and feature splits).

- Accepted as one file with the extension `.xapk`, `.apkm` or `.apks` (a zip holding the
  APKs; an XAPK can also hold OBB files), or as several APK files on the command line,
  base first.
- The base is the one APK whose manifest has no `split` attribute, as on Android; file
  names are not trusted. A set with no such APK, with two of them (for example a second
  full app), or with two APKs naming the same split is refused. Every split must have the
  base's package name and signers, or the bundle is refused. Splits whose native code is
  only for other CPUs, and that carry no code, are left out.
- A set is refused as incomplete when its base declares `android:isSplitRequired="true"`
  and no split is left for this device, or when a split type that the base or a split
  requires (`android:requiredSplitTypes`) is not provided by a split that is left
  (`android:splitTypes`).
- A single APK that is itself a split, or a base that needs splits, is not installable on
  its own: `--inspect` reports `"split": "<name>"` or `"needsSplits": true` for it, and the
  runtime service refuses it (from a file, `rainbow-android-ctl`, or an app's
  `PackageInstaller` session).
- An app's `PackageInstaller` session takes several APKs, each written under its own name,
  and commits them as one set (MODE_FULL_INSTALL): the service checks the whole set, asks
  once, installs the approved bytes as one change (base, splits and record together, put
  back as they were if any step fails) and records `bundleSha256` (the approved set) next to
  `apkSha256` (its base). A refused or declined set leaves any installed copy unchanged and
  the session's staged files are removed. Sets with OBB files or splits of other versions
  are refused there.
- APKM files that are encrypted are refused ("not an Android app (it may be
  encrypted)").
- Installing stores the base as `_installed_apks_/<package>.apk` and the splits as
  `_installed_apks_/<package>.splits/<file name>.apk` (the set is replaced as a whole on
  every install; a single-APK install removes it). OBB files go to
  `<package>_/Android/obb/<package>/`, which is what `Context.getObbDir()` returns.
- Starting an installed package loads its splits after the base, so their resources,
  assets, code and native libraries are the app's own.
- Running a bundle without installing it unpacks it under
  `$XDG_CACHE_HOME/android_translation_layer/bundles/`; directories there older than a
  day are removed by the next unpack.
- `--inspect BUNDLE` describes the base APK as usual and adds:

```json
  "bundle": { "kind": "xapk", "splits": ["config.en.apk"], "dropped": ["config.arm64_v8a.apk"], "obb": ["main.1.org.example.app.obb"] }
```

  `abis` and `playIntegrity` then cover the base and the splits that would be installed;
  `path` and `size` are the bundle file's.
- `--unpack-bundle FILE DIR` is internal (used by ATL itself): it unpacks into an empty
  directory and prints one line per file, `base PATH`, `split PATH`, `obb PATH` or
  `dropped NAME`.

