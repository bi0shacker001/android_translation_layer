# ATL runtime service

`rainbow-android-service` owns Android profiles, the package registry and the shared APK
store, and starts apps in the right profile. It runs on the session bus as
`com.oniimediaworks.rainbow.Android1`, started by D-Bus activation.

- Interface and behaviour: [`doc/RuntimeService.md`](../../doc/RuntimeService.md) and
  [`dbus/com.oniimediaworks.rainbow.Android1.xml`](../../dbus/com.oniimediaworks.rainbow.Android1.xml)
  (the checked-in API spec; `tests/dbus_session.rs` fails when the live interface differs).
- Profiles: [`doc/Profiles.md`](../../doc/Profiles.md). Files on disk: [`doc/PackageState.md`](../../doc/PackageState.md).
- Design: mytop-project/tracker#1019 (piece P2).

`rainbow-android-ctl` is a small command-line client (`rainbow-android-ctl --help`).

## Layout

| Path | Piece |
|---|---|
| `src/profiles.rs`, `src/packages.rs`, `src/store.rs`, `src/archive.rs`, `src/dbus.rs` | P2 |
| `src/policy/`, `src/prompt/` | P3 cross-profile rules and question dialog |
| `src/sandbox/` | P4 sandbox per profile |
| `src/intents/` | P13 intent broker |
| `src/scopes/` | P17 resource limits |
| `src/private/` | P18 encrypted private profiles |

Built and tested in CI only (`.github/workflows/atl-service.yml`, and as part of the
Fedora and Alpine package builds).
