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
pub fn decide(_request: &RequestContext) -> Decision {
    Decision::Deny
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
