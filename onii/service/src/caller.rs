// SPDX-License-Identifier: GPL-3.0-only
//! Who may call which method (`doc/RuntimeService.md`, "Caller identity").

use crate::error::{Error, Result};
use std::path::{Path, PathBuf};

/// Programs allowed to manage profiles and packages, fixed at build time
/// (`RAINBOW_ANDROID_ALLOWED_CALLERS`, colon-separated, set by `meson.build`).
pub fn allowed_callers() -> Vec<PathBuf> {
    let list = option_env!("RAINBOW_ANDROID_ALLOWED_CALLERS").unwrap_or(
        "/usr/bin/rainbow-android-apps:/usr/bin/rainbow-android-ctl:\
         /usr/lib64/onii-atl/bin/rainbow-android-apps:/usr/lib64/onii-atl/bin/rainbow-android-ctl:\
         /usr/bin/lavender-settings",
    );
    list.split(':').filter(|p| !p.is_empty()).map(PathBuf::from).collect()
}

fn in_app_scope(pid: u32) -> bool {
    std::fs::read_to_string(format!("/proc/{pid}/cgroup"))
        .map(|c| c.split(['/', '\n']).any(|seg| seg.starts_with("app-atl-") && seg.ends_with(".scope")))
        .unwrap_or(false)
}

fn executable(pid: u32) -> Option<PathBuf> {
    let link = std::fs::read_link(format!("/proc/{pid}/exe")).ok()?;
    let text = link.to_string_lossy();
    // A program replaced on disk while running still counts as itself.
    Some(PathBuf::from(text.strip_suffix(" (deleted)").unwrap_or(&text).to_string()))
}

fn same_file(a: &Path, b: &Path) -> bool {
    a == b || std::fs::canonicalize(b).is_ok_and(|b| a == b)
}

/// Fails with `NotAllowed` unless the calling process may manage profiles and packages.
pub fn check_manager(pid: Option<u32>) -> Result<()> {
    #[cfg(feature = "testing")]
    if std::env::var("RAINBOW_ANDROID_TEST_ANY_CALLER").as_deref() == Ok("1") {
        return Ok(());
    }
    let denied = || Error::NotAllowed("Only the Android apps window and system settings may do this".into());
    let pid = pid.ok_or_else(denied)?;
    if in_app_scope(pid) {
        return Err(denied());
    }
    let exe = executable(pid).ok_or_else(denied)?;
    if allowed_callers().iter().any(|allowed| same_file(&exe, allowed)) {
        Ok(())
    } else {
        Err(denied())
    }
}
