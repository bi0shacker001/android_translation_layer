# PackageInstaller fixture

An original test app for ATL's bounded `PackageInstaller` (one app per session: one APK, or a
signed APK set written as several files) (host-confirmed installs,
`doc/RuntimeService.md` `atl.install`). It declares `REQUEST_INSTALL_PACKAGES` and prints one
marker per checked behavior through logcat/stdout. It commits bytes that are not an APK, so the
runtime service refuses the file before it would show its question: the run needs no person and
no host install happens. A real confirmed install is a separate manual check (below).

## Build on the designated runners

Same pattern as `tools/fixtures/activity-theme`. Set `ANDROID_JAR` and `BUILD_TOOLS`, then from
this directory:

```sh
mkdir -p build/classes build/dex
"$BUILD_TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest AndroidManifest.xml -o build/package-installer.apk
javac --release 8 -cp "$ANDROID_JAR" -d build/classes InstallerFixture.java
jar cf build/classes.jar -C build/classes .
"$BUILD_TOOLS/d8" --lib "$ANDROID_JAR" --min-api 23 --output build/dex build/classes.jar
(cd build/dex && zip -j ../package-installer.apk classes.dex)
```

## Run

Install the APK into a profile with the Android apps window or
`rainbow-android-ctl install <profile> build/package-installer.apk`, then start it **from the
Android service** (`rainbow-android-ctl launch <profile> org.atl.fixtures.packageinstaller`), so
that the service knows the app by its systemd scope. A copy started by hand is not in a scope and
its request is refused (the status is then a failure with a "not allowed" message, which is the
correct outcome for that case, but not the one this fixture checks).

Expected markers, in this order:

```text
ATL_PKGINSTALLER_CAN_REQUEST_true     (false when the service cannot be reached)
ATL_PKGINSTALLER_INSTALLER_null       (installed from a file, so the installer is unknown)
ATL_PKGINSTALLER_INHERIT_REJECTED
ATL_PKGINSTALLER_SESSION_LISTED
ATL_PKGINSTALLER_OFFSET_WRITE_OK
ATL_PKGINSTALLER_SPLIT_STAGED
ATL_PKGINSTALLER_ABANDON_OK
ATL_PKGINSTALLER_STATUS_SESSION_MATCHES
ATL_PKGINSTALLER_STATUS_TERMINAL_4    (STATUS_FAILURE_INVALID: not an APK; 1 when the service is missing)
ATL_PKGINSTALLER_COMPLETE
```

`STATUS_NOT_TERMINAL_*`, `STATUS_NEVER_DELIVERED`, a success status, or `*_UNEXPECTEDLY` fails the run.

With `ATL_FIXTURE_STORE_SETS="name|a.apk,b.apk;name|…"` it instead commits each listed set
through its own session, in order, and prints `ATL_PKGINSTALLER_STORE_CASE_<name>_STATUS_<n>`
and `…_CLEAN` (the session's staged files are gone) for each. The headless check
(`.github/atl/tests/compat/atl_compat.py`, `store_sets`) runs it in a Work profile with a
complete set, a declined set and six mixed or incomplete ones.

## Manual check of a confirmed install (not in CI)

Needs a display and a signed APK of a second app. Change `commit` to use that file; the host
question must appear outside the Android app, Cancel must give `STATUS_FAILURE_ABORTED` (3) with
nothing installed, and Install must give `STATUS_SUCCESS` (0) only after the app shows up in
`rainbow-android-ctl packages <profile>` with `source` `app:org.atl.fixtures.packageinstaller`.
No result for this check is recorded yet.
