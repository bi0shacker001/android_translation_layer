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
  apps window keeps using ATL's command line.

## Caller identity

- Methods that manage profiles and packages are for the person's own desktop tools
  (the Android apps window, Lavender Settings, the Environment Manager). Callers are
  checked by their executable path against a fixed list compiled into the service, and
  each change that removes data or widens a rule is confirmed in the calling tool's own
  dialog first. The list holds the Android apps window and `rainbow-android-ctl` (the
  service's command-line client, which is itself the confirmation: a person typed the
  command); Lavender Settings and the Environment Manager are added when they use the
  service (tracker#1019 P5, P19). A caller inside an app scope (`app-atl-*.scope`) is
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
| `Inspect(profile, fd) → s` | `--inspect` JSON, with `installed` read from that profile. |
| `Install(profile, fd, options) → operation` | Installs or updates. `options`: `source` (s: `file`, `link`, `catalog:<id>`, `app:<package>`), `confirmed` (b, true only after the caller showed the install confirmation). Refuses `signer-mismatch`, `downgrade` and `cannot-run` with the error of that name. |
| `InstallExisting(profile, from_profile, package) → operation` | Installs the same APK (store link, same signer) into another profile, data separate. |
| `Uninstall(profile, package, keep_data)` | As `--uninstall`, in that profile. |
| `ListPackages(profile) → s` | As `--list`, plus each package's record fields. |
| `Launch(profile, package, intent_json)` | Starts the app in that profile, in its sandbox and scope. `intent_json` may be `""` for the launcher activity, or `{"data": "<uri>"}` to open a link or file (passed to ATL's `--uri`); other intent fields come with the intent broker (tracker#1019 P13) and are `Invalid` until then. |
| `Stop(profile, package)` | Ends the app's processes. |
| `ClearData`, `ClearCache` | As the Android apps window does today, in that profile. |
| `GetAppSettings`, `SetAppSettings` | Read and replace `_registry_/<package>.settings.json` (`doc/PackageState.md`). |

### Operations

Long methods return an operation id at once and report through `OperationProgress`
(`state`: `running`, `done`, `failed`, `cancelled`; on `failed`, `details` holds `error`
(s, an error name below) and `message` (s, one plain sentence)). `CancelOperation` stops
one that has not finished; a cancelled install leaves the previous version in place.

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
