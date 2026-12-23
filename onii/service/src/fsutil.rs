// SPDX-License-Identifier: GPL-3.0-only
//! File helpers that follow the rules of `doc/PackageState.md`: no symbolic links are
//! followed, JSON files are replaced atomically and unknown keys are kept.

use crate::error::{Error, Result};
use serde_json::{Map, Value};
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Write};
use std::os::unix::fs::{DirBuilderExt, MetadataExt, OpenOptionsExt};
use std::path::Path;
use std::sync::atomic::{AtomicU64, Ordering};

static TEMP_COUNTER: AtomicU64 = AtomicU64::new(0);

/// A name for a temporary file that no other writer in this process uses.
pub fn temp_name(prefix: &str) -> String {
    let n = TEMP_COUNTER.fetch_add(1, Ordering::Relaxed);
    format!(".{prefix}-{}-{n}.tmp", std::process::id())
}

/// Creates `dir` and its parents (mode 0700 for new ones) and checks that it is a real
/// directory, not a symbolic link.
pub fn ensure_dir(dir: &Path) -> Result<()> {
    match fs::symlink_metadata(dir) {
        Ok(m) if m.is_dir() => return Ok(()),
        Ok(_) => return Err(Error::failed(format!("{} is not a directory", dir.display()))),
        Err(e) if e.kind() == io::ErrorKind::NotFound => {}
        Err(e) => return Err(e.into()),
    }
    if let Some(parent) = dir.parent() {
        ensure_dir(parent)?;
    }
    match fs::DirBuilder::new().mode(0o700).create(dir) {
        Ok(()) => {}
        Err(e) if e.kind() == io::ErrorKind::AlreadyExists => {}
        Err(e) => return Err(e.into()),
    }
    let m = fs::symlink_metadata(dir)?;
    if m.is_dir() {
        Ok(())
    } else {
        Err(Error::failed(format!("{} is not a directory", dir.display())))
    }
}

/// True when `path` exists and is a real directory.
pub fn is_real_dir(path: &Path) -> bool {
    fs::symlink_metadata(path).map(|m| m.is_dir()).unwrap_or(false)
}

/// True when `path` exists and is a regular file (not a link to one).
pub fn is_regular_file(path: &Path) -> bool {
    fs::symlink_metadata(path).map(|m| m.is_file()).unwrap_or(false)
}

/// Opens a regular file for reading without following a symbolic link at the last step.
pub fn open_nofollow(path: &Path) -> io::Result<File> {
    let file = OpenOptions::new().read(true).custom_flags(libc::O_NOFOLLOW | libc::O_CLOEXEC).open(path)?;
    if !file.metadata()?.is_file() {
        return Err(io::Error::new(io::ErrorKind::InvalidInput, "not a regular file"));
    }
    Ok(file)
}

pub fn read_to_string_nofollow(path: &Path) -> io::Result<String> {
    let mut s = String::new();
    open_nofollow(path)?.read_to_string(&mut s)?;
    Ok(s)
}

/// Reads a JSON object. A missing file is `Ok(None)`; an unreadable or invalid one is
/// treated as absent too, as the grants file rules say.
pub fn read_json_object(path: &Path) -> Option<Map<String, Value>> {
    let text = read_to_string_nofollow(path).ok()?;
    match serde_json::from_str::<Value>(&text) {
        Ok(Value::Object(map)) => Some(map),
        _ => None,
    }
}

/// Writes `bytes` to `path` atomically: a new temporary file in the same directory, flushed,
/// then renamed over the old one.
pub fn write_atomic(path: &Path, bytes: &[u8]) -> Result<()> {
    let dir = path.parent().ok_or_else(|| Error::failed("path has no directory"))?;
    ensure_dir(dir)?;
    let name = path.file_name().and_then(|n| n.to_str()).unwrap_or("file");
    let temp = dir.join(temp_name(name));
    let result = (|| -> io::Result<()> {
        let mut file = OpenOptions::new()
            .write(true)
            .create_new(true)
            .mode(0o600)
            .custom_flags(libc::O_NOFOLLOW | libc::O_CLOEXEC)
            .open(&temp)?;
        file.write_all(bytes)?;
        file.sync_all()?;
        fs::rename(&temp, path)
    })();
    if result.is_err() {
        let _ = fs::remove_file(&temp);
    }
    result.map_err(Error::from)
}

/// Writes a JSON value atomically, pretty-printed with a trailing newline.
pub fn write_json(path: &Path, value: &Value) -> Result<()> {
    let mut text = serde_json::to_string_pretty(value)?;
    text.push('\n');
    write_atomic(path, text.as_bytes())
}

/// Updates the JSON object at `path`, keeping every key the update does not set.
pub fn update_json_object(path: &Path, update: &Map<String, Value>) -> Result<Map<String, Value>> {
    let mut map = read_json_object(path).unwrap_or_default();
    for (k, v) in update {
        map.insert(k.clone(), v.clone());
    }
    write_json(path, &Value::Object(map.clone()))?;
    Ok(map)
}

/// Removes a file or a whole tree without following symbolic links. Missing is fine.
pub fn remove_all(path: &Path) -> Result<()> {
    match fs::symlink_metadata(path) {
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(()),
        Err(e) => Err(e.into()),
        // remove_dir_all never follows symbolic links inside the tree.
        Ok(m) if m.is_dir() => fs::remove_dir_all(path).map_err(Error::from),
        Ok(_) => fs::remove_file(path).map_err(Error::from),
    }
}

/// Removes everything inside `dir` except the top-level names in `keep`.
pub fn empty_dir_except(dir: &Path, keep: &[&str]) -> Result<()> {
    if !is_real_dir(dir) {
        return Ok(());
    }
    for entry in fs::read_dir(dir)? {
        let entry = entry?;
        let name = entry.file_name();
        if keep.iter().any(|k| name == *k) {
            continue;
        }
        remove_all(&entry.path())?;
    }
    Ok(())
}

/// Bytes used by regular files under `path`, not following symbolic links.
pub fn tree_size(path: &Path, skip_top: &[&str]) -> u64 {
    fn walk(path: &Path, skip: &[&str], depth: usize) -> u64 {
        let Ok(meta) = fs::symlink_metadata(path) else { return 0 };
        if meta.is_file() {
            return meta.size();
        }
        if !meta.is_dir() {
            return 0;
        }
        let Ok(entries) = fs::read_dir(path) else { return 0 };
        entries
            .flatten()
            .filter(|e| depth > 0 || !skip.iter().any(|s| e.file_name() == *s))
            .map(|e| walk(&e.path(), skip, depth + 1))
            .sum()
    }
    walk(path, skip_top, 0)
}

/// Makes `dest` the same file as `src`: a hard link when both are on one file system, else
/// a copy. Replaces `dest` atomically.
pub fn link_or_copy(src: &Path, dest: &Path) -> Result<()> {
    let dir = dest.parent().ok_or_else(|| Error::failed("path has no directory"))?;
    ensure_dir(dir)?;
    let temp = dir.join(temp_name("link"));
    if fs::hard_link(src, &temp).is_err() {
        let mut from = open_nofollow(src)?;
        let mut to = OpenOptions::new()
            .write(true)
            .create_new(true)
            .mode(0o600)
            .custom_flags(libc::O_NOFOLLOW | libc::O_CLOEXEC)
            .open(&temp)?;
        if let Err(e) = io::copy(&mut from, &mut to).and_then(|_| to.sync_all()) {
            let _ = fs::remove_file(&temp);
            return Err(e.into());
        }
    }
    fs::rename(&temp, dest).map_err(|e| {
        let _ = fs::remove_file(&temp);
        Error::from(e)
    })
}

/// File names (without the suffix) of the regular files in `dir` that end in `suffix`.
pub fn names_with_suffix(dir: &Path, suffix: &str) -> Vec<String> {
    let Ok(entries) = fs::read_dir(dir) else { return Vec::new() };
    let mut names: Vec<String> = entries
        .flatten()
        .filter(|e| e.file_type().map(|t| t.is_file()).unwrap_or(false))
        .filter_map(|e| e.file_name().into_string().ok())
        .filter(|n| !n.starts_with('.'))
        .filter_map(|n| n.strip_suffix(suffix).map(str::to_string))
        .collect();
    names.sort();
    names
}

#[cfg(test)]
mod tests {
    use super::*;

    fn scratch(name: &str) -> std::path::PathBuf {
        let dir = std::env::temp_dir().join(format!("rainbow-android-fsutil-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn update_keeps_unknown_keys() {
        let dir = scratch("update");
        let file = dir.join("a.json");
        fs::write(&file, r#"{"version":1,"future":"kept","name":"Old"}"#).unwrap();
        let mut update = Map::new();
        update.insert("name".into(), Value::from("New"));
        let map = update_json_object(&file, &update).unwrap();
        assert_eq!(map["future"], "kept");
        assert_eq!(read_json_object(&file).unwrap()["name"], "New");
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn symlinks_are_not_followed() {
        let dir = scratch("links");
        fs::write(dir.join("real.json"), "{}").unwrap();
        std::os::unix::fs::symlink(dir.join("real.json"), dir.join("link.json")).unwrap();
        assert!(read_json_object(&dir.join("link.json")).is_none());
        assert!(read_json_object(&dir.join("real.json")).is_some());
        fs::create_dir(dir.join("d")).unwrap();
        std::os::unix::fs::symlink(&dir, dir.join("d/loop")).unwrap();
        assert_eq!(tree_size(&dir.join("d"), &[]), 0);
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn empty_keeps_named() {
        let dir = scratch("empty");
        fs::create_dir_all(dir.join("lib")).unwrap();
        fs::write(dir.join("lib/x.so"), "x").unwrap();
        fs::create_dir_all(dir.join("files")).unwrap();
        fs::write(dir.join("files/a"), "a").unwrap();
        empty_dir_except(&dir, &["lib"]).unwrap();
        assert!(dir.join("lib/x.so").exists());
        assert!(!dir.join("files").exists());
        fs::remove_dir_all(&dir).unwrap();
    }
}
