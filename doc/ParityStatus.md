# Android and Waydroid parity qualification

This is a test inventory, not a claim of Android compatibility. ATL translates
Android APIs to native Linux services instead of booting a complete Android
system. The comparison includes the documented Waydroid workflows
(https://docs.waydro.id/), not a requirement to duplicate its container
implementation.

## Baseline evidence

Develop `0a6d155441f7ef26b5fcd7b25a70417fd19899a7`, Fedora 45
[run 53050993720](https://github.com/bi0shacker001/android_translation_layer/actions/runs/53050993720):
125 passing, five skipped and one known Unity crash, out of 131 result rows.
The Fedora compatibility artifact `18366301674` has SHA-256
`803fa2978f7064a0adae63946cad9da9560fd355501c417af04a35650836e27c`.
Alpine edge [run 53050995927](https://github.com/bi0shacker001/android_translation_layer/actions/runs/53050995927)
and runtime service [run 53050252875](https://github.com/bi0shacker001/android_translation_layer/actions/runs/53050252875)
also completed successfully. These are CI checks, not release-device tests.

- Package lifecycle: file inspection, install, signer/version checks, package
  identities, data paths, uninstall/keep-data and menu entries have exercised
  fixtures. The CLI bundle test exercises splits, split assets and OBB placement.
  Service tests exercise local split-set replacement and refusal paths.
- Store-requested package sessions: the real session/status callback fixture
  installs and updates an APK while retaining data, accepts an approved
  base+language split set, and checks decline and invalid-set refusal. This does
  not establish store login, catalog browsing, download or update success.
- Profile inventory, separate profile data directories, profile launch IDs and
  menu entries have exercised fixtures. This is not OS-enforced sandbox proof.
- Text/image desktop clipboard and framework/API smoke fixtures have passed.
  Actual camera capture and gamepad hardware checks were skipped in this run.

## Rendering acceptance

Aurora Store 4.8.4 (version code 76) is pinned as a Fedora fixture. Its actual
Welcome page source has a Compose LazyColumn with six distinct LinkListItem
rows. See upstream [WelcomePage.kt, 4.8.4](https://gitlab.com/AuroraOSS/AuroraStore/-/blob/4.8.4/app/src/main/java/com/aurora/store/compose/ui/onboarding/WelcomePage.kt).
The baseline artifact `screens/com.aurora.store_76.png` visibly overlaps all six
rows, matching the reported installed version. Its launch check nevertheless
passed because the process remained alive with a nonblank window at 25 seconds.
That check is not visual acceptance.

The RenderNode layout/translation regression exercises initial placement,
same-size movement, unchanged bounds, and independence of property translation
from layout offsets. Its passing result does not replace visual confirmation.
After a native build, repeat the exact Aurora fixture, inspect the screenshot for
six distinct correctly positioned link rows and the Welcome heading, exercise
scroll and resize, and complete Next/Skip and onboarding interaction in a test
profile. Also re-check other Compose apps. Do not mark the reported rendering
defect resolved before this evidence is available.

## Open parity areas

- Real Android app stores: graphical discovery, authentication, reliable
  download, install/update/uninstall, multi-APK delivery and integration with
  host management. Droid-ify catalog appeared populated in the baseline capture;
  zero TLS startup handshake errors do not prove an installation.
- Native Android Apps management UI: actual KDE, Lavender and Lilac acceptance,
  source/catalog/update checks, and consistent disabled/unavailable states.
- Cross-app and host intents, document/file sharing and policy decisions:
  general intent broker and cross-profile request policy remain incomplete.
- Actual per-profile/process sandbox enforcement, resource scopes/lifecycle,
  and encrypted private profiles: the corresponding service modules are
  placeholders; data-path separation is not an equivalent security boundary.
- Android graphics, input, accessibility, window/resizing, IME, camera,
  hardware, notifications/background execution, and framework coverage:
  broaden the acceptance matrix beyond startup and API fixtures.
- Waydroid-like operational workflows (full Android UI, shell/ADB diagnostics,
  system image management/OTA, optional Google services, shared storage,
  backup/restore, and container lifecycle) need explicit equivalents or
  supported-scope decisions. Do not infer equivalents from smoke tests.

Apply the existing tracked specification and its acceptance criteria. Any
remaining compatibility requirement needs an explicit capability test, not
only a green build or a nonblank window.

## Paired Android reference capture

Dispatch the native Fedora workflow at an immutable develop revision with
`differential=true`. The optional Android reference job uses a fresh hosted
API 35 x86_64 AVD with no account, and the exact same checksum-pinned Aurora 4.8.4
and Droid-ify 0.7.9 fixtures downloaded by the native jobs. The ATL capture uses
the native package from that run, a separate temporary app data directory for
each test, and `--sdk-int 35`; its normal compatibility smoke still runs with
the default advertised SDK. The Android Google APIs system image and ATL are
not identical implementations; record the image/API/ABI and actual capture
dimensions instead of treating platform-specific window decorations or text
metrics as defects automatically.

Each pair records startup screens, fixture SHA-256, PID-filtered Android
logcat failure/stack lines or ATL Java/native failure/stack lines, and one
noncredential interaction (Aurora Next; Droid-ify Updates). OCR locates a unique
confident target; ambiguous/missing targets are reported without clicking.
After capture requires manual review for correct navigation, no overlapping
rows, and unexpected dialogs; changed pixels are not proof of successful
navigation. The artifacts are `android-reference-api35-x86_64` and
`atl-compat-fedora45-x86_64/differential`. The reference scripts intentionally
reject local or unspecified Android devices, verify input fixture hashes and
use disposable CI data. The first paired run must be inspected before adding
claims to the inventory or declaring an app supported.

If the AVD setup fails, its evidence includes the setup stage and exit status.
Use `android_reference_only=true` to retry the reference and fixture jobs
without rebuilding the native matrix. Pair results across runs only after
verifying identical APK hashes and unchanged ATL runtime source; record each
run and source revision separately.

The first completed Android reference
([run 53244849224](https://github.com/bi0shacker001/android_translation_layer/actions/runs/53244849224),
artifact `18443279644`, SHA-256
`b64981dd899996465bbfb01d103e0613ecb4a4201fc16628882c8f5f61e92f20`)
booted API 35 x86_64, with both store APK digests verified. Aurora's screenshot
shows the Welcome heading and six separate rows; Droid-ify's screenshot shows
the Android notification permission prompt. Both remained alive and recorded
no matching exception/stack lines. The first run did not click either target
because full-screen OCR could not uniquely read them. Subsequent capture uses
the Android accessibility hierarchy when available, and a bounded OCR crop
for the small Aurora Next label, and declines the notification prompt in the
synthetic profile before testing app navigation.

The second Android capture
([run 53245651790](https://github.com/bi0shacker001/android_translation_layer/actions/runs/53245651790),
artifact `18444656732`, SHA-256
`77ba00c9fae62ccb8c208b6988380f5794470effd49851047ad56e16fbb33f56`)
booted API 35 x86_64 at 1280×800, and its synthetic probe passed parcel,
private file, public RenderNode positioning/recording, resume, and layout.
However, all screenshots were obscured by a Pixel Launcher system ANR,
so none of the input interactions is verified. Use an official plain AOSP
API 35 x86_64 image with the display configured before boot. The capture
flags system ANR overlays instead of treating them as valid app interactions.
A reference-only retry may reuse `reference_fixture_run` and
`reference_fixture_sha` from the original paired run; the workflow verifies
run identity and unchanged fixture source before downloading its exact
archive. This preserves the generated APK's signer and digest for an actual
pair without recompiling the native runtime.

The synthetic portable probe activity uses only public Android API for
RenderNode layout/recording, parcel round-trip, private files, view layout,
lifecycle, actual input callback and clipboard. It additionally logs the API
and ABI inside the process. Pair a generated probe APK only within the same
fixture artifact: build-fixtures.sh generates a temporary signing key, so its
digest is not reproducible across independent fixture builds. The next
differential dispatch runs native Fedora and the Android reference, without
unrelated Alpine rebuilds; the regular native qualification still includes
Alpine. Portable probe results are observations, including genuine API
failures, not a claim of parity until both sides run.

Public evidence must be redistributable. Other app binaries that users are
authorized to run can be tested in isolated runtimes with synthetic data,
including proprietary applications. A hosted ephemeral runner is an option
only where the official download and terms permit the test, keeping the APK,
screenshots and raw logs on that runner and emitting only generic redacted
platform metrics; otherwise use a private runner. Do not use real user
credentials, bypass app integrity checks, or inspect proprietary app internals.
Compare observable platform behavior.


### Optional proprietary local startup

Obsidian's [license overview](https://obsidian.md/license) allows free use
without an account; its [official Android download](https://obsidian.md/download)
links to the publisher's Obsidian 1.16.2 APK. The exact
[publisher release](https://github.com/obsidianmd/obsidian-releases/releases/tag/v1.16.2)
lists SHA-256 `aaf65feb8b1b2dc0f7766c24b9e8490a8e45acb654be3b4943b34f83314b534c`.
With `differential=true` and `proprietary_smoke=true` each ephemeral runner
independently downloads that official binary into a fresh temporary directory
and verifies the digest. Android also verifies the APK signature and public
package identity before installing; ATL requests its normal certificate
validation on launch. No proprietary APK is added to the fixture archive.
Only `proprietary-metrics.json` is retained, with generic alive/nonblank,
recognized local setup control, input and failure-category metrics. The
APK, screenshots, OCR/accessibility data, and raw logs never enter public
artifacts. No real vault, credential, account, sync, remote session or
service action is used. A recognized local vault setup control may be
clicked to observe navigation only; no permissions are granted and no vault
is configured. Failure observations are not release qualification.

To avoid rebuilding an unchanged runtime merely to check a proprietary app,
`ATL proprietary native smoke` can reuse a completed native Fedora test RPM
from a specified run and source SHA. The workflow reads the run provenance,
checks out the exact harness revision, refuses any differencing runtime or
packaging source outside its test/documentation allowlist, verifies the RPM
artifact's internal source revision and checksum, and runs in a separate
Fedora container with no publishing permissions. Only generic metrics and
harness/runtime provenance are uploaded.

The plain AOSP reference retry (run 53246420071, artifact 18445086649,
SHA-256 `68758eda8012380e063923eebb187b69a3b9d764ecf8f44216fca292ebc6a342`)
reused the exact fixture artifact from run 53245651790 at source
`187257d738112bca310d27c7f540fb50eca83600`. API 35 x86_64 and 1280×800
booted without the earlier launcher ANR. Aurora Next, Droid-ify Updates
(after declining the notification permission), and the portable Check
button all received actual taps; the processes remained alive, pixels
changed, and the portable probe explicitly passed input callback and
clipboard in addition to its five startup checks.

The same publisher Obsidian APK passed digest, signature, package identity
and install on the AOSP reference, but the original implicit launcher step
failed without useful crash-category evidence. Native isolated Fedora
run 53246633434 (artifact 18444143165, SHA-256
`5f71febafd183e5e81df67d94aa25f9b87afa5d9b53bb2a52fd2fd6d45c6930f`)
reused runtime source `166a005dab479c1ae7684bfd157a7a318021f167`; its
process died before a visible window (five missing-method category lines,
two native-crash category lines). Neither is a qualified app launch.
The retry uses explicit package-manager launcher resolution, checks process
and focus despite launch wait timeouts, and retains only bounded public
platform symbol names, never signatures, proprietary symbols or raw traces.

Native proprietary retry 53247125349, artifact 18445410981 (SHA-256
`2edde570955bcbd60e128fb489b6ff653db570ccf492f31e349302d27e4bb867`),
verified unchanged runtime `166a005dab479c1ae7684bfd157a7a318021f167`
and harness `e6ab5ae0648941829d9d0b1de1f89e21eb8411d4`.
The process still exited before a visible window; the constrained symbol
extractor identified `android.os.Bundle#getParcelable`. ATL supplied only
the older one-argument overload. The API-33 typed Bundle lookup and its
Intent forwarding now use the existing eager map and type-checked cast,
with a public-API probe for direct and supertype matches, nullable keys,
missing/null/wrong values, null class rejection, and the legacy overload.
The [AOSP Android 15 source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r1/core/java/android/os/Bundle.java)
and adjacent BaseBundle and Intent implementations are the source behavior
reference (Apache-2.0). This change does not rely on proprietary app
internals. Native qualification and exact app retest are required before
claiming compatibility.

Exact native pair run 53247247708, artifact 18444114908, checksum
`6de88f9106a58bb5b62dc6e9e6a00a97264f358fe1fd7dfb4b5c4d9a72ec9490`
used the Fedora runtime at `166a005dab479c1ae7684bfd157a7a318021f167`
and original exact fixture artifact at run 53245651790 (source
`187257d738112bca310d27c7f540fb50eca83600`). All APK hashes, API and ABI
match the plain AOSP pair. Aurora exited with missing
`JobScheduler.forNamespace(String)`, Droid-ify with missing
`PackageManager.PackageInfoFlags`, before a visible window. The portable
probe passed parcel, private file, resume and layout but failed public
`android.graphics.RenderNode` class resolution. Its native screenshot
showed a low-contrast Check label (near-white on white), so no click
occurred; neither input nor clipboard is verified by that native run.

The AOSP proprietary reference retry 53247127454, artifact 18445536725
(checksum `8d3ce71334687ea9678d772de4de8f1b9c2bd2d13da7e1bea28fc5f31cbdddbf`)
verified the exact publisher APK, signature and explicit launcher,
then observed a live, focused nonblank 1280×800 window. No recognized
local setup control was clicked. This establishes that the earlier
Android launch failure was in the implicit launcher harness.

The JobScheduler change implements API-34 namespace-scoped scheduling,
lookup and cancellation instead of a scheduler alias, with completion
routed to the original namespace and per-occurrence running state.
Its reference is AOSP android-15.0.0_r1's
apex/jobscheduler/framework/java/android/app/job/JobScheduler.java.
The PackageInfoFlags change preserves the full long mask and implements
legacy-supported package info, installed packages and archive queries.
Upper 32-bit query flags are explicitly rejected until the current
integer-based parser/registry learns their semantics; no silent
truncation. See AOSP android-15.0.0_r1
core/java/android/content/pm/PackageManager.java for the API contract.
The portable probe and native compatibility gates test namespace
same-ID isolation and cancellation, long flag round-trip and equivalent
legacy/typed package lookup. Native/store retests are required before
calling them compatible.

The public `android.graphics.RenderNode` adapter now records real GSK
display lists using ATL's existing hidden `android.view.RenderNode`,
rather than aliasing a software canvas or returning a stub. The API-29
subset covers layout bounds, independent translation, begin/end/discard,
recording size, hardware canvas, nested-node recording and software canvas
rejection. A portable fixture draws an actual nested two-color display list
for screenshot inspection; a mandatory native probe checks the lifecycle
and position contract. The remaining public RenderNode transform/property
surface and full Android renderer semantics are not claimed. Reference:
AOSP android-15.0.0_r1 graphics/java/android/graphics/{RenderNode,
RecordingCanvas,Canvas}.java (Apache-2.0).

### Verified visual results and follow-on API inventory

Native Fedora artifact 18443684710 from run 53244590673, source
`166a005dab479c1ae7684bfd157a7a318021f167` (checksum
`2564e470fe5399b91b50fa4e555861537efb7cebb0fa43b0c145a476c5d01ca1`),
contains actual Aurora Store 4.8.4 Welcome screenshot at the default ATL
SDK: the six rows are distinctly separated, matching the AOSP reference
instead of the reported overlap. This verifies the legacy RenderNode bounds
fix in an installed runtime. The default-SDK Droid-ify screenshot shows its
catalog but still has merged tab labels, thick card/toolbar borders and
low-contrast text. These are visual discrepancies, not qualified parity.
The API-35 startup comparison remains a separate, stricter test.

The portable typed Parcelable check passed on stock AOSP API 35
(artifact 18445048013, checksum
`1e763e1697170cae6ce0d0cbea8801f4bb4580531179b1f23252edf3f7755fa8`).
The following reference check also passed the real same-ID job namespace
isolation/cancel and package flag queries (artifact 18444534787, checksum
`443744d0df36cb0f56c29c3c82c7930c4f5f2e6c4ca32d2e60844bc930890d70`).
Native results for these revised fixtures are pending.

A linkage inventory compared the actual framework DEX in native RPM
artifact 18443749297 (exact source `166a005dab479c1ae7684bfd157a7a318021f167`)
to official Android SDK 35 stub classfiles. Selected unmatched direct
public method descriptor counts: Bundle 10/71, Intent 42/137,
PackageManager 83/160, JobScheduler 7/13, JobInfo.Builder 16/30,
JobParameters 14/17, Canvas 49/116, WebView 112/151.
Public RenderNode and RecordingCanvas were entirely absent.
SDK classfile names absent in this particular ATL framework jar:
android.os 73/143, android.content.pm 38/70, android.app.job 2/9,
android.graphics 92/197, android.webkit 42/60.
These are baseline linkage observations, not percentage parity:
other runtime jars or inherited definitions may supply some signatures,
and present methods can still be incomplete/stubs. Prioritize observed
launch/interaction failures and actual native tests before extending APIs
speculatively. The API 34 JobParameters accessor is
`getJobNamespace()`, and the API 33 PackageInfoFlags superclass is
`PackageManager.Flags`; both ABI details are now retained.

The 331f363 corrected candidate removes Java lambdas from the runtime
implementation after native Fedora and Alpine's old dx compiler reported
`invalid opcode ba (invokedynamic requires --min-sdk-version >= 26)`.
The replacement preserves scope and callback behavior. Java-8 compile
and bytecode checks of the affected classes show no invokedynamic and the
controlled namespace logic regression still passes. Native build/retest
was dispatched on the corrected source.

AOSP artifact 18446506053 from that candidate (SHA-256
`f022dfd02a716de518ac971bf4bcec63f31b0ecdace9d8e21e228bea3d2cc6aa`)
passes the ten portable checks and shows the nested colored display list:
blue parent 120×70 at (24,325), pink child 60×40 at (59,340), exact
35×15 relative offset. Aurora Next and Obsidian's initial visible
window remain reproducible. This time the exact Droid-ify APK produced
a stock Android RuntimeException in Cache.ensureCacheDir after notification
permission denial and showed the launcher despite a residual process.
The earlier AOSP run's identical app APK did successfully navigate the
Updates tab. This is a reference-app intermittent failure, so do not
attribute it to ATL. The comparator now checks actual window ownership
and observed fatal exceptions, not merely PID survival.

Corrected native paired run 53250620486, artifact 18446403216
(SHA-256 `85afc764c6388d24afe1d2a0564208838ce8d25e9f1262786c55bd3ff209734a`),
used exact 331f363 native RPM and exact original fixture archive from
53249044677. The portable app passed all eight startup checks, including
the previously missing modern API families. Its actual rendered blue
parent 120×70 at (24,178) and pink child 60×40 at (59,193) match the
Android pixel counts (6000/2400), dimensions and relative offset (35×15).
The Check button is still low contrast; no input callback/clipboard
was observed on that native runtime. The real stores reached new
startup barriers: Aurora missing Activity.getOnBackInvokedDispatcher,
Droid-ify missing JobInfo.getMinFlexMillis. The previously observed
linkage failures no longer appear.

The next bounded fix wires an actual committed Back action through
the Activity-owned API 33 callback dispatcher: priority/most-recent
ordering, register/unregister, native titlebar sensitivity, and legacy
fallback. Predictive gesture progress is not synthesized; the API 34
callback/event types exist for app linkage. The portable probe registers
overlay and default callbacks, then sends two actual Back actions and
records their invocation. JobInfo now exposes AOSP's public 15-minute
period and five-minute flex minima and periodic getter/clamping behavior.
The Linux scheduler's full Android constraint enforcement is still a
separate gap. Source contracts: AOSP Android 15 core/java/android/window/
and apex/jobscheduler/framework/java/android/app/job/JobInfo.java.
A controlled Java-8 test of the actual dispatcher covered overlay
priority, same-priority recency, self-unregister and fallback; the actual
JobInfo flex/minimum and namespace checks passed in JVM shims, and
updated public probe source compiled against the official API 35 jar.

Bounded default-widget visual fix: Button now resolves Android's
`buttonStyle` by default, honors the supplied style resource through
TextView, and uses the shared native text-size implementation via a
safe label resolver that handles both GtkBox and GtkButton. Native
default button contents are centered. This addresses the observed
foreground/background theme mismatch (and previous no-op text sizing)
without any app-specific overrides. The uncustomized portable Check button
is the visible fixture: record default style availability, screenshots,
recognizable label, and actual callback/clipboard interaction rather
than changing the probe's colors. Native visual retest is required.
Droid-ify Compose tab spacing/card borders remain separate issues.

Full corrected Fedora compatibility evidence (331f363, artifact 18447555271,
SHA-256 `9a19c2a4505a939060560abb730282ee27df9c1fb7331750e90eef2a1b1e6450`)
recorded 131 passed, five skipped, one already-baselined Unity sample crash
and one failed differential capture due to the next modern store startup
barriers; `worse=[]`. All five key new/legacy native gates passed:
typed Parcelable, job namespaces, package flags, public RenderNode and
legacy RenderNode bounds. The exact signed Obsidian 1.16.2 startup
also advanced from the prior missing typed Bundle API to
`android.app.Activity#getOnBackInvokedDispatcher`, the same platform
barrier as Aurora. It still exited before a visible window.
This common missing API is addressed by the next committed Back dispatcher
candidate, which remains to be native-tested. Its sanitized metrics
contain only the platform symbol and failure category counts; no app
binary, screenshots or raw logs were published.

The bounded Back/flex/default-style candidate a140ff5 built a native
Fedora RPM (artifact 18446544265, SHA-256
`79394143aaee0a9273ebbd9aab8724e51bd4d29a116e223bb966ce8dd1414703`).
Its exact portable stock Android reference ran all 15 checks successfully,
including actual overlay then default committed Back callbacks, Button
style and flex API, and both stores' actual navigation (artifact
18446413013, checksum
`aae9f326cc75e60857d37ce9494bfd875a08fa3ce184293335786f9493182dda`).
The exact native paired run 53253755472, artifact 18448190534 (checksum
`244e362bdbd4fd9100a62c53911e7b63f00018b1ac4dcb01930e250e8099d3fe`),
passed all eleven portable startup checks. Back registration and enabled
native titlebar were observed, but no callback invocation marker after
the two synthetic pointer actions. The standard Check label became
larger and centered, but remained near-white on white, and OCR did not
click it. Input, clipboard and committed Back delivery remain unverified.
Aurora advanced to missing `Paint.setColor(long)`, Droid-ify to
`View.findOnBackInvokedDispatcher()`. Exact signed Obsidian's isolated
native run 53253757759 artifact 18448350289 (checksum
`b33d9ad3eb93abc9df9d55e24becfacc8bdae86af4356430e1449a95208b0c84`)
advanced to missing `WebView.getWebViewClassLoader()` with no visible
window. No proprietary data was retained beyond platform metrics.

Final bounded API/theme pass: the actual ATL WebView provider is in the
framework classpath (api-impl.jar), not Chromium, so the public getter
returns that implementation's real class loader. Public tests resolve
WebView and WebViewClient; the native test additionally verifies the
actual framework loader and that absent Chromium glue raises normal
ClassNotFoundException. Paint now preserves the sRGB ColorLong high
32-bit ARGB layout (and getColorLong round-trip); unsupported non-sRGB
packed values are explicitly rejected, not truncated or claimed as
wide-gamut support. Attached views locate the owning decor root's
Back dispatcher rather than using an unattached Context shortcut.
The canonical Android button drawable is white with a shape-level
theme tint (`?attr/colorButtonNormal`). ATL had ignored the root
GradientDrawable tint attribute, leaving the white fill unmodified
despite a dark theme's light text. Preserve the actual tint and state
updates and add a known tinted-shape visual fixture; do not hardcode app
colors. Actual native screenshot, callback and same-APK launch retest
are required. Controlled actual Color source test passed packed high
bits/alpha and explicit unsupported non-sRGB; portable public API
fixture compiled against SDK 35.

The CI compositor runs headless without libinput devices. Previous
sway cursor IPC commands acknowledged clicks but did not prove a client
received wl_pointer events. The paired native test now opens one actual
persistent isolated virtual pointer before launching any app; it sends
absolute motion, press and release through wlroots' virtual-pointer
protocol and never connects to a workstation display. The protocol XML
is the unmodified MIT-licensed upstream file from swaywm/wlroots
0855cdacb2eeeff35849e2e9c4db0aa996d78d10 (SHA-256
`3ff6d540be0bc5228195bf072bde42117ea17945a5c2061add5d3cf97d6bb524`).
The helper is test-only, compiled with the official Wayland scanner and
strict C warnings; a non-CI invocation refuses before display connection.
Native input success still requires actual app callback/pixel/navigation
evidence, not merely a sent protocol event.

The initial attached-view check was too strict on stock Android: the
public contract is nearest-ancestor dispatcher lookup, not identity
with Activity.getOnBackInvokedDispatcher. AOSP's View forwards through
ViewParent.findOnBackInvokedDispatcherForChild, and ViewGroup forwards
to its parent. ATL now follows the same overridable ancestor route,
with its owning decor root supplying the window dispatcher. The fixture
tests a settled attached view finding a dispatcher, a detached view
without an ancestor returning null, and a detached child with an
explicit ancestor-supplied dispatcher finding that dispatcher. No
context-only or app-specific fallback is used.

Final bounded paired verification (runtime and fixture source
57446a3c333fbde8f095443ac8672a38dae0f1a5): exact Fedora RPM artifact
18448243137 (SHA-256
`4cd01aa63232cf6571dccde8d8d6f5188b89ad284edbc274ca9904f1ea3c5c4b`).
Stock AOSP API 35 x86_64 reference run 53255241847, artifact 18448551956
(checksum `b537b5abcabc4c10e6e650bb4000fc3ebf6cac94541029a7646f5377ff515f14`),
and native paired run 53256731675, artifact 18449176356 (checksum
`a8882a590d70dca92f4354d9e5a6f71834feb20a89a3c8f383e4b799c7bf814d`),
used the same signed portable APK SHA-256
`48f0412c8d1ac0b7e131617e5edd674f4c8312557ad591ed50b370dff30585ea`
and unchanged Aurora/Droid-ify APK hashes. All 18 portable checks PASS
on both runtimes, including a real Check button click, clipboard round
trip, committed overlay and default Back callbacks from the actual
native toolbar, sRGB ColorLong, WebView loader, Back ancestor lookup
and previously tested public API contracts. Screenshot measurements
give identical 6,000 blue pixels and 2,400 pink pixels with matching
relative RenderNode offsets, plus identical green 3,200-pixel 80x40
XML shape tint. The default native Check label is now readable and
actual input delivered. These are fixture-level results, not full
application or visual parity.

Stock Aurora and Droid-ify both remained foreground during actual Next
and Updates taps. Native API35 launches fail later: Aurora has framework
resource lookup failure `0x106009e` followed by JNI SIGABRT; Droid-ify
has missing `android.view.Menu.setGroupDividerEnabled(boolean)`
followed by a pending-exception JNI abort. Neither achieves a visible
first screen at API35; the original Aurora overlap at the default
runtime SDK remains separately verified corrected in the earlier
snapshot. Do not conflate the original screenshot repair with modern
full store support. Obsidian's identical signed 1.16.2 APK starts on
stock Android but fails on ATL with no visible window. Native artifact
18449506262 (checksum
`407fe27b9ade6bd7056e365d61b630512848318c6aef1339b9c78307152e4ee9`)
has zero missing-method/class/link errors. A bounded platform-only
diagnostic rerun 53257153607, artifact 18449506883 (checksum
`7880c3e6e972546b9de5e99bf20926f63e01502889b9be7de6a984a9783fd4db`)
records SIGABRT (6), ART CheckJNI `GetMethodID` with pending
`java.lang.NoSuchFieldError`, and ATL-owned `activity_start`.
No APK, proprietary screenshots or raw logs were retained.

The 76c122 predecessor compiled and ran on Alpine edge x86_64
(126/132 pass, artifact 18449605337, checksum
`6e2cf90bbdc3cb2c535fdaf8af30350e4e6d5e5eab70caaee7dc622581dd16f9`)
and aarch64 (127/133 pass, artifact 18449461708, checksum
`695fe0f41befd2088c0947cfe5d22192f3bc16198aceb5a5bb63343d26fe8a19`),
both with zero regressions against the previous baseline. This is not
qualification of subsequent runtime commits.

The exact 57446 full Fedora compatibility suite finished with 134 of
141 passing, five skipped, one baseline Unity crash, and one failed
same-API differential capture/acceptance gate (`worse=[]`). Both
default-SDK Aurora and Droid-ify launch checks passed. Artifact
18450085157, checksum
`3a8febe15b97534023140f0ff3a5601fda7cbc3d4e91651b15aaa8a72e118b86`.

The field-only Obsidian diagnostic (same 57446 runtime) run 53257431156,
artifact 18450320454 (checksum
`e9ee73626342e81ec4f33f25ae1f298af7c5eedca47b3164e182f9d4c9940eec`),
identifies the missing public `android.view.WindowManager.LayoutParams.gravity`.
AOSP android-15.0.0_r1 declares the public integer field with zero
default; ATL had no field and its existing Window.setGravity was a
no-op. Preserve the field and setter readback, leaving native toplevel
placement to the Wayland compositor. This does not implement absolute
window positioning. The exact nested source of the secondary CheckJNI
pending exception is not yet isolated, so no blanket-clear workaround
is introduced. The identical proprietary launch still needs retest.

The observed Menu.setGroupDividerEnabled ABI is now exposed by ATL's
PopupMenu and its SubMenu, preserving item identity/size. Android 15's
public interface default is a no-op; ATL's legacy DEX toolchain uses an
abstract declaration and corresponding concrete no-op. GTK separators
and arbitrary third-party Menu implementations' default-method
compatibility are not claimed.

Aurora 0x0106009e was not an absent source color. The existing private
system_surface_bright_dark was at 0x0106011e while that public ID was
occupied by private notification_action_list_background_color. Do not
alias IDs at Java lookup. Add the 116 existing color names with their
official Android 15 public IDs from AOSP android-15.0.0_r1
core/res/res/values/public-final.xml (Apache-2.0), and regenerate the
checked-in framework-res APK and both R.color classes. Official SDK35
build-tools archive build-tools_r35_linux.zip SHA-1
`2cfaa0bbb2336e9ec18ed3ecea84fa2e2af607bc` (aapt v0.2-11948202):
baseline regeneration preserved all 11,939 named resource IDs. Candidate
preserved all 11,939 names and 2,734 previously declared public IDs
(numerically), moved 756 previously-private colors only, zero non-color
IDs. All 210 public system color IDs match official Android 15; all 866
private/public color constants match compiled table. Actual AAPT dump
of public 0x0106009e yields #FF38393F; the formerly colliding private
notification color is now 0x01060112. Source grep found no hardcoded
color resource IDs outside generated classes and public ID XML.
Repeat regeneration of R classes and APK was byte-for-byte identical.
The reproducible tool `tools/framework-color-ids.py --regenerate
--aapt /path/to/sdk/aapt` refuses private-name loss or public/non-color ID
movement; default check verifies packaged IDs and both R classes and
is integrated into fixture CI. Public API probes cover actual color
name/ID/readback, old white and private collision safety, plus gravity.
Native package, full baseline, and paired actual app retest remain
required before claiming this migration is qualified.

Exact c35f66a1f27c279a8a3e8c9ad116d422cf28cd4b Fedora package artifact
18451075412 (checksum
`4f4f5a5d8ba9f9433f100e6f25c530adbba767cbcd8a2f42fa62d34b52f97b12`).
Same signed public fixture SHA-256
`02103059a3fdee4050157e3d90b803f1d6aa4c87f6c1b129336649ab6fb1e518`
at API35/x86_64: stock reference 53259171085 artifact 18450865138
(checksum `934c3a3d2e0fb6898cc4fcdf5c8969146d6e7c1a5b745bb88eec45f7bd2edfdc`)
and native 53261012405 artifact 18449729182 (checksum
`3b2d8d72806ff08a647f5127c1959950f823681ebf3cc3f803ac2436d45358bb`).
All 21 checks pass on both runtimes, including actual menu toggles,
system/public resource IDs and private collision safety, window gravity
readback, actual button/clipboard/Back actions. Both raster snapshots
have 6,000 blue, 2,400 pink and 3,200 green pixels with equal relative
placement. Both real stores still fail API35 startup after advancing
past the prior proven blockers: Aurora now lacks
`android.content.Context.isUiContext()`; Droid-ify lacks
`android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_PRESS_AND_HOLD`.
Stock launches and actual input succeeded. Native ART then aborts on
the pending linkage exception; neither real store visible at this API.

Signed proprietary Obsidian 1.16.2 exact runtime retest 53261014515,
artifact 18450693526 (checksum
`d134802495300a39ee637e42c5141af14b32e003ff3ba7915da72831e7ab345f`),
no longer fails on LayoutParams.gravity. It advances to missing public
`WindowManager.LayoutParams.setFitInsetsTypes(int)` and subsequent ART
CheckJNI SIGABRT in activity_start. It is still not a working app. ATL
currently has no actual Android window-insets machinery: View
getRootWindowInsets constructs an empty object, WindowInsets getInsets
returns Insets.NONE for every type, builder setters ignore inset data,
visibility is always false, and Window.setDecorFitsSystemWindows is
a no-op. Implementing a real fit-inset policy needs platform-level
integration of GTK/client geometry, IME and other inset types, not a
fake method or a stored-only flag presented as complete support.
No proprietary APK, screenshots, internal bytecode or raw logs were
published or retained. Remaining API/linkage and inset work is deferred
for a new qualified implementation pass rather than broad speculative
changes.

Bounded next two linkage fixes: Android 15 ContextImpl.isUiContext
classifies Activity/window/system-UI as UI, and application/display
contexts as non-UI; ContextWrapper delegates (unattached wrapper false).
ATL now constructs actual Activity base ContextImpl instances with a
UI flag, keeps it for configuration contexts and clears on display
derived contexts. Application/service bases remain non-UI. No new
window-context factory is claimed. Existing AccessibilityAction objects
discarded both ID and label and all 15 existing constants had ID zero.
The immutable action values now use the existing official resource IDs,
store a real ID/label, and compare/hash by ID as AOSP does; press-and-hold
has 0x0102004a. Addition is metadata/ABI only: AccessibilityNodeInfo
obtain and action dispatch are still stubs, not an accessibility service
implementation. Public portable checks exercise Activity/base/wrapper,
application/configuration/display UI type and standard/custom action
ID, label and equality. Exact native/stock same-fixture retest required.

Exact c35f66 resource migration full baseline qualification:
Fedora 133/140 passed, five skip, one preexisting Unity crash, one
same-API differential capture gate failure, `worse=[]` (artifact
18451141607 SHA-256
`9938253e69191188acd4c6e7f3b72a5371a3ce9f5a61b826a0bffe2cc49d636d`).
Alpine edge x86 126/132 pass, five skip, one preexisting Unity crash
(artifact 18450744144 SHA-256
`8ab3c1e69112f2ab4431d4b944f72624eb4813ad6f19649cf228c553184a1e14`);
aarch64 127/133 pass, five skip, one sample no native code for arm
(artifact 18450688357 SHA-256
`3c0c3826bf0dc6aa5a97d307f6059546a4838192dd51322ed582f3c155f4f105`).
Both Alpine baselines succeeded, `worse=[]`. This qualifies the resource
migration's existing baseline but not all Android apps or later code.

Final bounded runtime source 00a656fa634e12eb58b8175f36e5965d3ffae219.
Fedora build/package 53261631743 artifact 18451568597 SHA-256
`ef004a785ccc182f9425066e7b30deb3757b7f1c488ca76e6f1e6bb0b1fa1067`.
Exact stock API35 x86_64 artifact 18451317238 SHA-256
`f8c0409e2cdca00cd2ef2e2a2b46085780643d5f15d346e4c135b6e99f1e0539`
and full native artifact 18452900555 SHA-256
`0ea11663dd64ff073d2438fec022bcced1ff2c86c661e90d76355f8d9627bd4f`
use identical signed portable APK
`f3887f2d695a0816f46a68d8bf67e44261fd816d3ea5d480728bb6ed98057cc7`.
All 23 portable public/interaction checks pass on stock and native,
including UI context and accessibility action metadata. The full
native suite has 133/140 passed, 5 skipped, the preexisting Unity crash
and failing differential capture gate, `worse=[]`. Both pinned store
APKs work at stock reference startup/input; API35 ATL remains broken:
Aurora advanced to missing `WindowManager.getCurrentWindowMetrics()`
then exited before initial capture; Droid-ify advanced to missing
`AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER` and did
not own a focused window. No app input was attempted on either.
ART CheckJNI pending linkage exceptions cause secondary aborts in
both cases. There is no basis to claim Android/Waydroid or app parity.
The bounded work ends here; future work needs actual WindowMetrics and
inset policy integration, accessibility metadata and service/action
semantics, generic exception-boundary handling, and same-APK retests.
No release or deployment was performed.
