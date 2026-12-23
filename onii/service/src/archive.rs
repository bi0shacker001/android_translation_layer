// SPDX-License-Identifier: GPL-3.0-only
//! Profile archives, version 1 (`doc/RuntimeService.md`, "Profile archive"): a tar file with
//! `profile.json`, `packages/<package>.json`, `apks/<sha256>.apk` and `data/`.

use crate::error::{Error, Result};
use crate::fsutil;
use crate::packages;
use crate::paths::{self, Layout, PERSONAL};
use crate::profiles::{self, CreateOptions, Profiles};
use crate::store;
use serde_json::{Map, Value};
use std::fs::{self, OpenOptions};
use std::io::{self, Read, Write};
use std::os::unix::fs::OpenOptionsExt;
use std::path::{Component, Path, PathBuf};

const MAX_JSON_BYTES: u64 = 1 << 20;

fn cancelled_error() -> Error {
    Error::failed("Cancelled")
}

/// Whether a path inside the profile base is left out of `data/`.
fn excluded(rel: &Path, personal: bool) -> bool {
    let mut parts = rel.components().filter_map(|c| match c {
        Component::Normal(s) => s.to_str(),
        _ => None,
    });
    let first = parts.next().unwrap_or("");
    if first == "_installed_apks_" {
        return true;
    }
    if personal && Layout::service_owned_top_level().contains(&first) {
        return true;
    }
    if first == "_registry_" {
        if let Some(name) = parts.next() {
            if name.contains(".icon.") {
                return true;
            }
        }
    }
    false
}

/// `ExportProfile`: writes the archive of a profile to `out`.
pub fn export(
    layout: &Layout,
    profiles: &Profiles,
    id: &str,
    out: &mut dyn Write,
    cancelled: &dyn Fn() -> bool,
    progress: &dyn Fn(f64),
) -> Result<()> {
    let mut record = profiles.get(id)?;
    if record.get("state").and_then(Value::as_str) == Some("locked") {
        return Err(Error::Locked(format!("Unlock the profile \"{id}\" before exporting it")));
    }
    record.remove("id");
    record.remove("userId");
    let mut tar = tar::Builder::new(out);
    tar.follow_symlinks(false);
    append_bytes(&mut tar, "profile.json", &json_bytes(&Value::Object(record))?)?;

    // Packages and their APKs. An app installed before the service has no record yet;
    // it gets a minimal one in the archive.
    let mut apks: Vec<(String, PathBuf)> = Vec::new();
    for package in packages::installed(layout, id) {
        let installed = layout.installed_apk(id, &package);
        let mut rec = packages::record(layout, id, &package).unwrap_or_else(|| {
            let mut m = Map::new();
            m.insert("version".into(), 1.into());
            m.insert("packageName".into(), package.clone().into());
            m.insert("source".into(), "file".into());
            m
        });
        let sha = match rec.get("apkSha256").and_then(Value::as_str) {
            Some(sha) if store::valid_sha256(sha) => sha.to_string(),
            _ => store::sha256_of(&installed)?,
        };
        rec.insert("apkSha256".into(), sha.clone().into());
        append_bytes(&mut tar, &format!("packages/{package}.json"), &json_bytes(&Value::Object(rec))?)?;
        let from_store = layout.store_file(&sha);
        let path = if fsutil::is_regular_file(&from_store) { from_store } else { installed };
        if !apks.iter().any(|(s, _)| *s == sha) {
            apks.push((sha, path));
        }
    }
    let total = apks.len().max(1) as f64;
    for (n, (sha, path)) in apks.iter().enumerate() {
        if cancelled() {
            return Err(cancelled_error());
        }
        let mut file = fsutil::open_nofollow(path)?;
        tar.append_file(format!("apks/{sha}.apk"), &mut file)?;
        progress(0.5 * (n + 1) as f64 / total);
    }

    // data/: the profile base, without the installed APKs and icons.
    let base = layout.profile_base(id);
    let personal = id == PERSONAL;
    let mut stack = vec![PathBuf::new()];
    while let Some(rel) = stack.pop() {
        if cancelled() {
            return Err(cancelled_error());
        }
        let Ok(entries) = fs::read_dir(base.join(&rel)) else { continue };
        let mut entries: Vec<_> = entries.flatten().collect();
        entries.sort_by_key(|e| e.file_name());
        for entry in entries {
            let child = rel.join(entry.file_name());
            if excluded(&child, personal) || entry.file_name().to_string_lossy().starts_with(".rainbow-") {
                continue;
            }
            let Ok(meta) = fs::symlink_metadata(entry.path()) else { continue };
            let name = Path::new("data").join(&child);
            if meta.is_dir() {
                tar.append_dir(&name, entry.path())?;
                stack.push(child);
            } else if meta.is_file() {
                let mut file = fsutil::open_nofollow(&entry.path())?;
                tar.append_file(&name, &mut file)?;
            } // symbolic links, sockets and devices are not archived
        }
    }
    tar.into_inner()?.flush()?;
    progress(1.0);
    Ok(())
}

fn json_bytes(v: &Value) -> Result<Vec<u8>> {
    let mut b = serde_json::to_vec_pretty(v)?;
    b.push(b'\n');
    Ok(b)
}

fn append_bytes<W: Write>(tar: &mut tar::Builder<W>, name: &str, bytes: &[u8]) -> Result<()> {
    let mut header = tar::Header::new_gnu();
    header.set_size(bytes.len() as u64);
    header.set_mode(0o600);
    header.set_entry_type(tar::EntryType::Regular);
    header.set_mtime(
        std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0),
    );
    header.set_cksum();
    tar.append_data(&mut header, name, bytes)?;
    Ok(())
}

/// Path parts of an archive entry, refusing anything absolute or with `..`.
fn safe_parts(path: &Path) -> Option<Vec<String>> {
    let mut parts = Vec::new();
    for c in path.components() {
        match c {
            Component::Normal(s) => parts.push(s.to_str()?.to_string()),
            Component::CurDir => {}
            _ => return None,
        }
    }
    (!parts.is_empty()).then_some(parts)
}

fn read_limited(entry: &mut dyn Read, limit: u64) -> Result<Vec<u8>> {
    let mut buf = Vec::new();
    entry.take(limit + 1).read_to_end(&mut buf)?;
    if buf.len() as u64 > limit {
        return Err(Error::Invalid("The archive has a file that is too large to be a record".into()));
    }
    Ok(buf)
}

fn write_new(path: &Path, reader: &mut dyn Read) -> Result<()> {
    fsutil::ensure_dir(path.parent().ok_or_else(|| Error::failed("bad path"))?)?;
    let mut file = OpenOptions::new()
        .write(true)
        .create_new(true)
        .mode(0o600)
        .custom_flags(libc::O_NOFOLLOW | libc::O_CLOEXEC)
        .open(path)?;
    io::copy(reader, &mut file)?;
    Ok(())
}

/// `ImportProfile`: a new profile from an archive. The archive's id is never reused.
/// `name` replaces the archive's name when it is not empty. Returns the new id.
pub fn import(
    layout: &Layout,
    profiles: &Profiles,
    input: &mut dyn Read,
    name: &str,
    cancelled: &dyn Fn() -> bool,
    progress: &dyn Fn(f64),
) -> Result<String> {
    fsutil::ensure_dir(&layout.profile_bases_dir())?;
    let staging = layout.profile_bases_dir().join(fsutil::temp_name("rainbow-import"));
    fs::create_dir(&staging)?;
    let result = import_into(layout, profiles, input, name, &staging, cancelled, progress);
    let _ = fsutil::remove_all(&staging);
    result
}

fn import_into(
    layout: &Layout,
    profiles: &Profiles,
    input: &mut dyn Read,
    name: &str,
    staging: &Path,
    cancelled: &dyn Fn() -> bool,
    progress: &dyn Fn(f64),
) -> Result<String> {
    let mut profile_json: Option<Map<String, Value>> = None;
    let mut package_records: Vec<Map<String, Value>> = Vec::new();
    let mut archive = tar::Archive::new(input);
    for entry in archive.entries()? {
        if cancelled() {
            return Err(cancelled_error());
        }
        let mut entry = entry?;
        let kind = entry.header().entry_type();
        let Some(parts) = safe_parts(&entry.path()?) else {
            return Err(Error::Invalid("The archive has a file outside its own folders".into()));
        };
        let is_file = kind.is_file();
        if !is_file && !kind.is_dir() {
            continue; // links and special files are never unpacked
        }
        match (parts[0].as_str(), parts.len(), is_file) {
            ("profile.json", 1, true) => {
                let bytes = read_limited(&mut entry, MAX_JSON_BYTES)?;
                match serde_json::from_slice(&bytes) {
                    Ok(Value::Object(m)) => profile_json = Some(m),
                    _ => return Err(Error::Invalid("The archive's profile.json is not valid".into())),
                }
            }
            ("packages", 2, true) => {
                let bytes = read_limited(&mut entry, MAX_JSON_BYTES)?;
                if let Ok(Value::Object(m)) = serde_json::from_slice(&bytes) {
                    package_records.push(m);
                }
            }
            ("apks", 2, true) => {
                let sha = parts[1].strip_suffix(".apk").unwrap_or("");
                if !store::valid_sha256(sha) {
                    return Err(Error::Invalid("The archive has an APK with a bad name".into()));
                }
                write_new(&staging.join("apks").join(&parts[1]), &mut entry)?;
            }
            ("data", n, true) if n > 1 => {
                let rel: PathBuf = parts[1..].iter().collect();
                write_new(&staging.join("data").join(rel), &mut entry)?;
            }
            ("data", _, false) => {
                let rel: PathBuf = parts[1..].iter().collect();
                fsutil::ensure_dir(&staging.join("data").join(rel))?;
            }
            _ => {}
        }
    }
    progress(0.4);
    let record = profile_json.ok_or_else(|| Error::Invalid("The file is not an Android profile archive".into()))?;
    if record.get("version").and_then(Value::as_u64) != Some(1) {
        return Err(Error::Invalid("The archive is from a newer version".into()));
    }
    let str_of = |k: &str| record.get(k).and_then(Value::as_str).map(str::to_string);
    let mut kind = str_of("kind").unwrap_or_else(|| "custom".into());
    if kind == "personal" || !profiles::KINDS.contains(&kind.as_str()) {
        kind = "custom".into();
    }
    let display =
        if name.trim().is_empty() { str_of("name").unwrap_or_else(|| "Imported".into()) } else { name.to_string() };
    let options = CreateOptions {
        id: None,
        color: str_of("color").filter(|c| profiles::valid_color(c)),
        security_profile: str_of("securityProfile").filter(|s| profiles::valid_security_profile(s)),
    };
    let id = profiles.create(&display, &kind, &options)?;
    let finish = || -> Result<()> {
        let base = layout.profile_base(&id);
        let data = staging.join("data");
        if fsutil::is_real_dir(&data) {
            for entry in fs::read_dir(&data)? {
                let entry = entry?;
                let file_name = entry.file_name();
                if file_name == "_installed_apks_" {
                    continue;
                }
                let dest = base.join(&file_name);
                fsutil::remove_all(&dest)?; // only the empty storage/ made by create
                fs::rename(entry.path(), dest)?;
            }
        }
        // Keep the archive's other record keys, but never its id or user id.
        let mut update = Map::new();
        for (k, v) in &record {
            if !matches!(
                k.as_str(),
                "id" | "userId" | "name" | "kind" | "color" | "securityProfile" | "state" | "created" | "version"
            ) {
                update.insert(k.clone(), v.clone());
            }
        }
        if !update.is_empty() {
            fsutil::update_json_object(&layout.profile_record(&id), &update)?;
        }
        let total = package_records.len().max(1) as f64;
        for (n, rec) in package_records.iter().enumerate() {
            if cancelled() {
                return Err(cancelled_error());
            }
            let Some(package) = rec.get("packageName").and_then(Value::as_str).filter(|p| paths::valid_package(p))
            else {
                continue;
            };
            let Some(sha) = rec.get("apkSha256").and_then(Value::as_str).filter(|s| store::valid_sha256(s)) else {
                continue;
            };
            let apk = staging.join("apks").join(format!("{sha}.apk"));
            if !fsutil::is_regular_file(&apk) {
                return Err(Error::Invalid(format!("The archive lacks the APK of {package}")));
            }
            let (_, store_path) = store::add_file(layout, &apk, Some(sha))?;
            fsutil::link_or_copy(&store_path, &layout.installed_apk(&id, package))?;
            fsutil::write_json(&layout.package_record(&id, package), &Value::Object(rec.clone()))?;
            let _ = crate::atl::install_menu_entry(layout, &id, &layout.installed_apk(&id, package));
            progress(0.4 + 0.6 * (n + 1) as f64 / total);
        }
        Ok(())
    };
    if let Err(e) = finish() {
        let _ = profiles.remove(&id);
        packages::collect_garbage(layout, profiles);
        return Err(e);
    }
    Ok(id)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exclusions() {
        assert!(excluded(Path::new("_installed_apks_/a.apk"), false));
        assert!(excluded(Path::new("_registry_/a.icon.png"), false));
        assert!(!excluded(Path::new("_registry_/a.json"), false));
        assert!(excluded(Path::new("profiles/work"), true));
        assert!(!excluded(Path::new("profiles/work"), false));
        assert!(!excluded(Path::new("org.x_/files/a"), true));
    }

    #[test]
    fn unsafe_paths() {
        assert!(safe_parts(Path::new("../x")).is_none());
        assert!(safe_parts(Path::new("/etc/passwd")).is_none());
        assert!(safe_parts(Path::new("data/../../x")).is_none());
        assert_eq!(safe_parts(Path::new("./data/a")).unwrap(), vec!["data", "a"]);
    }
}
