# Package state on disk

Specification of the files ATL keeps per installed package. Anything that reads or
writes them (ATL itself, an installer service, a settings page) follows this file;
change it here first. Tracked in mytop-project/tracker#1007.

All paths are under the data base: `$ANDROID_APP_DATA_DIR`, default
`~/.local/share/android_translation_layer/`.

| Path | Written by | Meaning |
|---|---|---|
| `_installed_apks_/<package>.apk` | `--install`, `--install-internal` | The installed APK. The file name is always the manifest package name. |
| `<package>_/` | ATL | The app's data: Android's `/data/data/<package>` and its shared storage. |
| `<package>_/lib/` | ATL | Native libraries extracted from the APK. Removed by `--uninstall --keep-data`. |
| `_registry_/<package>.json` | the installer service (not ATL) | Reserved for the package record (version, signers, install source). |
| `_registry_/<package>.grants.json` | ATL's permission prompt, a settings page | Runtime permission answers (below). |

An APK launched from anywhere else is not installed; its data directory is keyed by
its file name, as upstream does.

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
