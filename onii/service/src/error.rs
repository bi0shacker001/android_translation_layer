// SPDX-License-Identifier: GPL-3.0-only
//! The service's D-Bus errors (`doc/RuntimeService.md`, "Errors").

use zbus::message::{Header, Message};
use zbus::names::ErrorName;

#[derive(Debug)]
pub enum Error {
    /// Anything that is not one of the named errors (a file that cannot be written, ATL that
    /// cannot be started) is `org.freedesktop.DBus.Error.Failed`.
    Failed(String),
    NoSuchProfile(String),
    NoSuchPackage(String),
    Locked(String),
    Paused(String),
    NotAllowed(String),
    SignerMismatch(String),
    Downgrade(String),
    CannotRun(String),
    Busy(String),
    Invalid(String),
}

impl Error {
    pub fn failed(message: impl Into<String>) -> Self {
        Error::Failed(message.into())
    }

    /// The short error name used in `OperationProgress` details (`error`).
    pub fn name(&self) -> &'static str {
        match self {
            Error::Failed(_) => "Failed",
            Error::NoSuchProfile(_) => "NoSuchProfile",
            Error::NoSuchPackage(_) => "NoSuchPackage",
            Error::Locked(_) => "Locked",
            Error::Paused(_) => "Paused",
            Error::NotAllowed(_) => "NotAllowed",
            Error::SignerMismatch(_) => "SignerMismatch",
            Error::Downgrade(_) => "Downgrade",
            Error::CannotRun(_) => "CannotRun",
            Error::Busy(_) => "Busy",
            Error::Invalid(_) => "Invalid",
        }
    }

    /// The full D-Bus error name.
    pub fn dbus_name(&self) -> &'static str {
        match self {
            Error::Failed(_) => "org.freedesktop.DBus.Error.Failed",
            Error::NoSuchProfile(_) => "com.oniimediaworks.rainbow.Android1.Error.NoSuchProfile",
            Error::NoSuchPackage(_) => "com.oniimediaworks.rainbow.Android1.Error.NoSuchPackage",
            Error::Locked(_) => "com.oniimediaworks.rainbow.Android1.Error.Locked",
            Error::Paused(_) => "com.oniimediaworks.rainbow.Android1.Error.Paused",
            Error::NotAllowed(_) => "com.oniimediaworks.rainbow.Android1.Error.NotAllowed",
            Error::SignerMismatch(_) => "com.oniimediaworks.rainbow.Android1.Error.SignerMismatch",
            Error::Downgrade(_) => "com.oniimediaworks.rainbow.Android1.Error.Downgrade",
            Error::CannotRun(_) => "com.oniimediaworks.rainbow.Android1.Error.CannotRun",
            Error::Busy(_) => "com.oniimediaworks.rainbow.Android1.Error.Busy",
            Error::Invalid(_) => "com.oniimediaworks.rainbow.Android1.Error.Invalid",
        }
    }

    /// The plain sentence for people.
    pub fn message(&self) -> &str {
        match self {
            Error::Failed(m)
            | Error::NoSuchProfile(m)
            | Error::NoSuchPackage(m)
            | Error::Locked(m)
            | Error::Paused(m)
            | Error::NotAllowed(m)
            | Error::SignerMismatch(m)
            | Error::Downgrade(m)
            | Error::CannotRun(m)
            | Error::Busy(m)
            | Error::Invalid(m) => m,
        }
    }
}

impl zbus::DBusError for Error {
    fn create_reply(&self, call: &Header<'_>) -> zbus::Result<Message> {
        Message::error(call, self.dbus_name())?.build(&(self.message(),))
    }

    fn name(&self) -> ErrorName<'_> {
        ErrorName::from_static_str_unchecked(self.dbus_name())
    }

    fn description(&self) -> Option<&str> {
        Some(self.message())
    }
}

impl std::fmt::Display for Error {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}: {}", self.dbus_name(), self.message())
    }
}

impl std::error::Error for Error {}

impl From<zbus::Error> for Error {
    fn from(e: zbus::Error) -> Self {
        Error::Failed(e.to_string())
    }
}

impl From<zbus::fdo::Error> for Error {
    fn from(e: zbus::fdo::Error) -> Self {
        Error::Failed(e.to_string())
    }
}

impl From<std::io::Error> for Error {
    fn from(e: std::io::Error) -> Self {
        Error::failed(e.to_string())
    }
}

impl From<serde_json::Error> for Error {
    fn from(e: serde_json::Error) -> Self {
        Error::failed(format!("JSON: {e}"))
    }
}

pub type Result<T> = std::result::Result<T, Error>;

#[cfg(test)]
mod tests {
    use super::Error;

    #[test]
    fn names_are_valid_dbus_error_names() {
        let all = [
            Error::Failed(String::new()),
            Error::NoSuchProfile(String::new()),
            Error::NoSuchPackage(String::new()),
            Error::Locked(String::new()),
            Error::Paused(String::new()),
            Error::NotAllowed(String::new()),
            Error::SignerMismatch(String::new()),
            Error::Downgrade(String::new()),
            Error::CannotRun(String::new()),
            Error::Busy(String::new()),
            Error::Invalid(String::new()),
        ];
        for e in all {
            zbus::names::ErrorName::try_from(e.dbus_name()).unwrap();
            assert!(e.dbus_name().ends_with(e.name()));
        }
    }
}
