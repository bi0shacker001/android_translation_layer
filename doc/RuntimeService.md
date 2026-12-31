# ATL runtime service

Specification of the user service that owns Android profiles, the package registry,
installs from outside ATL, app settings and cross-profile requests. Interface file:
`dbus/com.oniimediaworks.rainbow.Android1.xml`. Design: mytop-project/tracker#1019
section 3.4 (this is the installer service of tracker#1011 section 7, extended with
profiles). Version 1. Change this file and the XML together, first.

## Where it runs

- Session bus, well-known name `com.oniimediaworks.rainbow.Android1`, object
  `/com/oniimediaworks/rainbow/Android1`, D-Bus activated. One instance per user.
- Native code (Rust); no JVM on the host. It starts ATL as separate processes and never
  loads Android code itself.
- It is the only writer of `<base>/_profiles_/`, `<base>/profiles/`, `<base>/_apks_/` and
  `_registry_/<package>.json` (`doc/Profiles.md`, `doc/PackageState.md`). ATL keeps
  writing the files `doc/PackageState.md` lists for it (grants, icons, data).
- Without the service, ATL works as before in the `personal` profile, and the Android
  apps window requires the service for package actions.

## Caller identity

- Methods that manage profiles and packages are for the person's own desktop tools
  (the Android apps window, Lavender Settings, the Environment Manager). Callers are
  checked by their executable path against a fixed list compiled into the service, and
  each change that removes data or widens a rule is confirmed in the calling tool's own
  dialog first. The list holds the Android apps window and `rainbow-android-ctl` (the
  service's command-line client, which is itself the confirmation: a person typed the
  command), and the maintained `/usr/bin/lavender-settings` executable hosting the same
  native Android apps module. The Environment Manager is added when it uses the service.
  A caller inside an app scope (`app-atl-*.scope`) is
  always refused.
- `Request` is for ATL processes only. The service never trusts a profile or package
  named in the arguments: it reads the caller's process from the bus
  (`GetConnectionCredentials`), and takes the profile and package from the systemd
  scope the service started that process in (`app-atl-<profile>-<package>.scope`;
  tracker#1019 pieces P4 and P17). A caller outside such a scope gets `deny`.

## Methods

All profile ids, package names and JSON follow `doc/Profiles.md` and
`doc/PackageState.md`. Unknown keys in `a{sv}` arguments are an `Invalid` error, so a
caller learns at once that it is newer than the service.

### Profiles

| Method | Does |
|---|---|
| `ListProfiles() → s` | JSON array of profile records, `personal` first, each with added `appCount` and `dataBytes`. |
| `CreateProfile(name, kind, options) → id` | Creates the record and profile base. `options`: `id` (s, else made from the name), `color` (s), `securityProfile` (s). `kind` must not be `personal`. |
| `UpdateProfile(id, changes)` | `changes`: `name`, `color`, `securityProfile`. |
| `DeleteProfile(id)` | Stops its apps, removes its profile base, record, menu entries, and store files no other profile links. Not allowed for `personal`. |
| `SetPaused(id, paused)` | `work` profiles only. Pausing stops (freezes, once P17 exists) the profile's apps and holds its notifications. |
| `Lock(id)`, `Unlock(id)` | `private` profiles only. Unlock asks for the secret itself; callers never see it. Until tracker#1019 P18 builds the encryption, locking stops the profile's apps and hides it, and unlocking asks nothing. |
| `ExportProfile(id, fd) → operation` | Writes a tar archive (format below) to the file descriptor. |
| `ImportProfile(fd, name) → operation` | Creates a new profile from such an archive; the archive's id is not reused. |

### Packages

| Method | Does |
|---|---|
| `Inspect(profile, fd) → s` | `--inspect` JSON, with `installed` read from that profile, plus `apkSha256` and `apkSize` (the bytes the service read) and `profile`. A set that `Install` would refuse (OBB files, splits of other versions, a lone split, a base that needs its splits) gets `"verdict": "unsupported"` and a `refusal` sentence; a bundle file works like an APK (`.xapk`, `.apkm`, `.apks`, detected by content). `Paused` or `Locked` for a profile that is not active. |
| `Install(profile, fd, options) → operation` | Installs or updates. `options`: `source` (s: `file`, `link`, `catalog:<id>`, `app:<package>`), `confirmed` (b, true only after the caller showed the install confirmation), `expectedSha256` (s, optional: the `apkSha256` of the inspection; other bytes fail with `Invalid` before ATL sees them). Refuses `signer-mismatch`, `downgrade` and `cannot-run` with the error of that name. |
| `InstallExisting(profile, from_profile, package) → operation` | Installs the same APK (store link, same signer) into another profile, data separate. |
| `Uninstall(profile, package, keep_data)` | As `--uninstall`, in that profile, which must be active. Stops the app and waits up to 5 s for it to end (`Busy` if it did not). |
| `ListPackages(profile) → s` | As `--list`, plus each package's record fields. |
| `Launch(profile, package, intent_json)` | Starts the app in that profile, in its sandbox and scope. `intent_json` may be `""` for the launcher activity, or `{"data": "<uri>"}` to open a link or file (passed to ATL's `--uri`); other intent fields come with the intent broker (tracker#1019 P13) and are `Invalid` until then. |
| `Stop(profile, package)` | Ends the app's processes. |
| `ClearData`, `ClearCache` | In that active profile, for an app installed there (`NoSuchPackage` otherwise). `ClearData` stops the app and waits up to 5 s for it to end (`Busy` if it did not) before deleting everything but `lib/`. Links are removed, never followed. |
| `GetStorage(profile, package) → s` | `{"app", "data", "cache"}` in bytes for that profile's copy (`app` is the APK with `lib/`, `data` the rest of the data folder). Links are never followed; the profile must be active. |
| `GetAppSettings`, `SetAppSettings` | Read and replace `_registry_/<package>.settings.json` (`doc/PackageState.md`). |

### Operations

Long methods return an operation id at once and report through `OperationProgress`
(`state`: `running`, `done`, `failed`, `cancelled`; on `failed`, `details` holds `error`
(s, an error name below) and `message` (s, one plain sentence)). `CancelOperation` stops
one that has not finished; a cancelled install leaves the previous version in place.

Ordering a caller must expect: `running` can arrive before the method's reply that names the
operation, and `PackagesChanged` is sent before the `done` receipt. Only the terminal
`OperationProgress` of the operation id the reply named is the result; buffer terminal
receipts seen while a call is in flight, and never treat `PackagesChanged` as success.

### `CanRequestInstalls() → b`

Reports whether the service recognizes the actual running caller as an installed, registered app in an active profile with its installed native confirmation program. It does not grant installation rights or claim user confirmation. Android `canRequestPackageInstalls()` also checks the app’s declared manifest permission.

### `Request(service, target, payload) → (decision, result)`

- `service`: a name from the table in `doc/Profiles.md`.
- `target`: `profile` (s) and `package` (s), or `host` (b, true).
- `payload` depends on the service: `uri` (s) for `atl.intent.view`; `intent_json` (s)
  for `atl.intent.send` and `atl.intent.start`; `mime` (s) for `atl.clipboard.paste`;
  `apk` (h) and `install_options` (a{sv}) for `atl.install`.
  `intent_json` is one JSON object with `action` (s), `component` (s, `package/class` as
  Android's `ComponentName.flattenToString`), `categories` (array of s) and `data` (s, a URI),
  each present only when the intent has it; extras are added by the piece that needs them.
- `decision`: `allow` (the service did it; `result` may hold `data` (ay) for a paste),
  `deny`, or `cancelled` (the person closed the question). The service evaluates the
  rule set of the source profile's `securityProfile`; `ask` rules show the question
  dialog (tracker#1019 section 3.3) and the call returns when it is answered.

#### `atl.install` (the one `ask` rule that exists before tracker#1019 P3)

An installed app (a store, for example) asks to install **one APK into its own profile**.
Until P3 brings the general rule set, exactly this request is `ask` and everything else
above stays `deny`:

- Caller: the service reads it from the process's scope as for every `Request`. The
  target must be `profile` equal to the caller's own profile (no package, not `host`, not
  another profile); anything else is `deny`.
- Payload: `apk` (h, a regular file; a pipe or socket is refused) and optional
  `install_options` (a{sv}) with `package` (s), the package name the app's installer session
  announced; the APK must be for that package. Unknown keys are refused.
- Eligibility, checked by the service from the registry and the installed APK, never from
  the request: the caller's package is installed and registered in that active profile, and
  its own APK declares `android.permission.REQUEST_INSTALL_PACKAGES` in its manifest.
  There is no separate grant to hold; asking the person every time is the rule.
- The service copies the file, inspects the copy (ATL `--inspect`), refuses a split APK or
  bundle, an unsigned APK, and what `Install` refuses (`SignerMismatch`, `Downgrade`,
  `CannotRun`), and only then asks. The question is the Android apps program's own native
  window, `rainbow-android-apps --confirm-install`, started by the service. The service
  writes one JSON object to its standard input (profile, requesting app, the app's package,
  label, version, size, signer fingerprints and SHA-256, and whether it installs or updates);
  nothing an Android app wrote is placed on a command line. Exit status 0 with the line
  `allow` is the person's yes, 10 with `cancelled` their no (Cancel, Escape or closing the
  window); 11 is input it refused, 12 is no display. Anything else, a missing program,
  no display or no answer within 5 minutes (the program is stopped) is `deny`, never an allow.
- On yes the service installs exactly the bytes it hashed for the question (the checksum is
  verified again as they are read) through the same code as `Install`, with `source`
  `app:<caller's package>`, and answers only after the install finished and the registry
  shows that digest for the package.
- Answer: `allow` with `result.package`; `cancelled`; or `deny` with `result.error` (an error
  name above, or `NotAllowed` when there was no answer) and `result.message`. A call blocks
  until the person has answered and the install ended, so callers must not hold a UI thread.

### Errors

`com.oniimediaworks.rainbow.Android1.Error.` followed by `NoSuchProfile`,
`NoSuchPackage`, `Locked`, `Paused`, `NotAllowed` (caller not permitted),
`SignerMismatch`, `Downgrade`, `CannotRun`, `Busy`, `Invalid`. Anything else (a file that cannot
be written, ATL that cannot be started) is `org.freedesktop.DBus.Error.Failed` with a plain
sentence, and `Failed` in `OperationProgress` details.

## Profile archive, version 1

A tar file with `profile.json` (the profile record without `id` and `userId`),
`packages/<package>.json` (registry records), `apks/<sha256>.apk`, and `data/` (the
profile base without `_installed_apks_/` and `_registry_/*.icon.*`). Grants and app
settings travel with the data. A `private` profile is exported only while unlocked, and
the archive is not encrypted by the service; the calling tool says so before it starts.
