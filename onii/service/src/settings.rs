// SPDX-License-Identifier: GPL-3.0-only
//! `_registry_/<package>.settings.json`, version 1 (`doc/PackageState.md`).

use crate::error::{Error, Result};
use serde_json::{Map, Value};

fn bad(msg: &str) -> Error {
    Error::Invalid(format!("App settings: {msg}"))
}

fn is_uint(v: &Value, max: u64) -> bool {
    v.as_u64().is_some_and(|n| n <= max)
}

fn short_text(v: &Value) -> bool {
    v.as_str().is_some_and(|s| !s.is_empty() && s.chars().count() <= 64 && !s.chars().any(char::is_control))
}

/// Checks a settings document. Every key is optional; unknown keys are kept as they are.
pub fn validate(doc: &Value) -> Result<()> {
    let map = doc.as_object().ok_or_else(|| bad("not a JSON object"))?;
    if map.get("version").and_then(Value::as_u64) != Some(1) {
        return Err(bad("\"version\" must be 1"));
    }
    for (key, v) in map {
        let ok = match key.as_str() {
            "version" => true,
            "device" => validate_device(v)?,
            "reportWifi" | "mouseAsTouch" | "fpsCounter" | "eco" | "su" => v.is_boolean(),
            "density" => is_uint(v, 2000) && v.as_u64() != Some(0),
            "frameCap" => is_uint(v, 1000),
            "resolution" => validate_resolution(v)?,
            _ => true,
        };
        if !ok {
            return Err(bad(&format!("\"{key}\" has the wrong type or range")));
        }
    }
    Ok(())
}

fn validate_device(v: &Value) -> Result<bool> {
    let Some(d) = v.as_object() else { return Ok(false) };
    if let Some(t) = d.get("type") {
        if !matches!(t.as_str(), Some("phone" | "tablet" | "tv" | "watch" | "car")) {
            return Err(bad("\"device.type\" must be phone, tablet, tv, watch or car"));
        }
    }
    for k in ["model", "manufacturer"] {
        if d.get(k).is_some_and(|x| !short_text(x)) {
            return Err(bad(&format!("\"device.{k}\" must be 1 to 64 characters")));
        }
    }
    Ok(true)
}

fn validate_resolution(v: &Value) -> Result<bool> {
    let Some(r) = v.as_object() else { return Ok(false) };
    for k in ["width", "height"] {
        if !r.get(k).is_some_and(|x| is_uint(x, 16384) && x.as_u64() != Some(0)) {
            return Err(bad(&format!("\"resolution.{k}\" must be 1 to 16384")));
        }
    }
    if r.get("scale").is_some_and(|s| !matches!(s.as_str(), Some("fit" | "fill"))) {
        return Err(bad("\"resolution.scale\" must be fit or fill"));
    }
    Ok(true)
}

/// The settings of an app with none saved.
pub fn empty() -> Map<String, Value> {
    let mut m = Map::new();
    m.insert("version".into(), 1.into());
    m
}

#[cfg(test)]
mod tests {
    use super::validate;
    use serde_json::json;

    #[test]
    fn accepts_spec_example() {
        let doc = json!({
            "version": 1,
            "device": { "type": "tablet", "model": "Pixel Tablet", "manufacturer": "Google" },
            "reportWifi": true, "mouseAsTouch": false, "density": 320,
            "resolution": { "width": 1920, "height": 1080, "scale": "fit" },
            "frameCap": 60, "fpsCounter": false, "eco": false, "su": false,
            "futureKey": { "anything": 1 }
        });
        validate(&doc).unwrap();
    }

    #[test]
    fn rejects_bad_values() {
        assert!(validate(&json!({"version": 2})).is_err());
        assert!(validate(&json!({"version": 1, "su": "yes"})).is_err());
        assert!(validate(&json!({"version": 1, "device": {"type": "fridge"}})).is_err());
        assert!(validate(&json!({"version": 1, "resolution": {"width": 0, "height": 10}})).is_err());
        assert!(validate(&json!({"version": 1, "density": 0})).is_err());
        assert!(validate(&json!([])).is_err());
    }
}
