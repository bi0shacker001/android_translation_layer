// SPDX-License-Identifier: GPL-3.0-only
//! Running ATL's command line (`--inspect`, `--list`, `--install --no-portal`).
//! The service never loads Android code itself (`doc/RuntimeService.md`).

use crate::error::{Error, Result};
use crate::paths::{Layout, PERSONAL};
use serde_json::{Map, Value};
use std::ffi::OsString;
use std::path::Path;
use std::process::{Command, Stdio};
use std::sync::OnceLock;

/// The ATL command: `$RAINBOW_ANDROID_ATL`, else the path chosen at build time.
pub fn command_path() -> OsString {
    if let Some(p) = std::env::var_os("RAINBOW_ANDROID_ATL").filter(|p| !p.is_empty()) {
        return p;
    }
    OsString::from(option_env!("RAINBOW_ANDROID_ATL_DEFAULT").unwrap_or("/usr/bin/android-translation-layer"))
}

/// A command for ATL with its data base set. Read-only queries point the data base at the
/// profile base itself, which every ATL version understands.
pub fn command(data_base: &Path) -> Command {
    let mut cmd = Command::new(command_path());
    cmd.env("ANDROID_APP_DATA_DIR", data_base);
    cmd.stdin(Stdio::null());
    cmd
}

fn run_json(mut cmd: Command) -> Result<Value> {
    let out = cmd.stderr(Stdio::inherit()).output().map_err(|e| Error::failed(format!("Cannot run ATL: {e}")))?;
    if !out.status.success() {
        return Err(Error::Invalid("ATL could not read the file as an Android app".into()));
    }
    serde_json::from_slice(&out.stdout)
        .map_err(|e| Error::failed(format!("ATL printed something that is not JSON: {e}")))
}

/// `--inspect FILE.apk`, with `installed` looked up in `profile_base`.
pub fn inspect(profile_base: &Path, apk: &Path) -> Result<Map<String, Value>> {
    let mut cmd = command(profile_base);
    cmd.arg("--inspect").arg(apk);
    match run_json(cmd)? {
        Value::Object(m) => Ok(m),
        _ => Err(Error::failed("ATL's --inspect did not print an object")),
    }
}

/// `--list` for one profile base. `None` when ATL could not list (the caller then uses the
/// package records alone).
pub fn list(profile_base: &Path) -> Option<Vec<Map<String, Value>>> {
    let mut cmd = command(profile_base);
    cmd.arg("--list");
    match run_json(cmd).ok()? {
        Value::Array(items) => Some(
            items
                .into_iter()
                .filter_map(|v| match v {
                    Value::Object(m) => Some(m),
                    _ => None,
                })
                .collect(),
        ),
        _ => None,
    }
}

/// Whether this ATL takes `--profile` (tracker#1019 piece P1). Asked once.
pub fn supports_profiles() -> bool {
    static ANSWER: OnceLock<bool> = OnceLock::new();
    *ANSWER.get_or_init(|| {
        Command::new(command_path())
            .arg("--help")
            .stdin(Stdio::null())
            .stderr(Stdio::null())
            .output()
            .map(|o| String::from_utf8_lossy(&o.stdout).contains("--profile"))
            .unwrap_or(false)
    })
}

/// Writes the menu entry, icon and D-Bus activation file for an installed APK
/// (`--install --no-portal` on the file already in place, so ATL copies nothing).
/// Returns false when this ATL cannot make entries for that profile yet.
pub fn install_menu_entry(layout: &Layout, profile: &str, installed_apk: &Path) -> Result<bool> {
    let mut cmd = command(&layout.base);
    if profile != PERSONAL {
        if !supports_profiles() {
            return Ok(false);
        }
        cmd.arg("--profile").arg(profile);
    }
    cmd.arg("--install").arg("--no-portal").arg(installed_apk);
    let status = cmd
        .stdout(Stdio::null())
        .stderr(Stdio::inherit())
        .status()
        .map_err(|e| Error::failed(format!("Cannot run ATL: {e}")))?;
    Ok(status.success())
}
