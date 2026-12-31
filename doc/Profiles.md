# Android profiles

Specification of Android profiles: isolated sets of installed apps, each with its own
app data, shared storage, accounts, permission answers and rules. Design and reasons:
mytop-project/tracker#1019 section 3. Anything that creates, reads or enters a profile
(ATL, the runtime service in `doc/RuntimeService.md`, the Android apps window, the
Environment Manager) follows this file; change it here first.

Version 1.

## Identity

- A profile id is 1 to 32 characters from `a-z`, `0-9` and `-`, starting with a letter.
- `personal` is reserved for the default profile. It always exists and cannot be
  deleted, locked, paused or made disposable.
- Ids never change. The name shown to people (`name` below) can.

## Layout

`<base>` is the data base from `doc/PackageState.md` (`$ANDROID_APP_DATA_DIR`, default
`~/.local/share/android_translation_layer/`).

| Path | Meaning |
|---|---|
| `<base>/` | The **profile base** of `personal`. Existing installs are this profile with no migration. |
| `<base>/profiles/<id>/` | The profile base of every other profile. |
| `<profile base>/…` | Exactly the per-package layout of `doc/PackageState.md` (`_installed_apks_/`, `<package>_/`, `_registry_/`), relative to the profile base. |
| `<profile base>/storage/` | The profile's shared storage (Android's external storage), see "Shared storage". |
| `<base>/_profiles_/<id>.json` | The profile record (below). `personal.json` may be absent; then the defaults below apply. |
| `<base>/_profiles_/.last-user-id` | The highest Android user id handed out so far (a decimal number), so a deleted profile's id is never given out again. |
| `<base>/_apks_/<sha256>.apk` | Content-addressed APK store. A profile's `_installed_apks_/<package>.apk` is a hard link to the file here when both are on one file system, else a copy. The store file is removed when no profile links it. |

Only the runtime service writes `_profiles_/`, `profiles/` (creating or removing a
profile base) and `_apks_/`. ATL reads them.

## Profile record `<base>/_profiles_/<id>.json`, version 1

```json
{
  "version": 1,
  "id": "work",
  "userId": 10,
  "name": "Work",
  "kind": "work",
  "color": "#2e7d32",
  "securityProfile": "strict",
  "state": "active",
  "created": "2026-12-23T23:00:00Z"
}
```

- `userId`: the Android user id apps in this profile see (below). Never reused.
- `kind`: `personal`, `work`, `private`, `disposable` or `custom`.
  - `work`: one switch pauses the whole profile (`state` = `paused`).
  - `private`: data stored encrypted; `state` is `locked` until unlocked, and the
    profile's menu entries, launcher results and notifications are hidden while locked.
    The encryption mechanism is chosen by tracker#1019 piece P18 and recorded here when
    built. A new private profile starts unlocked, as Android's private space does after setup.
  - `disposable`: the runtime service deletes the profile when its last app process ends.
- `color`: `#rrggbb`, used for badges and the colour bar in lists.
- `securityProfile`: the name of the security profile (Environment Manager, tracker#1008
  section 12) whose rules apply to this profile's cross-profile requests. Defaults:
  `everyday` for `personal`, `custom` and `disposable`; `strict` for `work` and `private`.
- `state`: `active`, `paused` or `locked`.
- Unknown keys are kept when the file is rewritten. Writers replace the file atomically
  (temporary file in `_profiles_/`, then rename). Readers must not follow symbolic links
  for `_profiles_/`, `profiles/` or the files in them.

## Entering a profile (ATL)

- ATL takes the profile from `--profile <id>`, else from `ATL_PROFILE`, else `personal`.
- ATL never creates a profile. An id that is not valid, or has no profile base (other
  than `personal`), exits with status 2 and one line on stderr. A profile whose `state` is
  `paused` or `locked` exits with status 3.
- With a profile other than `personal`, ATL uses `<base>/profiles/<id>/` wherever it used
  `<base>` before, including `--install`, `--list`, `--uninstall` and `--inspect`'s
  installed-copy lookup.
- ATL does that by setting `ANDROID_APP_DATA_DIR` to the profile base for its own process and
  `ATL_PROFILE` to the id (also in `personal`), so code in ATL and child processes see one
  answer. Outside `personal` it also sets `ATL_DATA_ROOT` to the data root; an ATL process
  that finds `ATL_DATA_ROOT` takes the data root from it instead of `ANDROID_APP_DATA_DIR`. Menu entries and D-Bus service files it writes for a profile other than `personal`
  start ATL with `ATL_PROFILE=<id>` and the data root as it was given, never the profile base.
- A profile other than `personal` needs both its profile base and its record; either missing
  is "no such profile" (status 2). A profile base, record or the directories holding them that
  exist but that this process may not open (permission denied) is refused with status 3, like a
  paused or locked profile, never reported as missing.
- When ATL refuses a profile and its command line carries `--gapplication-app-id` (every menu
  entry and D-Bus service file ATL writes does), it also posts one desktop notification
  (`org.freedesktop.Notifications.Notify`, app name "Android apps", hint `desktop-entry` =
  `com.oniimediaworks.rainbow.AndroidApps`) naming the app from its menu entry and saying why:
  the profile is paused, locked, not active, can't be opened, no longer exists, or the id is not
  valid. Hints `x-rainbow-android-app-id` and `x-rainbow-android-profile-failure` (`paused`,
  `locked`, `inactive`, `denied`, `missing`, `invalid`) carry the same for tests and shells. The
  exit status does not change. A plain command line only gets the line on stderr.

## Application and window id

| Profile | GApplication id, Wayland app id, `StartupWMClass`, menu entry file name |
|---|---|
| `personal` | `<package>` (unchanged) |
| any other | `<package>.p_<id>`, with every `-` in the id written as `_` |

GApplication ids must be valid D-Bus names, so no other separator is used. The app's cache directory follows the
same id: `/tmp/atl_cache/<package>/` in `personal`, `/tmp/atl_cache/<package>.p_<id>/` elsewhere. The same app
can run in several profiles at once because the ids differ. Menu entries for profiles
other than `personal` are named `<App label> (<profile name>)` and carry
`X-Rainbow-Android-Profile=<id>` beside `X-Rainbow-Android-App=true`.

Every menu entry has the desktop actions `app-info` ("App info") and `uninstall` ("Uninstall"),
which run `rainbow-android-apps --app <package>` and `rainbow-android-apps --uninstall <package>`,
with `--profile <id>` added outside `personal`. The Android apps window opens that profile's own
copy (uninstall asks first) and, when the profile is missing, paused or locked or the app is not
installed there, stays on its list and says so instead of opening another profile's copy.

## Android API behaviour

- `UserHandle.myUserId()` and `Process.myUserHandle()` identify the app's profile: `0`
  for `personal`, otherwise a stable small integer kept in the profile record as
  `userId` (written by the runtime service when it creates the profile, starting at 10).
- `UserManager.getUserProfiles()` returns the app's own profile, plus the other profiles
  the app may start itself in under the rules (`atl.intent.start` to the same package).
- `CrossProfileApps.getTargetUserProfiles()` returns the same list without the app's own
  profile; `startMainActivity` sends an `atl.intent.start` request.
- `UserManager.isManagedProfile()` is true in a `work` profile.

## Shared storage

`<profile base>/storage/` is the profile's external storage (`Environment.getExternalStorageDirectory()`
and friends), created on first use. `MediaStore` indexes it, and new items an app adds
through `MediaStore` go there (`Pictures/`, `Movies/`, `Music/`, `Download/`, `Documents/`
by default), unless the item's first relative-path part names one of the app's writable
folder grants, in which case it goes into that host folder. `Android/data/` and
`Android/obb/` inside it are not indexed; a folder with a `.nomedia` file is left out of
the image, video and audio collections. Symbolic links are never followed.

### Folder grants `<profile base>/_registry_/<package>.folders.json`, version 1

Host folders reach an app only by grant, and a grant is **per app**, not per profile.

```json
{
  "version": 1,
  "folders": [
    {"name": "Pictures", "path": "/run/user/1000/doc/1a2b3c4d/Pictures", "documentId": "1a2b3c4d", "writable": false}
  ]
}
```

- Written by the Android apps window (Screen C, "Folders") after the person picks a
  folder through the document portal; ATL only reads it. Writers replace it atomically.
- `path`: the folder's resolved path (the document portal path in normal use). Entries
  whose path is not absolute or not an existing directory are ignored.
- `name`: shown to the app as the folder's name and bucket (`MediaStore`
  `relative_path` starts with it); defaults to the last part of `path`.
- `documentId`: the portal document id, so the grant can be revoked and re-resolved.
- `writable`: whether the app may add, change or delete files there. Default false.
- `MediaStore` answers from the profile's shared storage plus this app's granted
  folders; files keep their real path in `_data`. ATL makes no links in shared storage
  for grants, so another app in the profile does not see them. The sandbox (tracker#1019
  P4) binds each granted `path` into that one app's sandbox.
- No file, an unreadable file, a symbolic link or another `version` means no grants.

## Clipboard

- ATL offers every clip it copies with the extra MIME type
  `application/x-rainbow-android-profile`, whose value is the profile id it was copied in.
  A clip without it was copied on the host.
- In `personal`, clips are offered in their normal forms (text, HTML, images, URI lists),
  so host apps paste them as before. In any other profile, the clip is offered only as
  `application/x-rainbow-android-clip` (ATL's packed form: version, count, then each
  MIME type and its bytes) beside the profile marker, so host apps see nothing to paste.
  This keeps profile clips out of host apps' paste menus; it is not a hard wall, because
  the packed form is still on the desktop clipboard. A hard wall needs the runtime
  service to hold cross-profile clips.
- Pasting a clip from the same profile is always allowed, and so is `personal` pasting
  from the host (ATL's behaviour before profiles; every shipped rule set allows it). Any
  other paste across a boundary sends `atl.clipboard.paste` (target: the source profile,
  or `host`; payload `mime`); no runtime service means refused.
- Copying out of a profile other than `personal` to the host has no service name yet;
  until one is agreed, such clips never reach host apps in a readable form.

## Requests that cross a profile boundary

ATL never performs these itself. It sends them to the runtime service's `Request` method
(`doc/RuntimeService.md`), which checks them against the profile's rules and performs or
refuses them. With no runtime service reachable, every such request is refused, and
actions inside the same profile work as before.

| Service name | When ATL sends it | Target |
|---|---|---|
| `atl.intent.send` | A share (`ACTION_SEND`, `SEND_MULTIPLE`) whose chosen target is in another profile or the host | profile and package, or `host` |
| `atl.intent.view` | Opening a link or file in another profile or the host | profile and package, or `host` |
| `atl.intent.start` | Starting an activity of an app in another profile (`CrossProfileApps`, explicit cross-profile intent) | profile and package |
| `atl.clipboard.paste` | Reading clipboard content that was copied in another profile or on the host | source profile or `host` |
| `atl.file.open` | Opening a host file picked outside the profile's grants | `host` |
| `atl.notification.show` | Posting a notification while the profile is paused or locked | own profile |
| `atl.install` | An app (a store such as Aurora) asking to install or update a package | own profile |

In rules these appear as `svc`; `src` and `dst` are `atl:<id>` or `atl:<id>/<package>`
and `host` (FibreWall policy format, rule shape `decision src dst svc extra`).
