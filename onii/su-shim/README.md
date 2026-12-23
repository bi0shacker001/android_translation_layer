# su shim

Specification of ATL's profile-scoped `su` (tracker#1019 section 4.10, piece P12).
Change this file first; `su` and `ATLAppSettings.java` follow it. Version 1.

## What it is for

Some Android apps need root (they run `su -c …`, or open `su` and write commands to it,
as libsu does). Under ATL apps already run as the user, inside their Android profile's
sandbox, so "root" never means host root. The shim gives such apps a shell inside the
same sandbox and nothing more: it grants no privilege the app did not already have.

## When an app gets it

- Only when the app's settings file (`_registry_/<package>.settings.json`,
  `doc/PackageState.md`) has `"su": true`. Off by default; the settings page offers it in
  Advanced UI mode only.
- Then, while it initialises, ATL (`ATLAppSettings.current()`) puts the shim's folder
  first on the app process's `PATH` and sets `ATL_SU_ALLOWED=1`, `ATL_SU_PACKAGE` and
  `ATL_SU_PROFILE`. Without `"su": true` nothing changes.
- Installed at `<libdir>/java/dex/android_translation_layer/su-shim/su`, next to
  `api-impl.jar`; ATL also looks in `onii/su-shim/` beside the jar for build-directory runs.

## Behaviour

| Call | Result |
|---|---|
| `ATL_SU_ALLOWED` is not `1` | "su: permission denied" on stderr, exit 1, logged as refused |
| `su`, `su -`, `su 0`, `su root` | interactive `/bin/sh` reading stdin |
| `su -c CMD`, `su --command=CMD` | `/bin/sh -c CMD`; arguments after `0`/`root` or `--` become `$1…` |
| `su -v` / `su -V` | `1.0:ATL` / `1` |
| `-l`, `-`, `-p`, `-m`, `-mm`, `--login`, `--preserve-environment`, `--mount-master`, `-s SHELL` | accepted and ignored; the shell is always `/bin/sh` |
| any other user name | "su: only root (0) is available in this profile", exit 1 |

- The shell runs under `unshare -r` (uid 0 of a new user namespace, so `id` shows
  `uid=0`) when `unshare` exists and the system allows unprivileged user namespaces;
  otherwise it runs as the user. Either way it stays inside the app's sandbox.
- Every use is logged to syslog (the journal) with tag `atl-su`: `command`, `shell` or
  `refused`, with the package and profile. The command text is not logged.
- Environment, working directory and file descriptors are inherited from the app.
