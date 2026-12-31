// SPDX-License-Identifier: GPL-3.0-only
//! Stage an inspected APK set next to its destination before replacing any installed files.
use crate::{
    atl,
    error::{Error, Result},
    fsutil,
    paths::Layout,
    store,
};
use serde_json::{Map, Value};
use std::{
    fs,
    os::unix::fs::DirBuilderExt,
    path::{Path, PathBuf},
};

pub fn source_hash(record: &Map<String, Value>) -> Option<&str> {
    record.get("bundleSha256").or_else(|| record.get("apkSha256")).and_then(Value::as_str)
}

struct Scratch(PathBuf);
impl Drop for Scratch {
    fn drop(&mut self) {
        let _ = fsutil::remove_all(&self.0);
    }
}

pub fn check(info: &Map<String, Value>) -> Result<()> {
    // One APK that is itself a split, or a base that cannot run without its splits, is an
    // incomplete set (ATL's `--inspect` reports both; doc/PackageState.md, "App bundles").
    if info.get("bundle").is_none() {
        if let Some(split) = info.get("split").and_then(Value::as_str) {
            return Err(Error::Invalid(format!(
                "This is the split APK \"{split}\", not an app; install it with its base APK"
            )));
        }
        if info.get("needsSplits").and_then(Value::as_bool).unwrap_or(false) {
            return Err(Error::Invalid("This app needs its split APKs; install the whole APK set".into()));
        }
    }
    if let Some(bundle) = info.get("bundle") {
        // An absent or malformed list is not proof that there are no expansion files.
        if !bundle.get("obb").and_then(Value::as_array).is_some_and(Vec::is_empty) {
            return Err(Error::Invalid(
                "This bundle has OBB expansion files, which can't be installed here yet".into(),
            ));
        }
        if !bundle.get("consistentVersions").and_then(Value::as_bool).unwrap_or(false) {
            return Err(Error::Invalid("The APKs in this bundle are not all the same version".into()));
        }
    }
    Ok(())
}

pub fn publish(
    layout: &Layout,
    profile: &str,
    package: &str,
    source: &Path,
    mut record: Map<String, Value>,
) -> Result<()> {
    let dir = layout.installed_dir(profile);
    fsutil::ensure_dir(&dir)?;
    let temp = dir.join(fsutil::temp_name("package"));
    fs::DirBuilder::new().mode(0o700).create(&temp)?;
    let scratch = Scratch(temp);
    let root = &scratch.0;
    let staged = root.join("new.apk");
    let parts = root.join("apk");
    if let Some(hash) = record.get("bundleSha256").and_then(Value::as_str) {
        if store::sha256_of(source)? != hash {
            return Err(Error::Invalid("The approved APK set changed".into()));
        }
        let base = layout.profile_base(profile);
        let info = atl::inspect(&base, source)?;
        check(&info)?;
        if info.get("packageName").and_then(Value::as_str) != Some(package) || !info.contains_key("bundle") {
            return Err(Error::Invalid("The APK set does not match its package".into()));
        }
        let status = atl::command(&base)
            .arg("--unpack-bundle")
            .arg(source)
            .arg(root)
            .stdout(std::process::Stdio::null())
            .status()?;
        if !status.success() {
            return Err(Error::Invalid("Could not unpack the APK set".into()));
        }
        let name = info["bundle"]["base"]
            .as_str()
            .filter(|s| !s.contains('/') && s.ends_with(".apk"))
            .ok_or_else(|| Error::Invalid("Invalid base APK name".into()))?;
        fs::rename(parts.join(name), &staged)?;
        record.insert("apkSha256".into(), store::sha256_of(&staged)?.into());
    } else {
        fsutil::link_or_copy(source, &staged)?;
    }
    let dest = layout.installed_apk(profile, package);
    let splits = dir.join(format!("{package}.splits"));
    let old = root.join("old.apk");
    let previous = root.join("previous");
    if dest.try_exists()? {
        fsutil::link_or_copy(&dest, &old)?;
    }
    if splits.try_exists()? {
        fs::rename(&splits, &previous)?;
    }
    let mut changed = false;
    let result = (|| {
        if parts.is_dir() {
            fs::rename(&parts, &splits)?;
        }
        fs::rename(&staged, &dest)?;
        changed = true;
        fsutil::write_json(&layout.package_record(profile, package), &Value::Object(record))
    })();
    if result.is_err() {
        if changed {
            if old.exists() {
                fs::rename(old, dest)?;
            } else {
                fs::remove_file(dest)?;
            }
        }
        if splits.exists() {
            fs::rename(&splits, &parts)?;
        }
        if previous.exists() {
            fs::rename(previous, splits)?;
        }
    }
    result
}

#[cfg(test)]
mod tests {
    use super::check;
    use serde_json::{json, Map, Value};

    fn info(value: Value) -> Map<String, Value> {
        value.as_object().unwrap().clone()
    }

    #[test]
    fn a_lone_split_or_a_base_that_needs_splits_is_refused() {
        assert!(check(&info(json!({"packageName": "a.b"}))).is_ok());
        assert!(check(&info(json!({"packageName": "a.b", "split": "config.en"}))).is_err());
        assert!(check(&info(json!({"packageName": "a.b", "needsSplits": true}))).is_err());
        assert!(check(&info(json!({"packageName": "a.b", "needsSplits": false}))).is_ok());
    }

    #[test]
    fn a_set_must_have_one_version_and_no_expansion_files() {
        let set = |obb: Value, same: bool| info(json!({"bundle": {"obb": obb, "consistentVersions": same}}));
        assert!(check(&set(json!([]), true)).is_ok());
        assert!(check(&set(json!([]), false)).is_err());
        assert!(check(&set(json!(["main.1.a.b.obb"]), true)).is_err());
    }
}
