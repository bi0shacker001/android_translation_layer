# Downstream ATL hosted build

The first target is Fedora 45 x86_64. Manually dispatch the Fedora build against the desired develop revision. It
builds the checked-out fork from source in native Fedora userspace, including pinned
ART, Bionic translation, and wolfSSL inputs. The ATL build is unrelated to
Flatpak. Java generator build jars are checksum-pinned. The initial CI job
stages the native installation and records its files and dependencies. It
does not publish a DNF package or imply APK runtime compatibility; DNF
packaging and graphical smoke tests are separate acceptance gates. The
upstream GitLab workflow and fork's master branch remain untouched.

Develop is for integration and manually dispatched qualification, not releases.
Promote the exact qualified commit to unstable only when ready for wider testing.
Stable is reserved for approved releases. This workflow does not promote branches.
