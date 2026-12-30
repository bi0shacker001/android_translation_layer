// SPDX-License-Identifier: GPL-3.0-only
//! Headless end-to-end test of the runtime service on a private session bus, with a stand-in
//! for ATL (tracker#1019 piece P2 proof): two profiles, the same app in both, list, export,
//! import, launch, disposable wipe, delete. Also checks the live interface against
//! `dbus/com.oniimediaworks.rainbow.Android1.xml`.

use std::collections::BTreeMap;
use std::fs;
use std::io::{BufRead, BufReader};
use std::os::unix::fs::{MetadataExt, PermissionsExt};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::time::{Duration, Instant};

const SERVICE: &str = env!("CARGO_BIN_EXE_rainbow-android-service");
const CTL: &str = env!("CARGO_BIN_EXE_rainbow-android-ctl");

struct Session {
    root: PathBuf,
    bus: Child,
    service: Option<Child>,
    address: String,
}

impl Drop for Session {
    fn drop(&mut self) {
        if let Some(s) = &mut self.service {
            let _ = s.kill();
            let _ = s.wait();
        }
        let _ = self.bus.kill();
        let _ = self.bus.wait();
        let _ = fs::remove_dir_all(&self.root);
    }
}

const FAKE_ATL: &str = r#"#!/bin/sh
# Stand-in for ATL: --inspect prints the "APK" (a JSON file), --help says it knows --profile,
# --install records its arguments, anything else is an app that runs until stopped.
case "$1" in
--help) echo "  --profile ID   Android profile"; exit 0 ;;
--inspect) cat "$2"; exit 0 ;;
--list) echo '[]'; exit 0 ;;
esac
echo "$*" >> "$FAKE_ATL_LOG"
case " $* " in *" --install "*) exit 0 ;; esac
exec sleep 120
"#;

impl Session {
    fn start(name: &str) -> Session {
        let root = std::env::temp_dir().join(format!("rainbow-android-it-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        for d in ["home", "data", "xdg", "bin", "apks"] {
            fs::create_dir_all(root.join(d)).unwrap();
        }
        let atl = root.join("bin/fake-atl");
        fs::write(&atl, FAKE_ATL).unwrap();
        fs::set_permissions(&atl, fs::Permissions::from_mode(0o755)).unwrap();
        let mut bus = Command::new("dbus-daemon")
            .args(["--session", "--nofork", "--nopidfile", "--print-address=1"])
            .stdout(Stdio::piped())
            .spawn()
            .expect("dbus-daemon is needed for this test");
        let mut line = String::new();
        BufReader::new(bus.stdout.take().unwrap()).read_line(&mut line).unwrap();
        let address = line.trim().to_string();
        let mut s = Session { root, bus, service: None, address };
        let service = s.command(SERVICE).spawn().unwrap();
        s.service = Some(service);
        let end = Instant::now() + Duration::from_secs(15);
        while !s.ctl(&["profiles"]).0 {
            assert!(Instant::now() < end, "the service did not come up");
            std::thread::sleep(Duration::from_millis(100));
        }
        s
    }

    fn command(&self, program: &str) -> Command {
        let mut c = Command::new(program);
        c.env_clear()
            .env("PATH", std::env::var_os("PATH").unwrap_or_default())
            .env("DBUS_SESSION_BUS_ADDRESS", &self.address)
            .env("HOME", self.root.join("home"))
            .env("XDG_DATA_HOME", self.root.join("xdg"))
            .env("ANDROID_APP_DATA_DIR", self.root.join("data"))
            .env("RAINBOW_ANDROID_ATL", self.root.join("bin/fake-atl"))
            .env("FAKE_ATL_LOG", self.root.join("atl.log"))
            .env("RAINBOW_ANDROID_TEST_ANY_CALLER", "1")
            .env("RAINBOW_ANDROID_NO_SCOPE", "1");
        c
    }

    /// Runs the CLI: (success, stdout, stderr).
    fn ctl(&self, args: &[&str]) -> (bool, String, String) {
        let out = self.command(CTL).args(args).output().unwrap();
        (
            out.status.success(),
            String::from_utf8_lossy(&out.stdout).trim().to_string(),
            String::from_utf8_lossy(&out.stderr).trim().to_string(),
        )
    }

    fn ok(&self, args: &[&str]) -> String {
        let (ok, out, err) = self.ctl(args);
        assert!(ok, "rainbow-android-ctl {args:?} failed: {err}");
        out
    }

    fn fails(&self, args: &[&str], expected: &str) {
        let (ok, _, err) = self.ctl(args);
        assert!(!ok, "rainbow-android-ctl {args:?} should have failed");
        assert!(err.contains(expected), "rainbow-android-ctl {args:?}: expected {expected}, got: {err}");
    }

    fn json(&self, args: &[&str]) -> serde_json::Value {
        serde_json::from_str(&self.ok(args)).unwrap()
    }

    fn apk(&self, name: &str, version: u32, signer: &str) -> String {
        let path = self.root.join("apks").join(name);
        let doc = serde_json::json!({
            "version": 1, "packageName": "org.example.probe", "label": "Probe",
            "versionName": format!("{version}.0"), "versionCode": version,
            "signers": [signer], "abis": [], "cannotRun": null
        });
        fs::write(&path, doc.to_string()).unwrap();
        path.to_string_lossy().into_owned()
    }

    fn data(&self) -> PathBuf {
        self.root.join("data")
    }
}

fn wait_until(what: &str, f: impl Fn() -> bool) {
    let end = Instant::now() + Duration::from_secs(10);
    while !f() {
        assert!(Instant::now() < end, "timed out waiting for {what}");
        std::thread::sleep(Duration::from_millis(100));
    }
}

fn profile_ids(s: &Session) -> Vec<String> {
    s.json(&["profiles"]).as_array().unwrap().iter().map(|p| p["id"].as_str().unwrap().to_string()).collect()
}

#[test]
fn profiles_packages_archives() {
    let s = Session::start("main");
    let data = s.data();
    let v1 = s.apk("probe-1.apk", 1, "aa");
    let v2 = s.apk("probe-2.apk", 2, "aa");
    let other = s.apk("probe-other.apk", 3, "bb");
    const PKG: &str = "org.example.probe";

    assert_eq!(profile_ids(&s), vec!["personal"]);
    assert_eq!(s.ok(&["profile-create", "Work", "work"]), "work");
    assert_eq!(s.ok(&["profile-create", "Games", "custom", "--color", "#ff0000"]), "games");
    s.fails(&["profile-create", "Bad", "personal"], "Invalid");
    assert_eq!(profile_ids(&s), vec!["personal", "work", "games"]);

    // The same APK in two profiles: stored once, data separate.
    let done = s.json(&["install", "personal", &v1]);
    assert_eq!(done["package"], PKG);
    assert_eq!(done["menuEntry"], true);
    s.ok(&["install", "work", &v1]);
    let store: Vec<_> = fs::read_dir(data.join("_apks_")).unwrap().flatten().collect();
    assert_eq!(store.len(), 1, "one copy in the store");
    let personal_apk = data.join("_installed_apks_").join(format!("{PKG}.apk"));
    let work_apk = data.join("profiles/work/_installed_apks_").join(format!("{PKG}.apk"));
    assert_eq!(fs::metadata(&personal_apk).unwrap().ino(), fs::metadata(&work_apk).unwrap().ino(), "hard links");
    let log = fs::read_to_string(s.root.join("atl.log")).unwrap();
    assert!(log.contains(&format!("--profile work --install --no-portal {}", work_apk.display())), "{log}");

    let list = s.json(&["packages", "work"]);
    assert_eq!(list[0]["packageName"], PKG);
    assert_eq!(list[0]["registered"], true);
    assert_eq!(list[0]["versionCode"], 1);

    // Updates, refusals.
    s.ok(&["install", "work", &v2]);
    let rec: serde_json::Value =
        serde_json::from_str(&fs::read_to_string(data.join(format!("profiles/work/_registry_/{PKG}.json"))).unwrap())
            .unwrap();
    assert_eq!(rec["versionCode"], 2);
    assert_eq!(rec["previousVersionCode"], 1);
    assert_eq!(rec["signers"], serde_json::json!(["aa"]));
    assert_eq!(fs::read_dir(data.join("_apks_")).unwrap().count(), 2, "v1 still used by personal");
    s.fails(&["install", "work", &other], "SignerMismatch");
    s.fails(&["install", "work", &v1], "Downgrade");
    s.fails(&["install", "nosuch", &v1], "NoSuchProfile");

    // The same app into a third profile.
    s.ok(&["install-existing", "games", "work", PKG]);
    assert!(data.join("profiles/games/_installed_apks_").join(format!("{PKG}.apk")).is_file());

    // App settings.
    let settings = s.root.join("settings.json");
    fs::write(&settings, r#"{"version":1,"device":{"type":"tv"},"frameCap":30}"#).unwrap();
    s.ok(&["set-settings", "work", PKG, settings.to_str().unwrap()]);
    assert_eq!(s.json(&["settings", "work", PKG])["frameCap"], 30);
    assert_eq!(s.json(&["settings", "games", PKG]), serde_json::json!({"version": 1}));
    fs::write(&settings, r#"{"version":1,"frameCap":"fast"}"#).unwrap();
    s.fails(&["set-settings", "work", PKG, settings.to_str().unwrap()], "Invalid");

    // Export and import keep data, packages and settings; the copy gets a new id.
    let note = data.join(format!("profiles/work/{PKG}_/files/note.txt"));
    fs::create_dir_all(note.parent().unwrap()).unwrap();
    fs::write(&note, "kept").unwrap();
    let archive = s.root.join("work.tar");
    s.ok(&["export", "work", archive.to_str().unwrap()]);
    let imported = s.json(&["import", archive.to_str().unwrap(), "Restored"]);
    assert_eq!(imported["profile"], "restored");
    let restored = data.join("profiles/restored");
    assert_eq!(fs::read_to_string(restored.join(format!("{PKG}_/files/note.txt"))).unwrap(), "kept");
    assert!(restored.join(format!("_installed_apks_/{PKG}.apk")).is_file());
    assert_eq!(s.json(&["settings", "restored", PKG])["frameCap"], 30);
    let profiles = s.json(&["profiles"]);
    let restored_rec = profiles.as_array().unwrap().iter().find(|p| p["id"] == "restored").unwrap();
    assert_eq!(restored_rec["kind"], "work");
    assert_eq!(restored_rec["appCount"], 1);
    assert!(restored_rec["userId"].as_u64().unwrap() >= 10);

    // Launch and stop; a paused profile refuses.
    s.ok(&["launch", "work", PKG]);
    let log = s.root.join("atl.log");
    wait_until("the app to start", || {
        fs::read_to_string(&log).unwrap_or_default().contains(&format!("--gapplication-app-id {PKG}.p_work"))
    });
    s.ok(&["stop", "work", PKG]);
    s.ok(&["pause", "work"]);
    s.fails(&["launch", "work", PKG], "Paused");
    s.fails(&["pause", "games"], "NotAllowed");
    s.ok(&["resume", "work"]);

    // A disposable profile is wiped when its last app ends.
    assert_eq!(s.ok(&["profile-create", "Throwaway", "disposable"]), "throwaway");
    s.ok(&["install-existing", "throwaway", "personal", PKG]);
    s.ok(&["launch", "throwaway", PKG]);
    wait_until("the disposable app to start", || {
        fs::read_to_string(&log).unwrap_or_default().contains(&format!("{PKG}.p_throwaway"))
    });
    s.ok(&["stop", "throwaway", PKG]);
    wait_until("the disposable profile to go", || !profile_ids(&s).contains(&"throwaway".to_string()));
    assert!(!data.join("profiles/throwaway").exists());

    // Uninstall with and without data.
    let games_data = data.join(format!("profiles/games/{PKG}_"));
    fs::create_dir_all(games_data.join("lib")).unwrap();
    fs::create_dir_all(games_data.join("files")).unwrap();
    s.ok(&["uninstall", "games", PKG, "--keep-data"]);
    assert!(games_data.join("files").is_dir() && !games_data.join("lib").exists());
    s.ok(&["uninstall", "work", PKG]);
    assert!(!data.join(format!("profiles/work/{PKG}_")).exists());
    assert!(!data.join(format!("profiles/work/_registry_/{PKG}.json")).exists());
    s.fails(&["uninstall", "work", PKG], "NoSuchPackage");

    // Delete profiles; the store keeps only what is still installed.
    s.ok(&["profile-delete", "restored"]);
    s.ok(&["profile-delete", "work"]);
    s.fails(&["profile-delete", "personal"], "NotAllowed");
    assert_eq!(profile_ids(&s), vec!["personal", "games"]);
    assert_eq!(fs::read_dir(data.join("_apks_")).unwrap().count(), 1);
}

/// What the native Android apps window relies on: bytes pinned to an inspection, the exact
/// same package in two profiles, storage and data actions only for an active profile, and a
/// destructive clear that waits for the app to stop.
#[test]
fn native_package_actions() {
    let s = Session::start("actions");
    let data = s.data();
    const PKG: &str = "org.example.probe";
    let v1 = s.apk("probe-1.apk", 1, "aa");
    let v2 = s.apk("probe-2.apk", 2, "aa");
    let other = s.apk("probe-other.apk", 3, "bb");
    s.ok(&["profile-create", "Work", "work"]);
    s.ok(&["profile-create", "Secret", "private"]);

    // Inspect names the bytes it read and the profile it read them for.
    let inspected = s.json(&["inspect", "work", &v2]);
    let sha = rainbow_android::store::sha256_of(Path::new(&v2)).unwrap();
    assert_eq!(inspected["apkSha256"], sha.as_str());
    assert_eq!(inspected["apkSize"], fs::metadata(&v2).unwrap().len());
    assert_eq!(inspected["profile"], "work");
    assert!(inspected.get("path").is_none());

    // An install pinned to other bytes is refused; the right ones go in.
    let wrong = rainbow_android::store::sha256_of(Path::new(&v1)).unwrap();
    s.fails(&["install", "work", &v2, "--expect-sha256", &wrong], "Invalid");
    assert!(!data.join("profiles/work/_installed_apks_").join(format!("{PKG}.apk")).exists());
    s.fails(&["install", "work", &v2, "--expect-sha256", "ABC"], "Invalid");
    s.ok(&["install", "work", &v2, "--expect-sha256", &sha]);
    // Unchanged enforcement: another signer and an older version are still refused.
    s.fails(
        &["install", "work", &other, "--expect-sha256", &rainbow_android::store::sha256_of(Path::new(&other)).unwrap()],
        "SignerMismatch",
    );
    s.fails(&["install", "work", &v1, "--expect-sha256", &wrong], "Downgrade");

    // The same package in a second profile keeps separate data, storage and clearing.
    s.ok(&["install", "personal", &v1]);
    let work_data = data.join(format!("profiles/work/{PKG}_"));
    let personal_data = data.join(format!("{PKG}_"));
    for (dir, bytes) in [(&work_data, 700usize), (&personal_data, 30usize)] {
        fs::create_dir_all(dir.join("files")).unwrap();
        fs::create_dir_all(dir.join("lib")).unwrap();
        fs::write(dir.join("files/save.bin"), vec![1u8; bytes]).unwrap();
        fs::write(dir.join("lib/libx.so"), b"lib").unwrap();
    }
    std::os::unix::fs::symlink(s.root.join("apks"), work_data.join("files/escape")).unwrap();
    let work = s.json(&["storage", "work", PKG]);
    let personal = s.json(&["storage", "personal", PKG]);
    assert_eq!(work["data"], 700, "a link is counted as nothing and never followed: {work}");
    assert_eq!(personal["data"], 30);
    assert_eq!(work["app"].as_u64().unwrap(), fs::metadata(&v2).unwrap().len() + 3);
    s.fails(&["storage", "work", "org.example.missing"], "NoSuchPackage");
    s.fails(&["storage", "nosuch", PKG], "NoSuchProfile");
    s.fails(&["storage", "work", "../x"], "Invalid");

    // Clearing data stops the running app first and touches only that profile's copy.
    s.ok(&["launch", "work", PKG]);
    let log = s.root.join("atl.log");
    wait_until("the app to start", || {
        fs::read_to_string(&log).unwrap_or_default().contains(&format!("--gapplication-app-id {PKG}.p_work"))
    });
    s.ok(&["clear-data", "work", PKG]);
    assert!(!work_data.join("files").exists());
    assert!(work_data.join("lib/libx.so").is_file(), "native libraries stay");
    assert!(s.root.join("apks").is_dir(), "the link was removed, not followed");
    assert!(personal_data.join("files/save.bin").is_file(), "the other profile's data is untouched");
    s.fails(&["clear-data", "work", "org.example.missing"], "NoSuchPackage");
    s.fails(&["clear-cache", "work", "org.example.missing"], "NoSuchPackage");
    s.fails(&["clear-data", "nosuch", PKG], "NoSuchProfile");
    s.ok(&["clear-cache", "work", PKG]);

    // Paused and locked profiles refuse every action on them and read nothing.
    s.ok(&["install", "secret", &v1]);
    fs::create_dir_all(data.join(format!("profiles/secret/{PKG}_/files"))).unwrap();
    fs::write(data.join(format!("profiles/secret/{PKG}_/files/keep")), "x").unwrap();
    s.ok(&["pause", "work"]);
    s.ok(&["lock", "secret"]);
    for (profile, error) in [("work", "Paused"), ("secret", "Locked")] {
        s.fails(&["inspect", profile, &v1], error);
        s.fails(&["install", profile, &v2], error);
        s.fails(&["storage", profile, PKG], error);
        s.fails(&["clear-data", profile, PKG], error);
        s.fails(&["clear-cache", profile, PKG], error);
        s.fails(&["uninstall", profile, PKG], error);
        s.fails(&["launch", profile, PKG], error);
    }
    assert!(data.join(format!("profiles/secret/{PKG}_/files/keep")).is_file());
    assert!(data.join(format!("profiles/work/_installed_apks_/{PKG}.apk")).is_file());
    s.ok(&["resume", "work"]);
    s.ok(&["uninstall", "work", PKG]);
    assert!(personal_data.join("files/save.bin").is_file());
    s.ok(&["storage", "personal", PKG]);
}

/// Methods and signals with their argument types, from introspection XML of one interface.
fn members(xml: &str, interface: &str) -> BTreeMap<String, Vec<String>> {
    let start = xml.find(&format!("<interface name=\"{interface}\"")).expect("interface present");
    let body = &xml[start..start + xml[start..].find("</interface>").unwrap()];
    let mut out = BTreeMap::new();
    for kind in ["method", "signal"] {
        for chunk in body.split(&format!("<{kind} name=\"")).skip(1) {
            let name = chunk.split('"').next().unwrap();
            let end = chunk.find(&format!("</{kind}>")).unwrap_or(0);
            let block = if chunk[..chunk.find('>').unwrap()].ends_with('/') { "" } else { &chunk[..end] };
            let types = block
                .split("<arg ")
                .skip(1)
                .map(|a| {
                    let ty = a.split("type=\"").nth(1).unwrap().split('"').next().unwrap();
                    let dir = a.split("direction=\"").nth(1).map(|d| d.split('"').next().unwrap()).unwrap_or("in");
                    format!("{dir}:{ty}")
                })
                .collect();
            out.insert(format!("{kind} {name}"), types);
        }
    }
    out
}

#[test]
fn interface_matches_spec() {
    let s = Session::start("spec");
    let conn = zbus::blocking::connection::Builder::address(s.address.as_str()).unwrap().build().unwrap();
    let reply = conn
        .call_method(
            Some(rainbow_android::BUS_NAME),
            rainbow_android::OBJECT_PATH,
            Some("org.freedesktop.DBus.Introspectable"),
            "Introspect",
            &(),
        )
        .unwrap();
    let live: String = reply.body().deserialize().unwrap();
    let spec_path = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../dbus/com.oniimediaworks.rainbow.Android1.xml");
    let spec = fs::read_to_string(spec_path).unwrap();
    let iface = rainbow_android::INTERFACE;
    let (want, got) = (members(&spec, iface), members(&live, iface));
    assert_eq!(want, got, "live interface differs from the checked-in spec");
    assert!(live.contains("<property name=\"Version\" type=\"u\" access=\"read\""), "{live}");

    // Request from a process the service did not start is refused, never an error.
    let reply = conn
        .call_method(
            Some(rainbow_android::BUS_NAME),
            rainbow_android::OBJECT_PATH,
            Some(iface),
            "Request",
            &(
                "atl.intent.view",
                std::collections::HashMap::from([("host", zbus::zvariant::Value::from(true))]),
                std::collections::HashMap::<&str, zbus::zvariant::Value>::new(),
            ),
        )
        .unwrap();
    let (decision, _): (String, std::collections::HashMap<String, zbus::zvariant::OwnedValue>) =
        reply.body().deserialize().unwrap();
    assert_eq!(decision, "deny");
}
