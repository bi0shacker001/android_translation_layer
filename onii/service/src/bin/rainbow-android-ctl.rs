// SPDX-License-Identifier: GPL-3.0-only
//! `rainbow-android-ctl`: the ATL runtime service from a terminal or a script.
//! Prints the service's JSON answers; long operations wait for their end.

use rainbow_android::{BUS_NAME, INTERFACE, OBJECT_PATH};
use std::collections::HashMap;
use std::fs::File;
use std::process::ExitCode;
use zbus::blocking::{Connection, Proxy};
use zbus::zvariant::{Fd, OwnedValue, Value};

const USAGE: &str = "\
Usage: rainbow-android-ctl COMMAND [ARGS]

Profiles:
  profiles
  profile-create NAME KIND [--id ID] [--color #RRGGBB] [--security NAME]
  profile-update ID [--name NAME] [--color #RRGGBB] [--security NAME]
  profile-delete ID
  pause ID | resume ID | lock ID | unlock ID
  export ID FILE.tar
  import FILE.tar [NAME]
Packages (PROFILE is a profile id, personal for the default one):
  packages PROFILE
  inspect PROFILE FILE.apk
  install PROFILE FILE.apk [--source SOURCE] [--expect-sha256 HEX]
  storage PROFILE PACKAGE
  install-existing PROFILE FROM_PROFILE PACKAGE
  uninstall PROFILE PACKAGE [--keep-data]
  launch PROFILE PACKAGE [URI]
  stop PROFILE PACKAGE
  clear-data PROFILE PACKAGE | clear-cache PROFILE PACKAGE
  settings PROFILE PACKAGE
  set-settings PROFILE PACKAGE FILE.json

install confirms the install itself: running it is the confirmation.";

type Dict = HashMap<String, OwnedValue>;

fn ov<'a>(v: impl Into<Value<'a>>) -> OwnedValue {
    v.into().try_to_owned().expect("plain values always convert")
}

/// `--flag VALUE` pairs from the end of the arguments.
fn flags(args: &[String], allowed: &[&str]) -> Result<(Vec<String>, HashMap<String, String>), String> {
    let mut plain = Vec::new();
    let mut found = HashMap::new();
    let mut it = args.iter();
    while let Some(a) = it.next() {
        if let Some(name) = a.strip_prefix("--") {
            if name == "keep-data" {
                found.insert(name.to_string(), String::new());
                continue;
            }
            if !allowed.contains(&name) {
                return Err(format!("unknown option --{name}"));
            }
            let v = it.next().ok_or(format!("--{name} needs a value"))?;
            found.insert(name.to_string(), v.clone());
        } else {
            plain.push(a.clone());
        }
    }
    Ok((plain, found))
}

struct Ctl {
    conn: Connection,
    proxy: Proxy<'static>,
}

impl Ctl {
    fn new() -> zbus::Result<Self> {
        let conn = Connection::session()?;
        let proxy = Proxy::new(&conn, BUS_NAME, OBJECT_PATH, INTERFACE)?;
        Ok(Ctl { conn, proxy })
    }

    fn call<B>(&self, method: &str, body: &B) -> zbus::Result<zbus::Message>
    where
        B: serde::Serialize + zbus::zvariant::DynamicType,
    {
        self.proxy.call_method(method, body)
    }

    fn print_json(
        &self,
        method: &str,
        body: &(impl serde::Serialize + zbus::zvariant::DynamicType),
    ) -> zbus::Result<()> {
        let reply = self.call(method, body)?;
        let text: String = reply.body().deserialize()?;
        println!("{text}");
        Ok(())
    }

    /// Calls a method that returns an operation id and waits for the operation to end.
    fn operation<B>(&self, method: &str, body: &B) -> Result<Dict, String>
    where
        B: serde::Serialize + zbus::zvariant::DynamicType,
    {
        // Subscribe first, so a quick operation's end is not missed.
        let signals = self.proxy.receive_signal("OperationProgress").map_err(|e| e.to_string())?;
        let reply = self.call(method, body).map_err(|e| e.to_string())?;
        let id: String = reply.body().deserialize().map_err(|e| e.to_string())?;
        for msg in signals {
            let (op, state, _fraction, details): (String, String, f64, Dict) =
                msg.body().deserialize().map_err(|e| e.to_string())?;
            if op != id {
                continue;
            }
            match state.as_str() {
                "done" => return Ok(details),
                "failed" => {
                    let get = |k: &str| details.get(k).and_then(|v| <&str>::try_from(v).ok()).unwrap_or("").to_string();
                    return Err(format!("{}: {}", get("error"), get("message")));
                }
                "cancelled" => return Err("cancelled".into()),
                _ => {}
            }
        }
        let _ = &self.conn;
        Err("the service went away".into())
    }
}

fn details_json(details: &Dict) -> String {
    let mut map = serde_json::Map::new();
    let mut keys: Vec<_> = details.keys().collect();
    keys.sort();
    for k in keys {
        let v = &details[k];
        let j = if let Ok(s) = <&str>::try_from(v) {
            serde_json::Value::from(s)
        } else if let Ok(b) = bool::try_from(v) {
            serde_json::Value::from(b)
        } else {
            serde_json::Value::Null
        };
        map.insert(k.clone(), j);
    }
    serde_json::Value::Object(map).to_string()
}

fn open(path: &str) -> Result<File, String> {
    File::open(path).map_err(|e| format!("{path}: {e}"))
}

fn run(args: &[String]) -> Result<(), String> {
    let cmd = args.first().map(String::as_str).ok_or_else(|| USAGE.to_string())?;
    let (pos, opt) = flags(&args[1..], &["id", "color", "security", "name", "source", "expect-sha256"])?;
    let arg = |i: usize| pos.get(i).cloned().ok_or_else(|| USAGE.to_string());
    let ctl = Ctl::new().map_err(|e| e.to_string())?;
    let e = |err: zbus::Error| err.to_string();
    match cmd {
        "profiles" => ctl.print_json("ListProfiles", &()).map_err(e)?,
        "profile-create" => {
            let mut o = Dict::new();
            for (flag, key) in [("id", "id"), ("color", "color"), ("security", "securityProfile")] {
                if let Some(v) = opt.get(flag) {
                    o.insert(key.into(), ov(v.as_str()));
                }
            }
            let reply = ctl.call("CreateProfile", &(arg(0)?, arg(1)?, o)).map_err(e)?;
            let id: String = reply.body().deserialize().map_err(e)?;
            println!("{id}");
        }
        "profile-update" => {
            let mut o = Dict::new();
            for (flag, key) in [("name", "name"), ("color", "color"), ("security", "securityProfile")] {
                if let Some(v) = opt.get(flag) {
                    o.insert(key.into(), ov(v.as_str()));
                }
            }
            ctl.call("UpdateProfile", &(arg(0)?, o)).map_err(e)?;
        }
        "profile-delete" => drop(ctl.call("DeleteProfile", &(arg(0)?,)).map_err(e)?),
        "pause" => drop(ctl.call("SetPaused", &(arg(0)?, true)).map_err(e)?),
        "resume" => drop(ctl.call("SetPaused", &(arg(0)?, false)).map_err(e)?),
        "lock" => drop(ctl.call("Lock", &(arg(0)?,)).map_err(e)?),
        "unlock" => drop(ctl.call("Unlock", &(arg(0)?,)).map_err(e)?),
        "export" => {
            let file = File::create(arg(1)?).map_err(|err| err.to_string())?;
            ctl.operation("ExportProfile", &(arg(0)?, Fd::from(&file)))?;
        }
        "import" => {
            let file = open(&arg(0)?)?;
            let d = ctl.operation("ImportProfile", &(Fd::from(&file), pos.get(1).cloned().unwrap_or_default()))?;
            println!("{}", details_json(&d));
        }
        "packages" => ctl.print_json("ListPackages", &(arg(0)?,)).map_err(e)?,
        "inspect" => {
            let file = open(&arg(1)?)?;
            ctl.print_json("Inspect", &(arg(0)?, Fd::from(&file))).map_err(e)?;
        }
        "install" => {
            let file = open(&arg(1)?)?;
            let mut o = Dict::new();
            o.insert("source".into(), ov(opt.get("source").map(String::as_str).unwrap_or("file")));
            o.insert("confirmed".into(), ov(true));
            if let Some(sha) = opt.get("expect-sha256") {
                o.insert("expectedSha256".into(), ov(sha.as_str()));
            }
            let d = ctl.operation("Install", &(arg(0)?, Fd::from(&file), o))?;
            println!("{}", details_json(&d));
        }
        "storage" => ctl.print_json("GetStorage", &(arg(0)?, arg(1)?)).map_err(e)?,
        "install-existing" => {
            let d = ctl.operation("InstallExisting", &(arg(0)?, arg(1)?, arg(2)?))?;
            println!("{}", details_json(&d));
        }
        "uninstall" => drop(ctl.call("Uninstall", &(arg(0)?, arg(1)?, opt.contains_key("keep-data"))).map_err(e)?),
        "launch" => {
            let intent = match pos.get(2) {
                Some(uri) => serde_json::json!({ "data": uri }).to_string(),
                None => String::new(),
            };
            ctl.call("Launch", &(arg(0)?, arg(1)?, intent)).map_err(e)?;
        }
        "stop" => drop(ctl.call("Stop", &(arg(0)?, arg(1)?)).map_err(e)?),
        "clear-data" => drop(ctl.call("ClearData", &(arg(0)?, arg(1)?)).map_err(e)?),
        "clear-cache" => drop(ctl.call("ClearCache", &(arg(0)?, arg(1)?)).map_err(e)?),
        "settings" => ctl.print_json("GetAppSettings", &(arg(0)?, arg(1)?)).map_err(e)?,
        "set-settings" => {
            let text = std::fs::read_to_string(arg(2)?).map_err(|err| err.to_string())?;
            ctl.call("SetAppSettings", &(arg(0)?, arg(1)?, text)).map_err(e)?;
        }
        "-h" | "--help" | "help" => println!("{USAGE}"),
        _ => return Err(USAGE.to_string()),
    }
    Ok(())
}

fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    match run(&args) {
        Ok(()) => ExitCode::SUCCESS,
        Err(msg) => {
            eprintln!("{msg}");
            ExitCode::FAILURE
        }
    }
}
