// SPDX-License-Identifier: GPL-3.0-only
//! The ATL runtime service: Android profiles, the package registry, the shared APK store
//! and app launching, on the session bus as `com.oniimediaworks.rainbow.Android1`.
//! Specification: `doc/RuntimeService.md`, `doc/Profiles.md`, `doc/PackageState.md`.

pub mod appinstall;
pub mod archive;
pub mod atl;
pub mod caller;
pub mod dbus;
pub mod error;
pub mod fsutil;
pub mod launch;
pub mod ops;
pub mod packages;
pub mod paths;
pub mod profiles;
pub mod settings;
pub mod splits;
pub mod store;
pub mod timefmt;

// Seams for the later pieces of tracker#1019. Each piece fills its own directory.
/// P13: intent broker.
pub mod intents;
/// P3: cross-profile rules.
pub mod policy;
/// P18: encrypted private profiles.
pub mod private;
/// P3: the question dialog for `ask` rules.
pub mod prompt;
/// P4: per-profile sandbox.
pub mod sandbox;
/// P17: systemd scopes, resource limits and Eco mode.
pub mod scopes;

/// D-Bus well-known name, object path and interface.
pub const BUS_NAME: &str = "com.oniimediaworks.rainbow.Android1";
pub const OBJECT_PATH: &str = "/com/oniimediaworks/rainbow/Android1";
pub const INTERFACE: &str = "com.oniimediaworks.rainbow.Android1";
/// Interface version (`Version` property).
pub const VERSION: u32 = 1;
