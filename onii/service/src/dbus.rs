// SPDX-License-Identifier: GPL-3.0-only
//! The D-Bus interface `com.oniimediaworks.rainbow.Android1`
//! (`dbus/com.oniimediaworks.rainbow.Android1.xml`, `doc/RuntimeService.md`).

use crate::archive;
use crate::caller;
use crate::error::{Error, Result};
use crate::fsutil;
use crate::launch::Launcher;
use crate::ops::Ops;
use crate::packages;
use crate::paths::{self, Layout, PERSONAL};
use crate::policy::{self, Decision, RequestContext};
use crate::profiles::{Changes, CreateOptions, Profiles};
use crate::settings;
use crate::{OBJECT_PATH, VERSION};
use serde_json::{Map, Value as Json};
use std::collections::{HashMap, HashSet};
use std::fs::File;
use std::sync::atomic::Ordering;
use std::sync::{Arc, Mutex};
use zbus::message::Header;
use zbus::names::BusName;
use zbus::object_server::SignalEmitter;
use zbus::zvariant::{OwnedFd, OwnedValue, Value};
use zbus::{interface, Connection};

type Dict = HashMap<String, OwnedValue>;

/// State shared by the interface and the threads that run long operations.
pub struct Core {
    pub layout: Layout,
    pub launcher: Arc<Launcher>,
    ops: Ops,
    /// Profiles that an operation is writing to; deleting one of them is `Busy`.
    busy: Mutex<HashSet<String>>,
}

impl Core {
    pub fn profiles(&self) -> Profiles {
        Profiles::new(self.layout.clone())
    }

    /// Stops a profile's apps, removes their menu entries, its base and its record.
    pub fn delete_profile(&self, id: &str) -> Result<()> {
        let profiles = self.profiles();
        profiles.get(id)?;
        self.launcher.stop_profile(id);
        self.launcher.wait_profile_idle(id, std::time::Duration::from_secs(5));
        for package in packages::installed(&self.layout, id) {
            packages::remove_menu_entry(&self.layout, id, &package);
        }
        profiles.remove(id)?;
        packages::collect_garbage(&self.layout, &profiles);
        Ok(())
    }

    /// Removes disposable profiles left from an earlier run (none of their apps can still be ours).
    pub fn wipe_stale_disposables(&self) {
        let profiles = self.profiles();
        for id in profiles.ids() {
            if profiles.kind(&id).is_ok_and(|k| k == "disposable") {
                let _ = self.delete_profile(&id);
            }
        }
    }
}

pub struct Service {
    core: Arc<Core>,
}

impl Service {
    pub fn new(layout: Layout) -> Self {
        Service {
            core: Arc::new(Core {
                layout,
                launcher: Launcher::new(),
                ops: Ops::default(),
                busy: Mutex::new(HashSet::new()),
            }),
        }
    }

    pub fn core(&self) -> Arc<Core> {
        Arc::clone(&self.core)
    }
}

fn ov<'a>(v: impl Into<Value<'a>>) -> OwnedValue {
    v.into().try_to_owned().expect("plain values always convert")
}

fn take_str(map: &mut Dict, key: &str) -> Result<Option<String>> {
    match map.remove(key) {
        None => Ok(None),
        Some(v) => String::try_from(v).map(Some).map_err(|_| Error::Invalid(format!("\"{key}\" must be a string"))),
    }
}

fn take_bool(map: &mut Dict, key: &str) -> Result<Option<bool>> {
    match map.remove(key) {
        None => Ok(None),
        Some(v) => bool::try_from(v).map(Some).map_err(|_| Error::Invalid(format!("\"{key}\" must be a boolean"))),
    }
}

fn no_more_keys(map: &Dict) -> Result<()> {
    match map.keys().next() {
        None => Ok(()),
        Some(k) => Err(Error::Invalid(format!("Unknown option \"{k}\"; this service is older than the caller"))),
    }
}

fn to_json_string(v: &Json) -> String {
    serde_json::to_string(v).unwrap_or_else(|_| "null".into())
}

async fn caller_pid(conn: &Connection, hdr: &Header<'_>) -> Option<u32> {
    let sender = hdr.sender()?;
    let proxy = zbus::fdo::DBusProxy::new(conn).await.ok()?;
    let creds = proxy.get_connection_credentials(BusName::Unique(sender.clone())).await.ok()?;
    creds.process_id()
}

async fn require_manager(conn: &Connection, hdr: &Header<'_>) -> Result<()> {
    caller::check_manager(caller_pid(conn, hdr).await)
}

fn file_from(fd: OwnedFd) -> File {
    File::from(std::os::fd::OwnedFd::from(fd))
}

/// Sends a signal from a worker thread.
fn emit_progress(conn: &Connection, operation: &str, state: &str, fraction: f64, details: &Dict) {
    if let Ok(emitter) = SignalEmitter::new(conn, OBJECT_PATH) {
        let _ = zbus::block_on(Service::operation_progress(&emitter, operation, state, fraction, details));
    }
}

fn emit_packages_changed(conn: &Connection, profile: &str) {
    if let Ok(emitter) = SignalEmitter::new(conn, OBJECT_PATH) {
        let _ = zbus::block_on(Service::packages_changed(&emitter, profile));
    }
}

fn emit_profiles_changed(conn: &Connection) {
    if let Ok(emitter) = SignalEmitter::new(conn, OBJECT_PATH) {
        let _ = zbus::block_on(Service::profiles_changed(&emitter));
    }
}

type Work = Box<dyn FnOnce(&Core, &dyn Fn() -> bool, &dyn Fn(f64)) -> Result<Dict> + Send>;

impl Service {
    /// Runs a long operation on its own thread and returns its id at once.
    fn spawn_op(&self, conn: &Connection, profile: Option<String>, after: After, work: Work) -> String {
        let core = self.core();
        let (id, flag) = core.ops.start();
        if let Some(p) = &profile {
            core.busy.lock().unwrap().insert(p.clone());
        }
        let conn = conn.clone();
        let op = id.clone();
        std::thread::spawn(move || {
            emit_progress(&conn, &op, "running", 0.0, &Dict::new());
            let cancelled = || flag.load(Ordering::Relaxed);
            let progress = |f: f64| emit_progress(&conn, &op, "running", f, &Dict::new());
            let result = work(&core, &cancelled, &progress);
            if let Some(p) = &profile {
                core.busy.lock().unwrap().remove(p);
            }
            core.ops.finish(&op);
            match result {
                Ok(details) => {
                    match &after {
                        After::Packages(p) => emit_packages_changed(&conn, p),
                        After::Profiles => emit_profiles_changed(&conn),
                        After::Nothing => {}
                    }
                    emit_progress(&conn, &op, "done", 1.0, &details);
                }
                Err(_) if cancelled() => emit_progress(&conn, &op, "cancelled", 0.0, &Dict::new()),
                Err(e) => {
                    let mut details = Dict::new();
                    details.insert("error".into(), ov(e.name()));
                    details.insert("message".into(), ov(e.message()));
                    emit_progress(&conn, &op, "failed", 0.0, &details);
                }
            }
        });
        id
    }

    fn check_not_busy(&self, profile: &str) -> Result<()> {
        if self.core.busy.lock().unwrap().contains(profile) {
            Err(Error::Busy(format!("The profile \"{profile}\" is being changed; try again when that finishes")))
        } else {
            Ok(())
        }
    }

    fn launch_now(&self, conn: &Connection, profile: &str, package: &str, uri: Option<&str>) -> Result<()> {
        let core = self.core();
        let conn = conn.clone();
        let p = profile.to_string();
        let on_exit = Box::new(move |left: usize| {
            if left == 0 && core.profiles().kind(&p).is_ok_and(|k| k == "disposable") && core.delete_profile(&p).is_ok()
            {
                emit_profiles_changed(&conn);
            }
        });
        self.core.launcher.launch(&self.core.layout, profile, package, uri, on_exit)
    }
}

enum After {
    Nothing,
    Packages(String),
    Profiles,
}

#[interface(name = "com.oniimediaworks.rainbow.Android1")]
impl Service {
    #[zbus(property)]
    fn version(&self) -> u32 {
        VERSION
    }

    // ---- Profiles ----

    async fn list_profiles(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
    ) -> Result<String> {
        require_manager(conn, &hdr).await?;
        let layout = &self.core.layout;
        let list: Vec<Json> = self
            .core
            .profiles()
            .list()
            .into_iter()
            .map(|mut rec| {
                let id = rec.get("id").and_then(Json::as_str).unwrap_or(PERSONAL).to_string();
                let skip: &[&str] = if id == PERSONAL { Layout::service_owned_top_level() } else { &[] };
                rec.insert("appCount".into(), packages::installed(layout, &id).len().into());
                rec.insert("dataBytes".into(), fsutil::tree_size(&layout.profile_base(&id), skip).into());
                Json::Object(rec)
            })
            .collect();
        Ok(to_json_string(&Json::Array(list)))
    }

    async fn create_profile(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        #[zbus(signal_emitter)] emitter: SignalEmitter<'_>,
        name: String,
        kind: String,
        mut options: Dict,
    ) -> Result<String> {
        require_manager(conn, &hdr).await?;
        let opts = CreateOptions {
            id: take_str(&mut options, "id")?,
            color: take_str(&mut options, "color")?,
            security_profile: take_str(&mut options, "securityProfile")?,
        };
        no_more_keys(&options)?;
        let id = self.core.profiles().create(&name, &kind, &opts)?;
        Self::profiles_changed(&emitter).await?;
        Ok(id)
    }

    async fn update_profile(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        #[zbus(signal_emitter)] emitter: SignalEmitter<'_>,
        id: String,
        mut changes: Dict,
    ) -> Result<()> {
        require_manager(conn, &hdr).await?;
        let c = Changes {
            name: take_str(&mut changes, "name")?,
            color: take_str(&mut changes, "color")?,
            security_profile: take_str(&mut changes, "securityProfile")?,
        };
        no_more_keys(&changes)?;
        self.core.profiles().update(&id, &c)?;
        Self::profiles_changed(&emitter).await?;
        Ok(())
    }

    async fn delete_profile(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        #[zbus(signal_emitter)] emitter: SignalEmitter<'_>,
        id: String,
    ) -> Result<()> {
        require_manager(conn, &hdr).await?;
        paths::check_profile_id(&id)?;
        if id == PERSONAL {
            return Err(Error::NotAllowed("The Personal profile cannot be deleted".into()));
        }
        self.check_not_busy(&id)?;
        self.core.delete_profile(&id)?;
        Self::profiles_changed(&emitter).await?;
        Ok(())
    }

    async fn set_paused(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        #[zbus(signal_emitter)] emitter: SignalEmitter<'_>,
        id: String,
        paused: bool,
    ) -> Result<()> {
        require_manager(conn, &hdr).await?;
        let profiles = self.core.profiles();
        if profiles.kind(&id)? != "work" {
            return Err(Error::NotAllowed("Only work profiles can be paused".into()));
        }
        if paused {
            // Freezing instead of stopping comes with tracker#1019 piece P17.
            self.core.launcher.stop_profile(&id);
        }
        profiles.set_state(&id, if paused { "paused" } else { "active" })?;
        Self::profiles_changed(&emitter).await?;
        Ok(())
    }

    async fn lock(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        #[zbus(signal_emitter)] emitter: SignalEmitter<'_>,
        id: String,
    ) -> Result<()> {
        require_manager(conn, &hdr).await?;
        let profiles = self.core.profiles();
        if profiles.kind(&id)? != "private" {
            return Err(Error::NotAllowed("Only private profiles can be locked".into()));
        }
        self.core.launcher.stop_profile(&id);
        profiles.set_state(&id, "locked")?;
        Self::profiles_changed(&emitter).await?;
        Ok(())
    }

    async fn unlock(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        #[zbus(signal_emitter)] emitter: SignalEmitter<'_>,
        id: String,
    ) -> Result<()> {
        require_manager(conn, &hdr).await?;
        let profiles = self.core.profiles();
        if profiles.kind(&id)? != "private" {
            return Err(Error::NotAllowed("Only private profiles can be unlocked".into()));
        }
        // Asking for the secret and opening the encrypted data are tracker#1019 piece P18;
        // until then locking only hides the profile and stops its apps.
        profiles.set_state(&id, "active")?;
        Self::profiles_changed(&emitter).await?;
        Ok(())
    }

    async fn export_profile(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        id: String,
        archive: OwnedFd,
    ) -> Result<String> {
        require_manager(conn, &hdr).await?;
        self.core.profiles().get(&id)?;
        let mut out = file_from(archive);
        let pid = id.clone();
        Ok(self.spawn_op(
            conn,
            Some(id),
            After::Nothing,
            Box::new(move |core, cancelled, progress| {
                archive::export(&core.layout, &core.profiles(), &pid, &mut out, cancelled, progress)?;
                Ok(Dict::new())
            }),
        ))
    }

    async fn import_profile(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        archive: OwnedFd,
        name: String,
    ) -> Result<String> {
        require_manager(conn, &hdr).await?;
        if !name.trim().is_empty() {
            crate::profiles::check_name(&name)?;
        }
        let mut input = file_from(archive);
        Ok(self.spawn_op(
            conn,
            None,
            After::Profiles,
            Box::new(move |core, cancelled, progress| {
                let id = archive::import(&core.layout, &core.profiles(), &mut input, &name, cancelled, progress)?;
                let mut d = Dict::new();
                d.insert("profile".into(), ov(id));
                Ok(d)
            }),
        ))
    }

    #[zbus(signal)]
    async fn profiles_changed(emitter: &SignalEmitter<'_>) -> zbus::Result<()>;

    // ---- Packages ----

    async fn inspect(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        profile: String,
        apk: OwnedFd,
    ) -> Result<String> {
        require_manager(conn, &hdr).await?;
        let core = self.core();
        core.profiles().get(&profile)?;
        // A paused or locked profile is not read, not even to show what an update would do.
        core.profiles().require_active(&profile)?;
        let mut file = file_from(apk);
        let incoming = crate::store::receive(&core.layout, &mut file, &|| false)?;
        let mut info = crate::atl::inspect(&core.layout.profile_base(&profile), &incoming.path)?;
        info.remove("path"); // a temporary file of the service, meaningless to the caller
                             // What the service read, so a caller can pin an install to these exact bytes.
        info.insert("apkSha256".into(), incoming.sha256.clone().into());
        info.insert("apkSize".into(), incoming.size.into());
        info.insert("profile".into(), profile.clone().into());
        Ok(to_json_string(&Json::Object(info)))
    }

    async fn install(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        profile: String,
        apk: OwnedFd,
        mut options: Dict,
    ) -> Result<String> {
        require_manager(conn, &hdr).await?;
        let source = take_str(&mut options, "source")?.unwrap_or_else(|| "file".into());
        let confirmed = take_bool(&mut options, "confirmed")?.unwrap_or(false);
        let expected_sha256 = take_str(&mut options, "expectedSha256")?;
        no_more_keys(&options)?;
        if expected_sha256.as_deref().is_some_and(|s| !crate::store::valid_sha256(s)) {
            return Err(Error::Invalid("\"expectedSha256\" must be 64 lowercase hex digits".into()));
        }
        if !packages::valid_source(&source) {
            return Err(Error::Invalid(format!("\"{source}\" is not an install source")));
        }
        if !confirmed {
            return Err(Error::NotAllowed("Show the install confirmation before installing".into()));
        }
        let profiles = self.core.profiles();
        profiles.get(&profile)?;
        profiles.require_active(&profile)?;
        let mut input = file_from(apk);
        let p = profile.clone();
        Ok(self.spawn_op(
            conn,
            Some(profile.clone()),
            After::Packages(profile),
            Box::new(move |core, cancelled, progress| {
                let done = packages::install(
                    &core.layout,
                    &core.profiles(),
                    &p,
                    &mut input,
                    &source,
                    expected_sha256.as_deref(),
                    cancelled,
                    progress,
                )?;
                let mut d = Dict::new();
                d.insert("package".into(), ov(done.package));
                d.insert("menuEntry".into(), ov(done.menu_entry));
                Ok(d)
            }),
        ))
    }

    async fn install_existing(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        profile: String,
        from_profile: String,
        package: String,
    ) -> Result<String> {
        require_manager(conn, &hdr).await?;
        let profiles = self.core.profiles();
        profiles.get(&profile)?;
        profiles.require_active(&profile)?;
        packages::require_installed(&self.core.layout, &from_profile, &package)?;
        let p = profile.clone();
        Ok(self.spawn_op(
            conn,
            Some(profile.clone()),
            After::Packages(profile),
            Box::new(move |core, _cancelled, progress| {
                let done = packages::install_existing(&core.layout, &core.profiles(), &p, &from_profile, &package)?;
                progress(1.0);
                let mut d = Dict::new();
                d.insert("package".into(), ov(done.package));
                d.insert("menuEntry".into(), ov(done.menu_entry));
                Ok(d)
            }),
        ))
    }

    async fn uninstall(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        #[zbus(signal_emitter)] emitter: SignalEmitter<'_>,
        profile: String,
        package: String,
        keep_data: bool,
    ) -> Result<()> {
        require_manager(conn, &hdr).await?;
        paths::check_package(&package)?;
        let profiles = self.core.profiles();
        profiles.get(&profile)?;
        profiles.require_active(&profile)?;
        self.check_not_busy(&profile)?;
        self.core.launcher.stop(&profile, &package);
        // Never remove the files of an app that is still running and writing to them.
        if !self.core.launcher.wait_app_idle(&profile, &package, std::time::Duration::from_secs(5)) {
            return Err(Error::Busy(format!("{package} is still running; close it and try again")));
        }
        packages::uninstall(&self.core.layout, &self.core.profiles(), &profile, &package, keep_data)?;
        Self::packages_changed(&emitter, &profile).await?;
        Ok(())
    }

    async fn list_packages(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        profile: String,
    ) -> Result<String> {
        require_manager(conn, &hdr).await?;
        self.core.profiles().get(&profile)?;
        let list: Vec<Json> = packages::list(&self.core.layout, &profile).into_iter().map(Json::Object).collect();
        Ok(to_json_string(&Json::Array(list)))
    }

    async fn launch(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        profile: String,
        package: String,
        intent_json: String,
    ) -> Result<()> {
        require_manager(conn, &hdr).await?;
        let profiles = self.core.profiles();
        profiles.get(&profile)?;
        profiles.require_active(&profile)?;
        packages::require_installed(&self.core.layout, &profile, &package)?;
        let uri = if intent_json.trim().is_empty() {
            None
        } else {
            let intent: Map<String, Json> = match serde_json::from_str(&intent_json) {
                Ok(Json::Object(m)) => m,
                _ => return Err(Error::Invalid("intent_json must be a JSON object".into())),
            };
            // Actions, components and extras arrive with the intent broker (tracker#1019 piece P13).
            if intent.keys().any(|k| k != "data") {
                return Err(Error::Invalid("Only \"data\" is supported in intent_json for now".into()));
            }
            Some(
                intent
                    .get("data")
                    .and_then(Json::as_str)
                    .ok_or_else(|| Error::Invalid("\"data\" must be a string".into()))?
                    .to_string(),
            )
        };
        self.launch_now(conn, &profile, &package, uri.as_deref())
    }

    async fn stop(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        profile: String,
        package: String,
    ) -> Result<()> {
        require_manager(conn, &hdr).await?;
        self.core.profiles().get(&profile)?;
        paths::check_package(&package)?;
        self.core.launcher.stop(&profile, &package);
        Ok(())
    }

    async fn clear_data(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        profile: String,
        package: String,
    ) -> Result<()> {
        require_manager(conn, &hdr).await?;
        paths::check_package(&package)?;
        let profiles = self.core.profiles();
        profiles.get(&profile)?;
        profiles.require_active(&profile)?;
        // Exactly this profile's copy must be installed; nothing is stopped or deleted otherwise.
        packages::require_installed(&self.core.layout, &profile, &package)?;
        self.check_not_busy(&profile)?;
        self.core.launcher.stop(&profile, &package);
        // Never delete the data of an app that is still running and writing to it.
        if !self.core.launcher.wait_app_idle(&profile, &package, std::time::Duration::from_secs(5)) {
            return Err(Error::Busy(format!("{package} is still running; close it and try again")));
        }
        packages::clear_data(&self.core.layout, &profile, &package)
    }

    async fn clear_cache(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        profile: String,
        package: String,
    ) -> Result<()> {
        require_manager(conn, &hdr).await?;
        paths::check_package(&package)?;
        let profiles = self.core.profiles();
        profiles.get(&profile)?;
        profiles.require_active(&profile)?;
        packages::clear_cache(&self.core.layout, &profile, &package)
    }

    /// Sizes of one installed app's APK, data and cache in exactly this profile.
    async fn get_storage(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        profile: String,
        package: String,
    ) -> Result<String> {
        require_manager(conn, &hdr).await?;
        paths::check_package(&package)?;
        let profiles = self.core.profiles();
        profiles.get(&profile)?;
        profiles.require_active(&profile)?;
        let map = packages::storage(&self.core.layout, &profile, &package)?;
        Ok(to_json_string(&Json::Object(map)))
    }

    async fn get_app_settings(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        profile: String,
        package: String,
    ) -> Result<String> {
        require_manager(conn, &hdr).await?;
        self.core.profiles().get(&profile)?;
        packages::require_installed(&self.core.layout, &profile, &package)?;
        let map = fsutil::read_json_object(&self.core.layout.settings_file(&profile, &package))
            .unwrap_or_else(settings::empty);
        Ok(to_json_string(&Json::Object(map)))
    }

    async fn set_app_settings(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        profile: String,
        package: String,
        settings_json: String,
    ) -> Result<()> {
        require_manager(conn, &hdr).await?;
        self.core.profiles().get(&profile)?;
        packages::require_installed(&self.core.layout, &profile, &package)?;
        let doc: Json =
            serde_json::from_str(&settings_json).map_err(|e| Error::Invalid(format!("App settings: {e}")))?;
        settings::validate(&doc)?;
        fsutil::write_json(&self.core.layout.settings_file(&profile, &package), &doc)
    }

    #[zbus(signal)]
    async fn packages_changed(emitter: &SignalEmitter<'_>, profile: &str) -> zbus::Result<()>;

    // ---- Long operations ----

    async fn cancel_operation(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        operation: String,
    ) -> Result<()> {
        require_manager(conn, &hdr).await?;
        if self.core.ops.cancel(&operation) {
            Ok(())
        } else {
            Err(Error::Invalid(format!("No running operation \"{operation}\"")))
        }
    }

    #[zbus(signal)]
    async fn operation_progress(
        emitter: &SignalEmitter<'_>,
        operation: &str,
        state: &str,
        fraction: f64,
        details: &Dict,
    ) -> zbus::Result<()>;

    // ---- Cross-profile requests from ATL ----

    #[zbus(out_args("decision", "result"))]
    async fn request(
        &self,
        #[zbus(header)] hdr: Header<'_>,
        #[zbus(connection)] conn: &Connection,
        service: String,
        mut target: Dict,
        payload: Dict,
    ) -> Result<(String, Dict)> {
        let _ = payload; // read by the rules and actions of tracker#1019 piece P3
        if !policy::SERVICES.contains(&service.as_str()) {
            return Err(Error::Invalid(format!("\"{service}\" is not a cross-profile service")));
        }
        let host = take_bool(&mut target, "host")?.unwrap_or(false);
        let profile = take_str(&mut target, "profile")?;
        let package = take_str(&mut target, "package")?;
        no_more_keys(&target)?;
        let destination = match (host, profile, package) {
            (true, None, None) => "host".to_string(),
            (false, Some(p), None) if paths::valid_profile_id(&p) => format!("atl:{p}"),
            (false, Some(p), Some(pkg)) if paths::valid_profile_id(&p) && paths::valid_package(&pkg) => {
                format!("atl:{p}/{pkg}")
            }
            _ => return Err(Error::Invalid("target must be a profile (with an optional package) or host".into())),
        };
        let deny = || Ok(("deny".to_string(), Dict::new()));
        // The caller is known only from the scope the service started it in.
        let Some(pid) = caller_pid(conn, &hdr).await else { return deny() };
        let Some((source_profile, source_package)) = self.core.launcher.identify(pid) else { return deny() };
        let security_profile = self
            .core
            .profiles()
            .get(&source_profile)
            .ok()
            .and_then(|r| r.get("securityProfile").and_then(Json::as_str).map(str::to_string))
            .unwrap_or_else(|| "everyday".into());
        let ctx = RequestContext { service, source_profile, source_package, destination, security_profile };
        match policy::decide(&ctx) {
            // Carrying out allowed requests and asking comes with piece P3; until then nothing
            // crosses a profile boundary.
            Decision::Allow | Decision::Ask | Decision::Deny => deny(),
        }
    }
}
