# ATL for postmarketOS (Lilac)

`build-alpine.sh` builds `onii-atl` and the packages it needs for Alpine 3.23
(postmarketOS, TDY-028) on aarch64 and x86_64, in CI only.

`deps/` holds APKBUILDs copied unchanged from Alpine aports `testing/`
at commit `da52b7130dadf9d542a6d3a14022f875003a9f92` (2026-12-19), because
Alpine ships them only in edge/testing. They pin the same `art_standalone`
(a1edfc40) and `bionic_translation` (6253dec7) sources as the Fedora build.
`onii-atl/APKBUILD` is based on aports `testing/android-translation-layer`,
but builds this repository's checked-out commit.

The CI repository is signed with a throwaway key made in the job. Publishing to
the Onii Rainbow apk repository is done by carabiner's publish job
(mytop-project/tracker#1007 section 6).
