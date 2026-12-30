// SPDX-License-Identifier: GPL-3.0-only
//! Cross-profile decisions (tracker#1019 piece P3 fills this in). Until P3 lands every
//! request is refused, which is the safe answer `doc/Profiles.md` gives when no rules apply.

/// One cross-profile request, already tied to the calling app by the service.
#[derive(Debug, Clone)]
pub struct RequestContext {
    /// `atl.intent.send` and the other names in `doc/Profiles.md`.
    pub service: String,
    /// The calling app's profile and package (taken from its systemd scope, never from arguments).
    pub source_profile: String,
    pub source_package: String,
    /// `atl:<id>`, `atl:<id>/<package>` or `host`.
    pub destination: String,
    /// The source profile's security profile name.
    pub security_profile: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Decision {
    Allow,
    Ask,
    Deny,
}

/// The decision for a request. P3 replaces this with the FibreWall-format rule check.
///
/// Until then exactly one rule exists: an app asking to install an APK into its own profile
/// (`atl.install` to `atl:<its own profile>`, never another profile, a package or the host)
/// is asked about, and the person's answer decides. Everything else is refused.
pub fn decide(request: &RequestContext) -> Decision {
    if request.service == "atl.install" && request.destination == format!("atl:{}", request.source_profile) {
        Decision::Ask
    } else {
        Decision::Deny
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ctx(service: &str, destination: &str) -> RequestContext {
        RequestContext {
            service: service.into(),
            source_profile: "work".into(),
            source_package: "org.example.store".into(),
            destination: destination.into(),
            security_profile: "everyday".into(),
        }
    }

    #[test]
    fn only_a_same_profile_install_is_asked_about() {
        assert_eq!(decide(&ctx("atl.install", "atl:work")), Decision::Ask);
        for (service, destination) in [
            ("atl.install", "atl:personal"),
            ("atl.install", "atl:work/org.example.other"),
            ("atl.install", "host"),
            ("atl.intent.view", "atl:work"),
            ("atl.intent.send", "atl:personal"),
            ("atl.file.open", "host"),
        ] {
            assert_eq!(decide(&ctx(service, destination)), Decision::Deny, "{service} {destination}");
        }
    }
}

/// The service names `Request` accepts (`doc/Profiles.md`).
pub const SERVICES: &[&str] = &[
    "atl.intent.send",
    "atl.intent.view",
    "atl.intent.start",
    "atl.clipboard.paste",
    "atl.file.open",
    "atl.notification.show",
    "atl.install",
];
