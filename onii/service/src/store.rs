// SPDX-License-Identifier: GPL-3.0-only
//! The content-addressed APK store `<base>/_apks_/<sha256>.apk` (`doc/Profiles.md`).

use crate::error::{Error, Result};
use crate::fsutil;
use crate::paths::Layout;
use sha2::{Digest, Sha256};
use std::collections::HashSet;
use std::fs::{self, OpenOptions};
use std::io::{self, Read, Write};
use std::os::unix::fs::{MetadataExt, OpenOptionsExt};
use std::path::{Path, PathBuf};

/// Largest APK the service accepts (4 GiB), so a runaway stream cannot fill the disk.
pub const MAX_APK_BYTES: u64 = 4 << 30;

pub fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

pub fn valid_sha256(s: &str) -> bool {
    s.len() == 64 && s.bytes().all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c))
}

/// A file received into the store directory, not yet named by its hash.
pub struct Incoming {
    pub path: PathBuf,
    pub sha256: String,
    pub size: u64,
    kept: bool,
}

impl Drop for Incoming {
    fn drop(&mut self) {
        if !self.kept {
            let _ = fs::remove_file(&self.path);
        }
    }
}

/// Copies `reader` into a temporary file in the store directory while hashing it.
/// `cancelled` is checked between blocks.
pub fn receive(layout: &Layout, reader: &mut dyn Read, cancelled: &dyn Fn() -> bool) -> Result<Incoming> {
    let dir = layout.store_dir();
    fsutil::ensure_dir(&dir)?;
    let path = dir.join(fsutil::temp_name("incoming"));
    let mut file = OpenOptions::new()
        .write(true)
        .create_new(true)
        .mode(0o600)
        .custom_flags(libc::O_NOFOLLOW | libc::O_CLOEXEC)
        .open(&path)?;
    let mut incoming = Incoming { path, sha256: String::new(), size: 0, kept: false };
    let mut hasher = Sha256::new();
    let mut buf = vec![0u8; 1 << 16];
    loop {
        if cancelled() {
            return Err(Error::failed("Cancelled"));
        }
        let n = match reader.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => n,
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(e) => return Err(e.into()),
        };
        incoming.size += n as u64;
        if incoming.size > MAX_APK_BYTES {
            return Err(Error::Invalid("The file is larger than any APK the service accepts".into()));
        }
        hasher.update(&buf[..n]);
        file.write_all(&buf[..n])?;
    }
    file.sync_all()?;
    incoming.sha256 = hex(&hasher.finalize());
    Ok(incoming)
}

/// Moves a received file to its place in the store (or drops it when the store already has
/// that content) and returns the store path.
pub fn commit(layout: &Layout, mut incoming: Incoming) -> Result<PathBuf> {
    let dest = layout.store_file(&incoming.sha256);
    if fsutil::is_regular_file(&dest) {
        return Ok(dest); // `incoming` is removed when dropped
    }
    fs::rename(&incoming.path, &dest)?;
    incoming.kept = true;
    Ok(dest)
}

/// The SHA-256 of a regular file.
pub fn sha256_of(path: &Path) -> Result<String> {
    let mut file = fsutil::open_nofollow(path)?;
    let mut hasher = Sha256::new();
    io::copy(&mut file, &mut hasher)?;
    Ok(hex(&hasher.finalize()))
}

/// Puts an existing file (an APK installed before the service, or one from an archive)
/// into the store, checking its hash when one is given.
pub fn add_file(layout: &Layout, path: &Path, expected: Option<&str>) -> Result<(String, PathBuf)> {
    let mut file = fsutil::open_nofollow(path)?;
    let incoming = receive(layout, &mut file, &|| false)?;
    if let Some(expected) = expected {
        if incoming.sha256 != expected {
            return Err(Error::Invalid(format!("{} does not match its checksum", path.display())));
        }
    }
    let sha = incoming.sha256.clone();
    Ok((sha, commit(layout, incoming)?))
}

/// Removes store files that no package record references and no profile hard-links.
pub fn collect_garbage(layout: &Layout, referenced: &HashSet<String>) -> Result<usize> {
    let mut removed = 0;
    for sha in fsutil::names_with_suffix(&layout.store_dir(), ".apk") {
        if !valid_sha256(&sha) || referenced.contains(&sha) {
            continue;
        }
        let path = layout.store_file(&sha);
        let Ok(meta) = fs::symlink_metadata(&path) else { continue };
        if meta.nlink() > 1 {
            continue; // still linked from some profile's _installed_apks_
        }
        fs::remove_file(&path)?;
        removed += 1;
    }
    Ok(removed)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn receive_commit_dedupe_gc() {
        let dir = std::env::temp_dir().join(format!("rainbow-android-store-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        let l = Layout::new(dir.clone());
        let a = receive(&l, &mut &b"hello"[..], &|| false).unwrap();
        assert_eq!(a.sha256, "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824");
        let path = commit(&l, a).unwrap();
        let b = receive(&l, &mut &b"hello"[..], &|| false).unwrap();
        assert_eq!(commit(&l, b).unwrap(), path);
        assert_eq!(fsutil::names_with_suffix(&l.store_dir(), ".apk").len(), 1);
        assert_eq!(fs::read_dir(l.store_dir()).unwrap().count(), 1, "no temporary files left");
        let link = dir.join("linked.apk");
        fs::hard_link(&path, &link).unwrap();
        assert_eq!(collect_garbage(&l, &HashSet::new()).unwrap(), 0);
        fs::remove_file(&link).unwrap();
        assert_eq!(collect_garbage(&l, &HashSet::new()).unwrap(), 1);
        assert!(receive(&l, &mut &b"x"[..], &|| true).is_err());
        fs::remove_dir_all(&dir).unwrap();
    }
}
