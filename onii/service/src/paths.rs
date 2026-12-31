// SPDX-License-Identifier: GPL-3.0-only
//! Where things live on disk (`doc/Profiles.md` "Layout", `doc/PackageState.md`).

use crate::error::{Error, Result};
use std::path::{Path, PathBuf};

pub const PERSONAL: &str = "personal";

/// The data base: `$ANDROID_APP_DATA_DIR`, else `~/.local/share/android_translation_layer`.
pub fn data_base() -> PathBuf {
    if let Some(dir) = std::env::var_os("ANDROID_APP_DATA_DIR").filter(|d| !d.is_empty()) {
        return PathBuf::from(dir);
    }
    let home = std::env::var_os("HOME").filter(|h| !h.is_empty()).expect("HOME required for ATL data");
    PathBuf::from(home).join(".local/share/android_translation_layer")
}

pub fn xdg_data_home() -> PathBuf {
    if let Some(dir) = std::env::var_os("XDG_DATA_HOME").filter(|d| !d.is_empty()) {
        return PathBuf::from(dir);
    }
    let home = std::env::var_os("HOME").map(PathBuf::from).unwrap_or_else(|| PathBuf::from("/"));
    home.join(".local/share")
}

/// A profile id: 1 to 32 of `a-z`, `0-9`, `-`, starting with a letter.
pub fn valid_profile_id(id: &str) -> bool {
    let b = id.as_bytes();
    !b.is_empty()
        && b.len() <= 32
        && b[0].is_ascii_lowercase()
        && b.iter().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || *c == b'-')
}

/// An Android package name as ATL accepts it: dot-separated segments of letters, digits and `_`.
pub fn valid_package(name: &str) -> bool {
    name.len() <= 255
        && !name.is_empty()
        && name.split('.').all(|seg| {
            !seg.is_empty()
                && seg.as_bytes()[0].is_ascii_alphabetic()
                && seg.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'_')
        })
}

pub fn check_profile_id(id: &str) -> Result<()> {
    if valid_profile_id(id) {
        Ok(())
    } else {
        Err(Error::Invalid(format!("\"{id}\" is not a valid profile id")))
    }
}

pub fn check_package(name: &str) -> Result<()> {
    if valid_package(name) {
        Ok(())
    } else {
        Err(Error::Invalid(format!("\"{name}\" is not a valid package name")))
    }
}

#[derive(Debug, Clone)]
pub struct Layout {
    pub base: PathBuf,
}

impl Layout {
    pub fn new(base: PathBuf) -> Self {
        Layout { base }
    }

    pub fn from_env() -> Self {
        Layout::new(data_base())
    }

    pub fn profiles_dir(&self) -> PathBuf {
        self.base.join("_profiles_")
    }

    pub fn profile_record(&self, id: &str) -> PathBuf {
        self.profiles_dir().join(format!("{id}.json"))
    }

    /// High-water mark of Android user ids handed out, so none is ever reused.
    pub fn last_user_id_file(&self) -> PathBuf {
        self.profiles_dir().join(".last-user-id")
    }

    pub fn profile_bases_dir(&self) -> PathBuf {
        self.base.join("profiles")
    }

    /// The profile base: the data base for `personal`, `profiles/<id>/` otherwise.
    pub fn profile_base(&self, id: &str) -> PathBuf {
        if id == PERSONAL {
            self.base.clone()
        } else {
            self.profile_bases_dir().join(id)
        }
    }

    pub fn store_dir(&self) -> PathBuf {
        self.base.join("_apks_")
    }

    pub fn store_file(&self, sha256: &str) -> PathBuf {
        self.store_dir().join(format!("{sha256}.apk"))
    }

    pub fn installed_dir(&self, profile: &str) -> PathBuf {
        self.profile_base(profile).join("_installed_apks_")
    }

    pub fn installed_apk(&self, profile: &str, package: &str) -> PathBuf {
        self.installed_dir(profile).join(format!("{package}.apk"))
    }

    pub fn registry_dir(&self, profile: &str) -> PathBuf {
        self.profile_base(profile).join("_registry_")
    }

    pub fn package_record(&self, profile: &str, package: &str) -> PathBuf {
        self.registry_dir(profile).join(format!("{package}.json"))
    }

    pub fn settings_file(&self, profile: &str, package: &str) -> PathBuf {
        self.registry_dir(profile).join(format!("{package}.settings.json"))
    }

    pub fn data_dir(&self, profile: &str, package: &str) -> PathBuf {
        self.profile_base(profile).join(format!("{package}_"))
    }

    /// Names at the top of the data base that belong to the service, not to `personal`'s apps.
    pub fn service_owned_top_level() -> &'static [&'static str] {
        &["_profiles_", "profiles", "_apks_"]
    }
}

/// GApplication id, Wayland app id and menu entry name of a package in a profile.
pub fn app_id(profile: &str, package: &str) -> String {
    if profile == PERSONAL {
        package.to_string()
    } else {
        format!("{package}.p_{}", profile.replace('-', "_"))
    }
}

/// The app's cache directory. `personal` keeps ATL's `/tmp/atl_cache/<package>`; other
/// profiles use the app id, so the same app in two profiles never shares a cache.
pub fn cache_dir(profile: &str, package: &str) -> PathBuf {
    Path::new("/tmp/atl_cache").join(app_id(profile, package))
}

pub fn menu_entry(app_id: &str) -> PathBuf {
    xdg_data_home().join("applications").join(format!("{app_id}.desktop"))
}

pub fn dbus_service_file(app_id: &str) -> PathBuf {
    xdg_data_home().join("dbus-1/services").join(format!("{app_id}.service"))
}

/// A new profile id made from a display name, unique among `taken`.
pub fn id_from_name(name: &str, taken: &dyn Fn(&str) -> bool) -> String {
    let mut id = String::new();
    for c in name.chars().flat_map(|c| c.to_lowercase()) {
        if c.is_ascii_lowercase() || c.is_ascii_digit() {
            id.push(c);
        } else if !id.ends_with('-') && !id.is_empty() {
            id.push('-');
        }
    }
    while id.ends_with('-') {
        id.pop();
    }
    if !id.starts_with(|c: char| c.is_ascii_lowercase()) {
        id.insert_str(0, "p-");
    }
    id.truncate(28);
    while id.ends_with('-') {
        id.pop();
    }
    if id == "p" || id.is_empty() {
        id = "profile".into();
    }
    if id != PERSONAL && !taken(&id) {
        return id;
    }
    (2..).map(|n| format!("{id}-{n}")).find(|c| !taken(c)).unwrap()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ids() {
        assert!(valid_profile_id("work"));
        assert!(valid_profile_id("a-1"));
        assert!(!valid_profile_id("1a"));
        assert!(!valid_profile_id("Work"));
        assert!(!valid_profile_id(""));
        assert!(!valid_profile_id(&"a".repeat(33)));
        assert!(!valid_profile_id("a/b"));
    }

    #[test]
    fn packages() {
        assert!(valid_package("org.example.app"));
        assert!(valid_package("com.a_b.C1"));
        assert!(!valid_package("org..x"));
        assert!(!valid_package("../x"));
        assert!(!valid_package("org.1x"));
    }

    #[test]
    fn app_ids() {
        assert_eq!(app_id("personal", "org.x"), "org.x");
        assert_eq!(app_id("my-work", "org.x"), "org.x.p_my_work");
    }

    #[test]
    fn names_to_ids() {
        let none = |_: &str| false;
        assert_eq!(id_from_name("Work", &none), "work");
        assert_eq!(id_from_name("  My Games! ", &none), "my-games");
        assert_eq!(id_from_name("2024", &none), "p-2024");
        assert_eq!(id_from_name("Personal", &none), "personal-2");
        assert_eq!(id_from_name("***", &none), "profile");
        let taken = |s: &str| s == "work" || s == "work-2";
        assert_eq!(id_from_name("Work", &taken), "work-3");
        assert!(valid_profile_id(&id_from_name(&"x".repeat(80), &none)));
    }
}
