// SPDX-License-Identifier: GPL-3.0-only
//! `atl.install`: an installed app (a store, for example) asks to install one APK into its own
//! profile (`doc/RuntimeService.md`, `Request`). The service copies the file it was handed,
//! inspects that copy, checks signer and version like every other install, shows the person the
//! native confirmation with what it found, and installs exactly the bytes that were approved
//! through the same package code `Install` uses. The caller's profile and package come from its
//! systemd scope; nothing here reads them from the request.

use crate::atl;
use crate::error::{Error, Result};
use crate::fsutil;
use crate::packages;
use crate::paths::{self, Layout};
use crate::profiles::Profiles;
use crate::prompt::Answer;
use crate::store;
use serde_json::{json, Map, Value};
use std::fs::File;
use std::io::{Seek, SeekFrom};

/// The manifest permission an app must declare to ask for installs.
pub const PERMISSION: &str = "android.permission.REQUEST_INSTALL_PACKAGES";

/// The app that sent the request, as the service identified it.
pub struct Requester<'a> {
    pub profile: &'a str,
    pub package: &'a str,
}

/// What the service answers (`decision`, plus the details of a refusal or of a success).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Outcome {
    /// `allow` (installed), `cancelled` (the person said no) or `deny`.
    pub decision: &'static str,
    /// The error name of `doc/RuntimeService.md` when the answer is not `allow` or `cancelled`.
    pub error: Option<&'static str>,
    pub message: Option<String>,
    /// The package that is now installed, with `allow`.
    pub package: Option<String>,
}

impl Outcome {
    fn deny(error: &'static str, message: impl Into<String>) -> Self {
        Outcome { decision: "deny", error: Some(error), message: Some(message.into()), package: None }
    }

    fn from_error(e: &Error) -> Self {
        Outcome::deny(e.name(), e.message())
    }
}

fn has_permission(info: &Map<String, Value>) -> bool {
    info.get("permissions").and_then(Value::as_array).is_some_and(|p| p.iter().any(|v| v.as_str() == Some(PERMISSION)))
}

/// The requesting app's label, after checking that exactly this profile has it installed and
/// registered, and that its own APK declares the permission to ask for installs.
fn check_requester(layout: &Layout, who: &Requester) -> Result<String> {
    packages::require_installed(layout, who.profile, who.package)?;
    let record = packages::record(layout, who.profile, who.package)
        .ok_or_else(|| Error::NotAllowed("The app that asked is not registered in this profile".into()))?;
    let own = atl::inspect(&layout.profile_base(who.profile), &layout.installed_apk(who.profile, who.package))?;
    if own.get("packageName").and_then(Value::as_str) != Some(who.package) || !has_permission(&own) {
        return Err(Error::NotAllowed("This app has not declared that it installs other apps".into()));
    }
    Ok(record.get("label").and_then(Value::as_str).unwrap_or("").to_string())
}

fn text<'a>(info: &'a Map<String, Value>, key: &str) -> &'a str {
    info.get(key).and_then(Value::as_str).unwrap_or("")
}

/// Carries out one `atl.install` request. `ask` shows the person the review (a JSON text) and
/// returns the answer; it is called only for an APK that already passed every check, and
/// never when anything earlier refused. Blocks until the install ended, so run it on its own
/// thread.
pub fn run(
    layout: &Layout,
    profiles: &Profiles,
    who: &Requester,
    apk: File,
    expected_package: Option<&str>,
    ask: &dyn Fn(&str) -> Answer,
) -> Outcome {
    match run_checked(layout, profiles, who, apk, expected_package, ask) {
        Ok(outcome) => outcome,
        Err(e) => Outcome::from_error(&e),
    }
}

fn run_checked(
    layout: &Layout,
    profiles: &Profiles,
    who: &Requester,
    mut apk: File,
    expected_package: Option<&str>,
    ask: &dyn Fn(&str) -> Answer,
) -> Result<Outcome> {
    let profile_record = profiles.get(who.profile)?;
    profiles.require_active(who.profile)?;
    let requester_label = check_requester(layout, who)?;

    // Only a plain file is read: a pipe or socket could block this thread forever.
    if !apk.metadata()?.is_file() {
        return Err(Error::Invalid("The APK must be sent as a file".into()));
    }
    apk.seek(SeekFrom::Start(0))?;
    let incoming = store::receive(layout, &mut apk, &|| false)?;
    drop(apk);
    let info = atl::inspect(&layout.profile_base(who.profile), &incoming.path)?;
    if info.contains_key("bundle") {
        return Err(Error::Invalid("Split APKs and bundles cannot be installed this way".into()));
    }
    let package = info
        .get("packageName")
        .and_then(Value::as_str)
        .filter(|p| paths::valid_package(p))
        .ok_or_else(|| Error::Invalid("The APK has no valid package name".into()))?
        .to_string();
    if expected_package.is_some_and(|expected| expected != package) {
        return Err(Error::Invalid("The APK is not for the package the installer session named".into()));
    }
    let existing = packages::record(layout, who.profile, &package);
    packages::check_install(existing.as_ref(), &info)?;
    let signers: Vec<&str> = info
        .get("signers")
        .and_then(Value::as_array)
        .map(|a| a.iter().filter_map(Value::as_str).collect())
        .unwrap_or_default();
    if signers.is_empty() || signers.len() > 8 || !signers.iter().all(|s| store::valid_sha256(s)) {
        return Err(Error::Invalid("The APK is not signed".into()));
    }
    let verdict = match text(&info, "verdict") {
        v @ ("install" | "update" | "reinstall") => v,
        _ => return Err(Error::Invalid("ATL did not describe this APK as one that can be installed".into())),
    };
    let installed_version = info
        .get("installed")
        .and_then(Value::as_object)
        .map(|i| text(i, "versionName").to_string())
        .unwrap_or_default();
    let review = json!({
        "version": 1,
        "kind": "install",
        "profile": {
            "id": who.profile,
            "name": text(&profile_record, "name"),
        },
        "requester": { "package": who.package, "label": requester_label },
        "app": {
            "package": package,
            "label": text(&info, "label"),
            "versionName": text(&info, "versionName"),
            "versionCode": info.get("versionCode").and_then(Value::as_i64).unwrap_or(0).max(0),
            "size": incoming.size,
            "sha256": incoming.sha256,
            "verdict": verdict,
            "installedVersionName": installed_version,
            "signers": signers,
        },
    });
    let review = serde_json::to_string(&review).map_err(|e| Error::failed(e.to_string()))?;
    if review.len() > 4096 {
        return Err(Error::Invalid("The install review is too large".into()));
    }
    match ask(&review) {
        Answer::Allow => {}
        Answer::Cancelled => return Ok(Outcome { decision: "cancelled", error: None, message: None, package: None }),
        Answer::Refused(reason) => return Ok(Outcome::deny("NotAllowed", reason)),
    }

    // Install the bytes that were approved: the checksum is checked again as they are read.
    let approved = incoming.sha256.clone();
    let mut again = fsutil::open_nofollow(&incoming.path)?;
    let done = packages::install(
        layout,
        profiles,
        who.profile,
        &mut again,
        &format!("app:{}", who.package),
        Some(&approved),
        &|| false,
        &|_| {},
    )?;
    // The answer is `allow` only when the registry now shows exactly this APK for this package.
    let record = packages::record(layout, who.profile, &done.package);
    let shown = record.as_ref().and_then(|r| r.get("apkSha256")).and_then(Value::as_str);
    if done.package != package
        || shown != Some(approved.as_str())
        || !packages::is_installed(layout, who.profile, &package)
    {
        return Err(Error::failed("The app was not installed as approved"));
    }
    Ok(Outcome { decision: "allow", error: None, message: None, package: Some(package) })
}
