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
