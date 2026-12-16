# Downstream ATL hosted build

The first target is Fedora 45 x86_64. Develop and ATL review pushes build
the checked-out fork from source in native Fedora userspace, including pinned
ART, Bionic translation, and wolfSSL inputs. The ATL build is unrelated to
Flatpak. Java generator build jars are checksum-pinned. The initial CI job
stages the native installation and records its files and dependencies. It
does not publish a DNF package or imply APK runtime compatibility; DNF
packaging and graphical smoke tests are separate acceptance gates. The
upstream GitLab workflow and fork's master branch remain untouched.
