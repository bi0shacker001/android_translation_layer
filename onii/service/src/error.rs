// SPDX-License-Identifier: GPL-3.0-only
//! The service's D-Bus errors (`doc/RuntimeService.md`, "Errors").

use zbus::DBusError;

#[derive(DBusError, Debug)]
#[zbus(prefix = "com.oniimediaworks.rainbow.Android1.Error")]
pub enum Error {
    /// Anything that is not one of the named errors (for example a file that cannot be
    /// written) is reported as `org.freedesktop.DBus.Error.Failed`.
    #[zbus(error)]
    ZBus(zbus::Error),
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
        Error::ZBus(zbus::Error::Failure(message.into()))
    }

    /// The short error name used in `OperationProgress` details (`error`).
    pub fn name(&self) -> &'static str {
        match self {
            Error::ZBus(_) => "Failed",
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

    /// The plain sentence for people.
    pub fn message(&self) -> String {
        match self {
            Error::ZBus(zbus::Error::Failure(m)) => m.clone(),
            Error::ZBus(e) => e.to_string(),
            Error::NoSuchProfile(m)
            | Error::NoSuchPackage(m)
            | Error::Locked(m)
            | Error::Paused(m)
            | Error::NotAllowed(m)
            | Error::SignerMismatch(m)
            | Error::Downgrade(m)
            | Error::CannotRun(m)
            | Error::Busy(m)
            | Error::Invalid(m) => m.clone(),
        }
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
