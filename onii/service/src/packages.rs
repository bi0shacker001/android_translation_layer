// SPDX-License-Identifier: GPL-3.0-only
//! Installed packages of a profile: installing into the shared store, package records
//! `_registry_/<package>.json`, uninstalling and clearing (`doc/PackageState.md`).

use crate::atl;
use crate::error::{Error, Result};
use crate::fsutil;
use crate::paths::{self, Layout, PERSONAL};
use crate::profiles::Profiles;
use crate::store;
use crate::timefmt;
use serde_json::{Map, Value};
use std::collections::{BTreeSet, HashSet};
use std::io::Read;
use std::path::Path;

/// What an install ended with.
#[derive(Debug, Clone)]
pub struct Installed {
    pub package: String,
    /// False when this ATL could not make a menu entry in that profile yet (no `--profile`).
    pub menu_entry: bool,
}

pub fn valid_source(source: &str) -> bool {
    match source.split_once(':') {
        None => matches!(source, "file" | "link"),
        Some(("catalog", id)) => !id.is_empty() && id.len() <= 128 && !id.chars().any(char::is_control),
        Some(("app", pkg)) => paths::valid_package(pkg),
        _ => false,
    }
}

fn signers(v: Option<&Value>) -> BTreeSet<String> {
    v.and_then(Value::as_array)
        .map(|a| a.iter().filter_map(Value::as_str).map(str::to_string).collect())
        .unwrap_or_default()
}

fn version_code(v: Option<&Value>) -> Option<i64> {
    v.and_then(Value::as_i64)
}

/// Package records of a profile. A file counts only when its `packageName` names it, which
/// tells `<package>.json` apart from another package's `.settings.json` or `.grants.json`.
pub fn records(layout: &Layout, profile: &str) -> Vec<Map<String, Value>> {
    let dir = layout.registry_dir(profile);
    fsutil::names_with_suffix(&dir, ".json")
        .into_iter()
        .filter(|name| paths::valid_package(name))
        .filter_map(|name| {
            let rec = fsutil::read_json_object(&dir.join(format!("{name}.json")))?;
            (rec.get("packageName").and_then(Value::as_str) == Some(name.as_str())).then_some(rec)
        })
        .collect()
}

pub fn record(layout: &Layout, profile: &str, package: &str) -> Option<Map<String, Value>> {
    let rec = fsutil::read_json_object(&layout.package_record(profile, package))?;
    (rec.get("packageName").and_then(Value::as_str) == Some(package)).then_some(rec)
}

/// Packages with an APK in the profile's `_installed_apks_/`.
pub fn installed(layout: &Layout, profile: &str) -> Vec<String> {
    fsutil::names_with_suffix(&layout.installed_dir(profile), ".apk")
        .into_iter()
        .filter(|n| paths::valid_package(n))
        .collect()
}

pub fn is_installed(layout: &Layout, profile: &str, package: &str) -> bool {
    paths::valid_package(package) && fsutil::is_regular_file(&layout.installed_apk(profile, package))
}

pub fn require_installed(layout: &Layout, profile: &str, package: &str) -> Result<()> {
    paths::check_package(package)?;
    if is_installed(layout, profile, package) {
        Ok(())
    } else {
        Err(Error::NoSuchPackage(format!("{package} is not installed in the profile \"{profile}\"")))
    }
}

/// Every APK hash any profile's package records point to.
pub fn referenced_hashes(layout: &Layout, profiles: &Profiles) -> HashSet<String> {
    profiles
        .ids()
        .iter()
        .flat_map(|p| records(layout, p))
        .filter_map(|r| crate::splits::source_hash(&r).map(str::to_string))
        .collect()
}

pub fn collect_garbage(layout: &Layout, profiles: &Profiles) {
    let _ = store::collect_garbage(layout, &referenced_hashes(layout, profiles));
}

/// Refuses an install that `doc/PackageState.md` says a manager must refuse. The pinned
/// signers come from the package record, else from ATL's view of an older install.
pub fn check_install(existing: Option<&Map<String, Value>>, inspect: &Map<String, Value>) -> Result<()> {
    if let Some(reason) = inspect.get("cannotRun").and_then(Value::as_str) {
        return Err(Error::CannotRun(reason.to_string()));
    }
    let installed = existing.or_else(|| inspect.get("installed").and_then(Value::as_object));
    let Some(installed) = installed else { return Ok(()) };
    let pinned = signers(installed.get("signers"));
    let new = signers(inspect.get("signers"));
    if pinned.is_empty() || new.is_empty() || pinned != new {
        return Err(Error::SignerMismatch("This APK is not signed by the same developer as the installed app".into()));
    }
    if let (Some(old), Some(new)) =
        (version_code(installed.get("versionCode")), version_code(inspect.get("versionCode")))
    {
        if new < old {
            return Err(Error::Downgrade("This APK is an older version than the installed app".into()));
        }
    }
    Ok(())
}

/// The package record after an install or update (unknown keys of the old record kept).
fn new_record(
    old: Option<&Map<String, Value>>,
    info: &Map<String, Value>,
    sha256: &str,
    source: &str,
) -> Map<String, Value> {
    let now = timefmt::now();
    let mut rec = old.cloned().unwrap_or_default();
    rec.insert("version".into(), 1.into());
    for key in ["packageName", "label", "versionName", "versionCode", "abis"] {
        rec.insert(key.into(), info.get(key).cloned().unwrap_or(Value::Null));
    }
    // Signers are pinned at first install and never change afterwards.
    if old.is_none() {
        rec.insert("signers".into(), info.get("signers").cloned().unwrap_or_else(|| Value::Array(vec![])));
    }
    rec.remove("bundleSha256");
    if info.contains_key("bundle") || info.contains_key("bundleSha256") {
        rec.insert("bundleSha256".into(), sha256.into());
    }
    rec.insert("apkSha256".into(), sha256.into());
    rec.insert("source".into(), source.into());
    if old.is_none() {
        rec.insert("firstInstallTime".into(), now.clone().into());
    }
    rec.insert("lastUpdateTime".into(), now.into());
    rec.entry("lastUpdateCheck").or_insert(Value::Null);
    rec.insert("previousVersionCode".into(), old.and_then(|o| o.get("versionCode").cloned()).unwrap_or(Value::Null));
    rec.entry("updatePolicy").or_insert_with(|| "ask".into());
    rec.insert("updateState".into(), Value::Null);
    rec
}

/// Links a store file into the profile, writes the record and makes the menu entry.
fn place(
    layout: &Layout,
    profile: &str,
    package: &str,
    store_path: &Path,
    record: Map<String, Value>,
) -> Result<Installed> {
    fsutil::ensure_dir(&layout.installed_dir(profile))?;
    let dest = layout.installed_apk(profile, package);
    crate::splits::publish(layout, profile, package, store_path, record)?;
    let menu_entry = atl::install_menu_entry(layout, profile, &dest).unwrap_or(false);
    Ok(Installed { package: package.to_string(), menu_entry })
}

/// `Install`: reads an APK, checks it with ATL's `--inspect`, stores it once by its hash
/// and installs it into the profile. With `expected_sha256` the bytes read must be exactly
/// the ones the caller inspected; anything else is refused before ATL sees the file.
#[allow(clippy::too_many_arguments)]
pub fn install(
    layout: &Layout,
    profiles: &Profiles,
    profile: &str,
    reader: &mut dyn Read,
    source: &str,
    expected_sha256: Option<&str>,
    cancelled: &dyn Fn() -> bool,
    progress: &dyn Fn(f64),
) -> Result<Installed> {
    profiles.require_active(profile)?;
    let incoming = store::receive(layout, reader, cancelled)?;
    if let Some(expected) = expected_sha256 {
        if incoming.sha256 != expected {
            return Err(Error::Invalid("The file is not the one that was checked; choose it again".into()));
        }
    }
    progress(0.3);
    let info = atl::inspect(&layout.profile_base(profile), &incoming.path)?;
    crate::splits::check(&info)?;
    progress(0.6);
    let package = info
        .get("packageName")
        .and_then(Value::as_str)
        .filter(|p| paths::valid_package(p))
        .ok_or_else(|| Error::Invalid("The APK has no valid package name".into()))?
        .to_string();
    let existing = record(layout, profile, &package);
    check_install(existing.as_ref(), &info)?;
    if cancelled() {
        return Err(Error::failed("Cancelled"));
    }
    let sha = incoming.sha256.clone();
    let store_path = store::commit(layout, incoming)?;
    let rec = new_record(existing.as_ref(), &info, &sha, source);
    let done = place(layout, profile, &package, &store_path, rec)?;
    collect_garbage(layout, profiles);
    progress(1.0);
    Ok(done)
}

/// `InstallExisting`: the same APK as in `from`, into `to`, with separate data.
pub fn install_existing(
    layout: &Layout,
    profiles: &Profiles,
    to: &str,
    from: &str,
    package: &str,
) -> Result<Installed> {
    profiles.require_active(to)?;
    profiles.get(from)?;
    require_installed(layout, from, package)?;
    let from_record = record(layout, from, package);
    let (sha, store_path) = match from_record.as_ref().and_then(crate::splits::source_hash) {
        Some(sha) if store::valid_sha256(sha) && fsutil::is_regular_file(&layout.store_file(sha)) => {
            (sha.to_string(), layout.store_file(sha))
        }
        _ if from_record.as_ref().is_some_and(|r| r.contains_key("bundleSha256")) => {
            return Err(Error::Invalid("The original APK set is missing".into()))
        }
        // Installed before the service existed: put it into the store now.
        _ => store::add_file(layout, &layout.installed_apk(from, package), None)?,
    };
    let info = match &from_record {
        Some(r) => r.clone(),
        None => atl::inspect(&layout.profile_base(from), &store_path)?,
    };
    let existing = record(layout, to, package);
    if let Some(old) = &existing {
        // Signers of the source copy, pinned when it was installed.
        let mut as_inspect = info.clone();
        as_inspect.remove("installed");
        as_inspect.remove("cannotRun");
        check_install(Some(old), &as_inspect)?;
    }
    let source = info.get("source").and_then(Value::as_str).filter(|s| valid_source(s)).unwrap_or("file").to_string();
    let rec = new_record(existing.as_ref(), &info, &sha, &source);
    let done = place(layout, to, package, &store_path, rec)?;
    collect_garbage(layout, profiles);
    Ok(done)
}

fn written_by_atl(contents: &str, app_id: &str, apk: &Path) -> bool {
    let apk = apk.to_string_lossy();
    contents.contains(&format!(" --gapplication-app-id {app_id} ")) && contents.contains(apk.as_ref())
}

/// Removes the menu entry and D-Bus activation file ATL wrote for this app, and only those.
pub fn remove_menu_entry(layout: &Layout, profile: &str, package: &str) {
    let app_id = paths::app_id(profile, package);
    let apk = layout.installed_apk(profile, package);
    let entry = paths::menu_entry(&app_id);
    if let Ok(text) = fsutil::read_to_string_nofollow(&entry) {
        if text.contains("\nX-Rainbow-Android-App=true\n") && written_by_atl(&text, &app_id, &apk) {
            let _ = std::fs::remove_file(&entry);
        }
    }
    let service = paths::dbus_service_file(&app_id);
    if let Ok(text) = fsutil::read_to_string_nofollow(&service) {
        if text.starts_with(&format!("[D-BUS Service]\nName={app_id}\n")) && written_by_atl(&text, &app_id, &apk) {
            let _ = std::fs::remove_file(&service);
        }
    }
}

fn clear_cache_dir(profile: &str, package: &str) -> Result<()> {
    use std::os::unix::fs::MetadataExt;
    // /tmp is shared, so both levels must be real directories that belong to this user.
    let uid = unsafe { libc::geteuid() };
    let owned = |p: &Path| std::fs::symlink_metadata(p).map(|m| m.is_dir() && m.uid() == uid);
    let top = Path::new("/tmp/atl_cache");
    let dir = paths::cache_dir(profile, package);
    match (owned(top), owned(&dir)) {
        (Ok(true), Ok(true)) => fsutil::empty_dir_except(&dir, &[]),
        (Err(_), _) | (Ok(true), Err(_)) => Ok(()),
        _ => Err(Error::failed("The cache folder belongs to someone else")),
    }
}

pub fn clear_data(layout: &Layout, profile: &str, package: &str) -> Result<()> {
    require_installed(layout, profile, package)?;
    // Everything but the native libraries extracted from the APK.
    fsutil::empty_dir_except(&layout.data_dir(profile, package), &["lib"])
}

pub fn clear_cache(layout: &Layout, profile: &str, package: &str) -> Result<()> {
    require_installed(layout, profile, package)?;
    clear_cache_dir(profile, package)
}

/// `GetStorage`: bytes of the APK with its native libraries (`app`), of the app's data
/// without them (`data`) and of its cache (`cache`), for exactly this profile's copy.
/// Nothing is followed through a symbolic link, and a data or cache folder that is not a
/// real folder of this user counts as empty.
pub fn storage(layout: &Layout, profile: &str, package: &str) -> Result<Map<String, Value>> {
    use std::os::unix::fs::MetadataExt;
    require_installed(layout, profile, package)?;
    let apk = std::fs::symlink_metadata(layout.installed_apk(profile, package))
        .map(|m| if m.is_file() { m.size() } else { 0 })
        .unwrap_or(0);
    let data_dir = layout.data_dir(profile, package);
    let (lib, data) = if fsutil::is_real_dir(&data_dir) {
        let lib = fsutil::tree_size(&data_dir.join("lib"), &[]);
        (lib, fsutil::tree_size(&data_dir, &[]).saturating_sub(lib))
    } else {
        (0, 0)
    };
    let uid = unsafe { libc::geteuid() };
    let owned = |p: &Path| std::fs::symlink_metadata(p).map(|m| m.is_dir() && m.uid() == uid).unwrap_or(false);
    let cache_dir = paths::cache_dir(profile, package);
    let cache =
        if owned(Path::new("/tmp/atl_cache")) && owned(&cache_dir) { fsutil::tree_size(&cache_dir, &[]) } else { 0 };
    let mut out = Map::new();
    out.insert("app".into(), (apk + lib).into());
    out.insert("data".into(), data.into());
    out.insert("cache".into(), cache.into());
    Ok(out)
}

/// `Uninstall`. With `keep_data` the app's data, grants and settings stay.
pub fn uninstall(layout: &Layout, profiles: &Profiles, profile: &str, package: &str, keep_data: bool) -> Result<()> {
    paths::check_package(package)?;
    if !is_installed(layout, profile, package) && record(layout, profile, package).is_none() {
        return Err(Error::NoSuchPackage(format!("{package} is not installed in the profile \"{profile}\"")));
    }
    // A Personal install made through the desktop portal has a portal launcher only ATL
    // can remove; let ATL do its part first.
    if profile == PERSONAL {
        let portal = paths::xdg_data_home().join("xdg-desktop-portal/applications").join(format!("{package}.desktop"));
        if fsutil::is_regular_file(&portal) {
            let mut cmd = atl::command(&layout.base);
            cmd.arg("--uninstall").arg(package);
            if keep_data {
                cmd.arg("--keep-data");
            }
            let _ = cmd.status();
        }
    }
    remove_menu_entry(layout, profile, package);
    fsutil::remove_all(&layout.installed_apk(profile, package))?;
    fsutil::remove_all(&layout.installed_dir(profile).join(format!("{package}.splits")))?;
    let registry = layout.registry_dir(profile);
    fsutil::remove_all(&layout.package_record(profile, package))?;
    for ext in ["png", "webp", "jpg", "svg"] {
        fsutil::remove_all(&registry.join(format!("{package}.icon.{ext}")))?;
    }
    let data = layout.data_dir(profile, package);
    if keep_data {
        fsutil::remove_all(&data.join("lib"))?;
    } else {
        fsutil::remove_all(&registry.join(format!("{package}.settings.json")))?;
        fsutil::remove_all(&registry.join(format!("{package}.grants.json")))?;
        fsutil::remove_all(&data)?;
        let _ = clear_cache_dir(profile, package);
    }
    collect_garbage(layout, profiles);
    Ok(())
}

/// `ListPackages`: ATL's `--list` for the profile, with each package's record fields.
pub fn list(layout: &Layout, profile: &str) -> Vec<Map<String, Value>> {
    let names = installed(layout, profile);
    let live = if names.is_empty() { None } else { atl::list(&layout.profile_base(profile)) };
    names
        .into_iter()
        .map(|name| {
            let rec = record(layout, profile, &name);
            let mut entry = rec.clone().unwrap_or_default();
            if let Some(found) = live
                .as_ref()
                .and_then(|l| l.iter().find(|e| e.get("packageName").and_then(Value::as_str) == Some(name.as_str())))
            {
                for (k, v) in found {
                    entry.insert(k.clone(), v.clone());
                }
            }
            entry.insert("packageName".into(), name.into());
            entry.insert("registered".into(), rec.is_some().into());
            entry
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn obj(v: Value) -> Map<String, Value> {
        v.as_object().unwrap().clone()
    }

    #[test]
    fn install_checks() {
        let rec = obj(json!({"signers": ["aa"], "versionCode": 5}));
        assert!(check_install(None, &obj(json!({"signers": ["aa"], "versionCode": 1}))).is_ok());
        assert!(check_install(Some(&rec), &obj(json!({"signers": ["aa"], "versionCode": 5}))).is_ok());
        assert!(matches!(
            check_install(Some(&rec), &obj(json!({"signers": ["bb"], "versionCode": 6}))),
            Err(Error::SignerMismatch(_))
        ));
        assert!(matches!(
            check_install(Some(&rec), &obj(json!({"signers": ["aa"], "versionCode": 4}))),
            Err(Error::Downgrade(_))
        ));
        assert!(matches!(
            check_install(None, &obj(json!({"cannotRun": "No x86_64 code", "signers": []}))),
            Err(Error::CannotRun(_))
        ));
        // An older install ATL knows about but the service never recorded.
        let insp =
            obj(json!({"signers": ["cc"], "versionCode": 9, "installed": {"signers": ["aa"], "versionCode": 1}}));
        assert!(matches!(check_install(None, &insp), Err(Error::SignerMismatch(_))));
    }

    #[test]
    fn sources() {
        for ok in ["file", "link", "catalog:fdroid", "app:com.aurora.store"] {
            assert!(valid_source(ok), "{ok}");
        }
        for bad in ["", "web", "app:../x", "catalog:"] {
            assert!(!valid_source(bad), "{bad}");
        }
    }

    #[test]
    fn records_skip_other_files() {
        let dir = std::env::temp_dir().join(format!("rainbow-android-records-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let l = Layout::new(dir.clone());
        let reg = l.registry_dir(PERSONAL);
        std::fs::create_dir_all(&reg).unwrap();
        std::fs::write(reg.join("com.foo.json"), r#"{"packageName":"com.foo"}"#).unwrap();
        std::fs::write(reg.join("com.foo.settings.json"), r#"{"version":1}"#).unwrap();
        std::fs::write(reg.join("com.foo.grants.json"), r#"{"version":1,"grants":{}}"#).unwrap();
        let names: Vec<_> = records(&l, PERSONAL).iter().map(|r| r["packageName"].clone()).collect();
        assert_eq!(names, vec![json!("com.foo")]);
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
