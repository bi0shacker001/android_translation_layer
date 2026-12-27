# ATL fork baseline

> Historical fork baseline. The Fedora 43 build scripts are preserved for provenance; the current
> package/native qualification workflow is `.github/workflows/atl-fedora.yml`. The historical Java
> and IME fixtures are still useful focused source regressions.

This checkout preserves the original Git history of the Android Translation Layer
at [upstream master snapshot b87f0455][upstream]. The GitLab default branch and
`refs/heads/master` both resolved to
`b87f0455fda749b8138eba52dee45e0105861656` when the fork was seeded.
`upstream/master` tracks GitLab and `fork/fedora-baseline` carries this patch
stack. The local upstream remote has a disabled push URL. There is no confirmed
fork destination. Configure a separate `origin` when an approved destination
is available.

## Fedora build inputs

The GitHub Actions workflow uses a Fedora 43 x86_64 container on the Ubuntu
24.04 hosted runner. It is available for pull requests and manual dispatch.
Upstream's GitLab CI delegates its master builds to Alpine aports and its CTS
runs to the website project. It uses a separate merge-request formatter job.
This Fedora job covers the Meson build and a single launch smoke test.

| Component | Role and pin |
| --- | --- |
| Fedora native stack and build tools | The workflow pins the Fedora 43 OCI digest and resolves packages from the Fedora 43 release and updates repositories. The RPM manifest records exact installed versions per run. These repositories are not archived RPM mirrors. |
| Meson, Ninja and native toolchain | C/C++, pkg-config, GCC/binutils, plus GLib resource, D-Bus and marshal generators, Wayland scanner, and JNI headers. ATL needs GTK 4.14 or higher, EGL/GL, Wayland protocols 1.12 or higher, OpenXR and Vulkan headers, ALSA, FFmpeg's libavcodec 59 or higher and libswscale, libportal, SQLite, DRM, GUdev, WebKitGTK 6, libsecret, speech-dispatcher, and Fontconfig. |
| Bionic translation | The commit in `ci/fedora/sources.sh` supplies `libc_bio` and `libdl_bio`. Its host dependencies include EGL, elfutils, libbsd and libunwind 1.8 or higher. |
| Standalone ART | The commit in `ci/fedora/sources.sh` provides the JVM, Android bootclasspath JARs, JNI libraries, `libandroidfw`, and `dx`. The ART build also consumes ICU, libcap, expat, LZ4, OpenSSL, libunwind, and zlib headers. Build ART using the checksum-pinned Temurin JDK 8 tarball. |
| wolfSSL/JNI | Build before ART using upstream-recommended wolfSSL v5.8.2-stable, pinned to its peeled commit in `ci/fedora/sources.sh`. |
| ATL Java and JNI generator | The Fedora 43 JDK 21 compiles ATL Java sources to the Java 8 target used by ART's `dx`. ASM and ASM Tree 9.8 and GNU getopt 1.0.13 use explicit Meson paths and SHA-256 digests. |
| Optional features | The job omits GTK layer shell and uses the framework resource APK already tracked by ATL when `aapt` is absent. Optional OpenSL ES is outside the smoke build. Its inspected upstream HEAD is `c6982620c7dadeb90220b23c575b25eeffda765f`. |

The runner checks the official AdaptiveIconDemo APK against both its pinned
source revision and SHA-256. The smoke test starts Xvfb and a private D-Bus
session, launches the activity using the installed ATL executable, and requires
a visible window from that process after a short settling period. This checks
basic runtime startup. Visual fidelity, input, IME, and Wayland need their own
checks. Collect the RPM list and build, Xvfb, and ATL logs from each run. The
first GitHub Actions execution is still pending.

## License and fixtures

The root `LICENSE.txt` contains GNU GPL version 3. Preserve the Git history,
copyright notices, and per-file license headers, including LGPL notices on
imported code. ART and bionic are separate upstream projects. Consult their
source-level notices, including AOSP components and bundled libraries, as well
as wolfSSL/JNI and other toolchain licenses before distributing binaries.
The CI artifact is for logs and package inventory. For a future binary release,
retain applicable notices and arrange the corresponding source for the exact
distributed build and downstream changes.

The [official fixture repository][fixtures] has a mixed-license inventory.
CI retrieves the single AdaptiveIconDemo fixture directly from that repository.
The fixture revision includes the source patch. Review per-fixture attribution
and permissions before redistributing any APK. Keep new regression fixtures
original or sourced from the official ATL fixture repository.

## Integrate the three patch stacks

All three patches start at the verified GitLab baseline. Snapshot the exact
tip from each owning checkout before integration. At initial handoff, the
framework branch `compat/framework-ui` was captured at
`cf0183a022744e6ffb03f14cb52b7c856ccf8c00` and input branch
`compat/input-bridge` at `5d8c88a42c7814a28f72ee4efd4c10ebd6fafdd7`.
This checkout stores those commits at `refs/integration/framework-ui` and
`refs/integration/input-bridge`. Use the handoff commit on
`fork/fedora-baseline` as the third tip. Confirm the owner-approved final tips
if a lane has since advanced.

Create a separate integration branch from the baseline topic tip. Merge the
approved framework tip first and input tip second to preserve commit history.
Verify each tip descends from the common baseline with `git merge-base
--is-ancestor`, and review each stack with `git diff --check <base>..<tip>`.
Keep the Fedora workflow and scripts in the baseline stack. Any shared Meson
target, dependency, or fixture registration belongs in one integration commit
after confirming the target names and assertions with both compatibility lanes.
Run the Fedora build and smoke on the baseline and combined candidate on the
same runner type. Add the framework and input owners' targeted checks before
promoting the combined branch. A successful Fedora smoke alone does not
establish that the compatibility changes work.

To follow upstream, fetch GitLab into `upstream/master`, compare it with the old
pin and inspect changes to the dependency and CI entry points. Create a new
integration candidate incorporating the new upstream tip and preserve existing
topic tips until the new candidate passes. Record the upstream SHA and all
three patch tip SHAs with each candidate.

[upstream]: https://gitlab.com/android_translation_layer/android_translation_layer/-/commit/b87f0455fda749b8138eba52dee45e0105861656
[fixtures]: https://gitlab.com/android_translation_layer/atl_test_apks/-/tree/061e32a3172c8167b1746768d098f0e62d8f564b
