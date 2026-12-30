// SPDX-License-Identifier: GPL-3.0-only
//! Starting and stopping apps, and knowing which running process belongs to which app.
//! Each app runs in its own systemd user scope `app-atl-<profile>-<package>.scope` when a
//! systemd user manager is there (`doc/RuntimeService.md`, "Caller identity"); resource
//! limits for those scopes are tracker#1019 piece P17 and the sandbox is piece P4.

use crate::atl;
use crate::error::{Error, Result};
use crate::paths::{self, Layout, PERSONAL};
use std::collections::HashMap;
use std::path::Path;
use std::process::{Command, Stdio};
use std::sync::{Arc, Mutex};

pub fn scope_name(profile: &str, package: &str) -> String {
    format!("app-atl-{profile}-{package}.scope")
}

/// True when a systemd user manager can make scopes for us.
pub fn scopes_available() -> bool {
    if std::env::var_os("RAINBOW_ANDROID_NO_SCOPE").is_some() {
        return false;
    }
    std::env::var_os("XDG_RUNTIME_DIR").map(|d| Path::new(&d).join("systemd/private").exists()).unwrap_or(false)
}

#[derive(Debug, Clone)]
struct Running {
    pid: u32,
    scope: Option<String>,
}

type Key = (String, String);

/// Called when an app's last process ends, with the number of app processes still running
/// in that profile.
pub type OnExit = Box<dyn FnOnce(usize) + Send>;

#[derive(Default)]
pub struct Launcher {
    running: Mutex<HashMap<Key, Vec<Running>>>,
    scopes: Mutex<HashMap<String, Key>>,
}

impl Launcher {
    pub fn new() -> Arc<Self> {
        Arc::new(Launcher::default())
    }

    pub fn is_running(&self, profile: &str, package: &str) -> bool {
        self.running.lock().unwrap().get(&(profile.to_string(), package.to_string())).is_some_and(|v| !v.is_empty())
    }

    pub fn running_in_profile(&self, profile: &str) -> usize {
        self.running.lock().unwrap().iter().filter(|((p, _), v)| p == profile && !v.is_empty()).count()
    }

    /// Starts the app. `uri` is passed to ATL's `--uri`.
    pub fn launch(
        self: &Arc<Self>,
        layout: &Layout,
        profile: &str,
        package: &str,
        uri: Option<&str>,
        on_exit: OnExit,
    ) -> Result<()> {
        let apk = layout.installed_apk(profile, package);
        let mut atl_args: Vec<std::ffi::OsString> = Vec::new();
        let data_base = if profile == PERSONAL || atl::supports_profiles() {
            if profile != PERSONAL {
                atl_args.push("--profile".into());
                atl_args.push(profile.into());
            }
            layout.base.clone()
        } else {
            // An ATL without profiles: point its data base at the profile base, which keeps
            // the data apart; the app id below keeps the windows apart.
            layout.profile_base(profile)
        };
        atl_args.push("--gapplication-app-id".into());
        atl_args.push(paths::app_id(profile, package).into());
        if let Some(uri) = uri {
            atl_args.push("--uri".into());
            atl_args.push(uri.into());
        }
        atl_args.push(apk.into_os_string());

        // A second start of a running app only hands the request to the running one
        // (GApplication), so it gets no scope of its own and is not tracked.
        let already = self.is_running(profile, package);
        let scope = (!already && scopes_available()).then(|| scope_name(profile, package));
        let mut cmd = match &scope {
            Some(unit) => {
                let mut c = Command::new("systemd-run");
                c.args(["--user", "--scope", "--quiet", "--collect"]).arg(format!("--unit={unit}")).arg("--");
                c.arg(atl::command_path());
                c
            }
            None => Command::new(atl::command_path()),
        };
        cmd.args(&atl_args).env("ANDROID_APP_DATA_DIR", &data_base).env("ATL_PROFILE", profile).stdin(Stdio::null());
        let mut child = cmd.spawn().map_err(|e| Error::failed(format!("Cannot start the app: {e}")))?;
        if already {
            std::thread::spawn(move || {
                let _ = child.wait();
            });
            return Ok(());
        }
        let key: Key = (profile.to_string(), package.to_string());
        let pid = child.id();
        self.running.lock().unwrap().entry(key.clone()).or_default().push(Running { pid, scope: scope.clone() });
        if let Some(unit) = &scope {
            self.scopes.lock().unwrap().insert(unit.clone(), key.clone());
        }
        let me = Arc::clone(self);
        std::thread::spawn(move || {
            let _ = child.wait();
            let left_in_profile = {
                let mut running = me.running.lock().unwrap();
                if let Some(list) = running.get_mut(&key) {
                    list.retain(|r| r.pid != pid);
                    if list.is_empty() {
                        running.remove(&key);
                    }
                }
                running.keys().filter(|(p, _)| *p == key.0).count()
            };
            if let Some(unit) = scope {
                me.scopes.lock().unwrap().remove(&unit);
            }
            on_exit(left_in_profile);
        });
        Ok(())
    }

    /// Ends the app's processes (its whole scope when it has one).
    pub fn stop(&self, profile: &str, package: &str) {
        let list = self.running.lock().unwrap().get(&(profile.to_string(), package.to_string())).cloned();
        for r in list.unwrap_or_default() {
            if let Some(unit) = &r.scope {
                let stopped = Command::new("systemctl")
                    .args(["--user", "stop", unit])
                    .stdin(Stdio::null())
                    .stdout(Stdio::null())
                    .stderr(Stdio::null())
                    .status()
                    .is_ok_and(|s| s.success());
                if stopped {
                    continue;
                }
            }
            // SAFETY: kill(2) with a pid we started and still track; no memory is involved.
            unsafe {
                libc::kill(r.pid as libc::pid_t, libc::SIGTERM);
            }
        }
    }

    pub fn stop_profile(&self, profile: &str) {
        let packages: Vec<String> =
            self.running.lock().unwrap().keys().filter(|(p, _)| p == profile).map(|(_, pkg)| pkg.clone()).collect();
        for package in packages {
            self.stop(profile, &package);
        }
    }

    /// Waits up to `timeout` for one app's processes to end. False when it is still running.
    pub fn wait_app_idle(&self, profile: &str, package: &str, timeout: std::time::Duration) -> bool {
        let end = std::time::Instant::now() + timeout;
        while self.is_running(profile, package) {
            if std::time::Instant::now() >= end {
                return false;
            }
            std::thread::sleep(std::time::Duration::from_millis(50));
        }
        true
    }

    /// Waits up to `timeout` for every app in the profile to end.
    pub fn wait_profile_idle(&self, profile: &str, timeout: std::time::Duration) -> bool {
        let end = std::time::Instant::now() + timeout;
        while self.running_in_profile(profile) > 0 {
            if std::time::Instant::now() >= end {
                return false;
            }
            std::thread::sleep(std::time::Duration::from_millis(50));
        }
        true
    }

    /// The app a process belongs to, read from the systemd scope the service started it in.
    /// Arguments a caller sends are never used for this.
    pub fn identify(&self, pid: u32) -> Option<(String, String)> {
        let cgroup = std::fs::read_to_string(format!("/proc/{pid}/cgroup")).ok()?;
        let scopes = self.scopes.lock().unwrap();
        cgroup
            .lines()
            .flat_map(|line| line.rsplit(':').next().unwrap_or("").split('/'))
            .filter(|seg| seg.starts_with("app-atl-") && seg.ends_with(".scope"))
            .find_map(|seg| scopes.get(seg).cloned())
    }
}
