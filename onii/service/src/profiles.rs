// SPDX-License-Identifier: GPL-3.0-only
//! Profile records `<base>/_profiles_/<id>.json` and profile bases (`doc/Profiles.md`).

use crate::error::{Error, Result};
use crate::fsutil;
use crate::paths::{self, Layout, PERSONAL};
use crate::timefmt;
use serde_json::{Map, Value};
use std::fs;

pub const KINDS: &[&str] = &["personal", "work", "private", "disposable", "custom"];
pub const STATES: &[&str] = &["active", "paused", "locked"];
/// The first Android user id given to a profile other than `personal` (which is 0).
pub const FIRST_USER_ID: u64 = 10;

pub fn default_color(kind: &str) -> &'static str {
    match kind {
        "personal" => "#1565c0",
        "work" => "#2e7d32",
        "private" => "#6a1b9a",
        "disposable" => "#757575",
        _ => "#00838f",
    }
}

pub fn default_security_profile(kind: &str) -> &'static str {
    match kind {
        "work" | "private" => "strict",
        _ => "everyday",
    }
}

pub fn valid_color(color: &str) -> bool {
    color.len() == 7 && color.starts_with('#') && color[1..].bytes().all(|c| c.is_ascii_hexdigit())
}

pub fn valid_security_profile(name: &str) -> bool {
    !name.is_empty()
        && name.len() <= 64
        && name.bytes().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == b'-' || c == b'_')
}

pub fn check_name(name: &str) -> Result<()> {
    let trimmed = name.trim();
    if trimmed.is_empty() || trimmed.chars().count() > 64 || trimmed.chars().any(char::is_control) {
        return Err(Error::Invalid("A profile name is 1 to 64 characters with no line breaks".into()));
    }
    Ok(())
}

/// What `CreateProfile` takes besides the name and kind.
#[derive(Debug, Default, Clone)]
pub struct CreateOptions {
    pub id: Option<String>,
    pub color: Option<String>,
    pub security_profile: Option<String>,
}

/// What `UpdateProfile` may change.
#[derive(Debug, Default, Clone)]
pub struct Changes {
    pub name: Option<String>,
    pub color: Option<String>,
    pub security_profile: Option<String>,
}

pub struct Profiles {
    pub layout: Layout,
}

fn str_field<'a>(map: &'a Map<String, Value>, key: &str) -> Option<&'a str> {
    map.get(key).and_then(Value::as_str)
}

impl Profiles {
    pub fn new(layout: Layout) -> Self {
        Profiles { layout }
    }

    fn personal_defaults() -> Map<String, Value> {
        let mut m = Map::new();
        m.insert("version".into(), 1.into());
        m.insert("id".into(), PERSONAL.into());
        m.insert("userId".into(), 0.into());
        m.insert("name".into(), "Personal".into());
        m.insert("kind".into(), "personal".into());
        m.insert("color".into(), default_color("personal").into());
        m.insert("securityProfile".into(), default_security_profile("personal").into());
        m.insert("state".into(), "active".into());
        m.insert("created".into(), Value::Null);
        m
    }

    /// True when the profile exists: `personal` always, others need a record and a base.
    pub fn exists(&self, id: &str) -> bool {
        if id == PERSONAL {
            return true;
        }
        paths::valid_profile_id(id)
            && fsutil::is_regular_file(&self.layout.profile_record(id))
            && fsutil::is_real_dir(&self.layout.profile_base(id))
    }

    /// The profile record. `personal` gets its defaults for any key its file lacks; the
    /// id-dependent keys always come from the path, never from the file.
    pub fn get(&self, id: &str) -> Result<Map<String, Value>> {
        paths::check_profile_id(id)?;
        if id == PERSONAL {
            let mut m = Self::personal_defaults();
            if let Some(file) = fsutil::read_json_object(&self.layout.profile_record(id)) {
                for (k, v) in file {
                    if !matches!(k.as_str(), "id" | "userId" | "kind") {
                        m.insert(k, v);
                    }
                }
            }
            return Ok(m);
        }
        if !self.exists(id) {
            return Err(Error::NoSuchProfile(format!("There is no Android profile \"{id}\"")));
        }
        let mut m = fsutil::read_json_object(&self.layout.profile_record(id))
            .ok_or_else(|| Error::failed(format!("The record of profile \"{id}\" cannot be read")))?;
        m.insert("id".into(), id.into());
        Ok(m)
    }

    pub fn kind(&self, id: &str) -> Result<String> {
        Ok(str_field(&self.get(id)?, "kind").unwrap_or("custom").to_string())
    }

    pub fn state(&self, id: &str) -> Result<String> {
        Ok(str_field(&self.get(id)?, "state").unwrap_or("active").to_string())
    }

    /// Fails with `Paused` or `Locked` unless the profile is active.
    pub fn require_active(&self, id: &str) -> Result<()> {
        match self.state(id)?.as_str() {
            "paused" => Err(Error::Paused(format!("The profile \"{id}\" is paused"))),
            "locked" => Err(Error::Locked(format!("The profile \"{id}\" is locked"))),
            _ => Ok(()),
        }
    }

    /// Ids of every profile, `personal` first, then in the order they were made (user ids
    /// only ever grow, so they order profiles even when two were made in the same second).
    pub fn ids(&self) -> Vec<String> {
        let mut others: Vec<(u64, String)> = fsutil::names_with_suffix(&self.layout.profiles_dir(), ".json")
            .into_iter()
            .filter(|id| id != PERSONAL && self.exists(id))
            .map(|id| {
                let user_id =
                    self.get(&id).ok().and_then(|m| m.get("userId").and_then(Value::as_u64)).unwrap_or(u64::MAX);
                (user_id, id)
            })
            .collect();
        others.sort();
        std::iter::once(PERSONAL.to_string()).chain(others.into_iter().map(|(_, id)| id)).collect()
    }

    pub fn list(&self) -> Vec<Map<String, Value>> {
        self.ids().iter().filter_map(|id| self.get(id).ok()).collect()
    }

    fn allocate_user_id(&self) -> Result<u64> {
        let mark = self.layout.last_user_id_file();
        let mut highest = fsutil::read_to_string_nofollow(&mark)
            .ok()
            .and_then(|s| s.trim().parse::<u64>().ok())
            .unwrap_or(FIRST_USER_ID - 1);
        for id in self.ids() {
            if let Ok(m) = self.get(&id) {
                highest = highest.max(m.get("userId").and_then(Value::as_u64).unwrap_or(0));
            }
        }
        let next = highest.max(FIRST_USER_ID - 1) + 1;
        fsutil::write_atomic(&mark, format!("{next}\n").as_bytes())?;
        Ok(next)
    }

    pub fn create(&self, name: &str, kind: &str, options: &CreateOptions) -> Result<String> {
        check_name(name)?;
        if !KINDS.contains(&kind) || kind == "personal" {
            return Err(Error::Invalid(format!("\"{kind}\" is not a kind of profile that can be created")));
        }
        let color = options.color.clone().unwrap_or_else(|| default_color(kind).to_string());
        if !valid_color(&color) {
            return Err(Error::Invalid(format!("\"{color}\" is not a #rrggbb colour")));
        }
        let security = options.security_profile.clone().unwrap_or_else(|| default_security_profile(kind).to_string());
        if !valid_security_profile(&security) {
            return Err(Error::Invalid(format!("\"{security}\" is not a security profile name")));
        }
        let taken = |id: &str| {
            fsutil::is_regular_file(&self.layout.profile_record(id))
                || fs::symlink_metadata(self.layout.profile_base(id)).is_ok()
        };
        let id = match &options.id {
            Some(id) => {
                paths::check_profile_id(id)?;
                if id == PERSONAL || taken(id) {
                    return Err(Error::Invalid(format!("The profile id \"{id}\" is already used")));
                }
                id.clone()
            }
            None => paths::id_from_name(name, &taken),
        };
        fsutil::ensure_dir(&self.layout.profiles_dir())?;
        let user_id = self.allocate_user_id()?;
        let base = self.layout.profile_base(&id);
        fsutil::ensure_dir(&self.layout.profile_bases_dir())?;
        fs::create_dir(&base).map_err(|e| Error::failed(format!("Cannot create {}: {e}", base.display())))?;
        fsutil::ensure_dir(&base.join("storage"))?;
        let mut record = Map::new();
        record.insert("version".into(), 1.into());
        record.insert("id".into(), id.clone().into());
        record.insert("userId".into(), user_id.into());
        record.insert("name".into(), name.trim().into());
        record.insert("kind".into(), kind.into());
        record.insert("color".into(), color.into());
        record.insert("securityProfile".into(), security.into());
        // A private profile starts unlocked, as Android's private space does right after setup.
        record.insert("state".into(), "active".into());
        record.insert("created".into(), timefmt::now().into());
        if let Err(e) = fsutil::write_json(&self.layout.profile_record(&id), &Value::Object(record)) {
            let _ = fsutil::remove_all(&base);
            return Err(e);
        }
        Ok(id)
    }

    pub fn update(&self, id: &str, changes: &Changes) -> Result<()> {
        self.get(id)?;
        let mut update = Map::new();
        if let Some(name) = &changes.name {
            check_name(name)?;
            update.insert("name".into(), name.trim().into());
        }
        if let Some(color) = &changes.color {
            if !valid_color(color) {
                return Err(Error::Invalid(format!("\"{color}\" is not a #rrggbb colour")));
            }
            update.insert("color".into(), color.clone().into());
        }
        if let Some(s) = &changes.security_profile {
            if !valid_security_profile(s) {
                return Err(Error::Invalid(format!("\"{s}\" is not a security profile name")));
            }
            update.insert("securityProfile".into(), s.clone().into());
        }
        if update.is_empty() {
            return Ok(());
        }
        self.write_fields(id, update)
    }

    /// Writes fields into the record. For `personal` the file is created on first change.
    fn write_fields(&self, id: &str, mut update: Map<String, Value>) -> Result<()> {
        let path = self.layout.profile_record(id);
        if id == PERSONAL && !fsutil::is_regular_file(&path) {
            let mut fresh = Self::personal_defaults();
            fresh.remove("created");
            for (k, v) in std::mem::take(&mut update) {
                fresh.insert(k, v);
            }
            update = fresh;
        }
        fsutil::update_json_object(&path, &update).map(|_| ())
    }

    pub fn set_state(&self, id: &str, state: &str) -> Result<()> {
        debug_assert!(STATES.contains(&state));
        let mut update = Map::new();
        update.insert("state".into(), state.into());
        self.write_fields(id, update)
    }

    /// Removes the profile base and record. The caller stops apps and removes menu entries.
    pub fn remove(&self, id: &str) -> Result<()> {
        if id == PERSONAL {
            return Err(Error::NotAllowed("The Personal profile cannot be deleted".into()));
        }
        self.get(id)?;
        fsutil::remove_all(&self.layout.profile_base(id))?;
        fsutil::remove_all(&self.layout.profile_record(id))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn layout(name: &str) -> Layout {
        let dir = std::env::temp_dir().join(format!("rainbow-android-profiles-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        Layout::new(dir)
    }

    #[test]
    fn create_list_update_remove() {
        let l = layout("crud");
        let p = Profiles::new(l.clone());
        assert_eq!(p.ids(), vec!["personal"]);
        let work = p.create("Work", "work", &CreateOptions::default()).unwrap();
        assert_eq!(work, "work");
        let games = p.create("Games", "custom", &CreateOptions::default()).unwrap();
        let rec = p.get(&work).unwrap();
        assert_eq!(rec["userId"], 10);
        assert_eq!(rec["securityProfile"], "strict");
        assert_eq!(p.get(&games).unwrap()["userId"], 11);
        assert_eq!(p.ids().len(), 3);
        assert!(l.profile_base(&work).join("storage").is_dir());
        p.update(&work, &Changes { name: Some("Office".into()), ..Default::default() }).unwrap();
        assert_eq!(p.get(&work).unwrap()["name"], "Office");
        p.remove(&work).unwrap();
        assert!(!p.exists(&work));
        // User ids are never reused.
        let again = p.create("Work", "work", &CreateOptions::default()).unwrap();
        assert_eq!(p.get(&again).unwrap()["userId"], 12);
        assert!(p.remove(PERSONAL).is_err());
        assert!(p.create("X", "personal", &CreateOptions::default()).is_err());
        fs::remove_dir_all(&l.base).unwrap();
    }

    #[test]
    fn personal_defaults_and_overrides() {
        let l = layout("personal");
        let p = Profiles::new(l.clone());
        assert_eq!(p.get(PERSONAL).unwrap()["name"], "Personal");
        p.update(PERSONAL, &Changes { color: Some("#123456".into()), ..Default::default() }).unwrap();
        let rec = p.get(PERSONAL).unwrap();
        assert_eq!(rec["color"], "#123456");
        assert_eq!(rec["userId"], 0);
        fs::remove_dir_all(&l.base).unwrap();
    }

    #[test]
    fn locked_profiles_refuse() {
        let l = layout("private");
        let p = Profiles::new(l.clone());
        let id = p.create("Private", "private", &CreateOptions::default()).unwrap();
        assert!(p.require_active(&id).is_ok());
        p.set_state(&id, "locked").unwrap();
        assert!(matches!(p.require_active(&id), Err(Error::Locked(_))));
        fs::remove_dir_all(&l.base).unwrap();
    }
}
