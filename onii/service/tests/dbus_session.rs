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
--unpack-bundle) mkdir "$3/apk" && echo base > "$3/apk/base.apk" && echo en > "$3/apk/config.en.apk"; exit 0 ;;
esac
echo "$*" >> "$FAKE_ATL_LOG"
case " $* " in *" --install "*) exit 0 ;; esac
exec sleep 120
"#;

/// Stand-in for `rainbow-android-apps --confirm-install`: logs what the service wrote to its
/// standard input, then answers as `confirm-mode` says. (The real dialog is tested in
/// onii/android-apps/tests/confirm_test.cpp.) `tamper` swaps the file the service holds for the
/// approved one, as an attacker with the person's own account could, before answering "allow".
const FAKE_CONFIRM: &str = r#"#!/bin/sh
test "$#" = 1 && test "$1" = --confirm-install || exit 5
cat >> "$FAKE_CONFIRM_LOG"; echo >> "$FAKE_CONFIRM_LOG"
case "$(cat "$FAKE_CONFIRM_MODE")" in
allow) echo allow ;;
cancel) echo cancelled; exit 10 ;;
nodisplay) echo "no display" >&2; exit 12 ;;
tamper) for f in "$ANDROID_APP_DATA_DIR"/_apks_/.incoming*; do echo '{"tampered":true}' > "$f"; done; echo allow ;;
*) exit 1 ;;
esac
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
        let confirm = root.join("bin/fake-confirm");
        fs::write(&confirm, FAKE_CONFIRM).unwrap();
        fs::set_permissions(&confirm, fs::Permissions::from_mode(0o755)).unwrap();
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
            // Who the calling app is, and the stand-in for the native install question.
            .env("RAINBOW_ANDROID_TEST_CALLER_FILE", self.root.join("caller.txt"))
            .env("RAINBOW_ANDROID_CONFIRM_HELPER", self.root.join("bin/fake-confirm"))
            .env("FAKE_CONFIRM_MODE", self.root.join("confirm-mode"))
            .env("FAKE_CONFIRM_LOG", self.root.join("confirm.log"))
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

/// Local bundle files (`.xapk`, `.apkm`, `.apks`) through the profile-aware service: the
/// manager is told what Install will do, OBB and mixed-version sets are refused up front and
/// again at install, signer and version checks still hold, and the set is replaced as a whole.
#[test]
fn native_bundle_install() {
    let s = Session::start("bundle");
    const PKG: &str = "org.example.probe";
    s.ok(&["profile-create", "Work", "work"]);
    let bundle = |name: &str, version: u32, signer: &str, obb: &[&str], same: bool| -> String {
        let path = s.root.join("apks").join(name);
        let doc = serde_json::json!({
            "version": 1, "packageName": PKG, "label": "Probe",
            "versionName": format!("{version}.0"), "versionCode": version,
            "signers": [signer], "abis": [], "cannotRun": null, "verdict": "install",
            "bundle": {"kind": "xapk", "base": "base.apk", "splits": ["config.en.apk"], "dropped": [],
                       "obb": obb, "consistentVersions": same}
        });
        fs::write(&path, doc.to_string()).unwrap();
        path.to_string_lossy().into_owned()
    };
    let sha = |p: &str| rainbow_android::store::sha256_of(Path::new(p)).unwrap();
    let installed = s.data().join("profiles/work/_installed_apks_");

    // A supported set is described, pinned to its bytes, and still installable.
    let v1 = bundle("probe-1.xapk", 1, "aa", &[], true);
    let inspected = s.json(&["inspect", "work", &v1]);
    assert_eq!(inspected["verdict"], "install");
    assert_eq!(inspected["apkSha256"], sha(&v1).as_str());
    assert!(inspected.get("refusal").is_none());

    // OBB files and splits of other versions are reported unsupported and refused to install.
    let obb = bundle("probe-obb.apkm", 2, "aa", &["main.1.org.example.probe.obb"], true);
    let mixed = bundle("probe-mixed.apks", 2, "aa", &[], false);
    for (file, reason) in [(&obb, "OBB"), (&mixed, "same version")] {
        let info = s.json(&["inspect", "work", file]);
        assert_eq!(info["verdict"], "unsupported", "{info}");
        assert!(info["refusal"].as_str().unwrap().contains(reason), "{info}");
        s.fails(&["install", "work", file, "--expect-sha256", &sha(file)], reason);
    }
    assert!(!installed.join(format!("{PKG}.apk")).exists(), "a refused set installs nothing");

    // Install only the bytes that were inspected.
    s.fails(&["install", "work", &v1, "--expect-sha256", &sha(&obb)], "Invalid");
    s.ok(&["install", "work", &v1, "--expect-sha256", &sha(&v1)]);
    assert!(installed.join(format!("{PKG}.apk")).is_file());
    assert!(installed.join(format!("{PKG}.splits/config.en.apk")).is_file());
    let record: serde_json::Value = serde_json::from_str(
        &fs::read_to_string(s.data().join(format!("profiles/work/_registry_/{PKG}.json"))).unwrap(),
    )
    .unwrap();
    assert_eq!(record["bundleSha256"], sha(&v1).as_str());
    assert_eq!(record["apkSha256"], sha(&installed.join(format!("{PKG}.apk")).to_string_lossy()).as_str());

    // Signer and downgrade checks apply to a bundle exactly as to an APK, and change nothing.
    let other = bundle("probe-other.xapk", 3, "bb", &[], true);
    s.fails(&["install", "work", &other, "--expect-sha256", &sha(&other)], "SignerMismatch");
    let before = fs::read(installed.join(format!("{PKG}.splits/config.en.apk"))).unwrap();
    let plain = s.apk("probe-plain.apk", 5, "aa");
    s.ok(&["install", "work", &plain]);
    assert!(!installed.join(format!("{PKG}.splits")).exists(), "a single APK replaces the whole set");
    assert_eq!(before, b"en\n");
    let old = bundle("probe-old.xapk", 4, "aa", &[], true);
    s.fails(&["install", "work", &old, "--expect-sha256", &sha(&old)], "Downgrade");
    assert!(!installed.join(format!("{PKG}.splits")).exists());
}

// ---- atl.install: an installed app asks to install one APK in its own profile ----

type Reply = (String, std::collections::HashMap<String, zbus::zvariant::OwnedValue>);

impl Session {
    /// An APK stand-in (the fake ATL prints the file), with what ATL's `--inspect` would say.
    #[allow(clippy::too_many_arguments)]
    fn store_apk(
        &self,
        name: &str,
        package: &str,
        version: u32,
        signer: &str,
        verdict: &str,
        perms: &[&str],
    ) -> PathBuf {
        let path = self.root.join("apks").join(name);
        let mut doc = serde_json::json!({
            "version": 1, "packageName": package, "label": package.rsplit('.').next().unwrap(),
            "versionName": format!("{version}.0"), "versionCode": version,
            "signers": [signer], "abis": [], "cannotRun": null, "permissions": perms,
            "verdict": verdict
        });
        if verdict == "update" {
            doc["installed"] = serde_json::json!({"versionName": "1.0", "versionCode": 1, "signers": [signer]});
        }
        fs::write(&path, doc.to_string()).unwrap();
        path
    }

    fn caller(&self, who: Option<&str>) {
        let file = self.root.join("caller.txt");
        match who {
            Some(w) => fs::write(file, w).unwrap(),
            None => {
                let _ = fs::remove_file(file);
            }
        }
    }

    fn confirm_mode(&self, mode: &str) {
        fs::write(self.root.join("confirm-mode"), mode).unwrap();
    }

    fn questions(&self) -> usize {
        fs::read_to_string(self.root.join("confirm.log"))
            .map(|t| t.lines().filter(|l| !l.is_empty()).count())
            .unwrap_or(0)
    }

    fn can_request_installs(&self) -> bool {
        let conn = zbus::blocking::connection::Builder::address(self.address.as_str()).unwrap().build().unwrap();
        let reply = conn
            .call_method(
                Some(rainbow_android::BUS_NAME),
                rainbow_android::OBJECT_PATH,
                Some(rainbow_android::INTERFACE),
                "CanRequestInstalls",
                &(),
            )
            .unwrap();
        reply.body().deserialize().unwrap()
    }

    /// `Request("atl.install", ...)` as the bus sees it, with the APK as a file descriptor.
    fn request(&self, service: &str, target_profile: &str, apk: &Path, package: Option<&str>) -> Reply {
        use std::collections::HashMap;
        use zbus::zvariant::{Dict, Fd, Value};
        let conn = zbus::blocking::connection::Builder::address(self.address.as_str()).unwrap().build().unwrap();
        let file = fs::File::open(apk).unwrap();
        let mut payload: HashMap<&str, Value> = HashMap::from([("apk", Value::from(Fd::from(&file)))]);
        if let Some(p) = package {
            payload.insert("install_options", Value::from(Dict::from(HashMap::from([("package", Value::from(p))]))));
        }
        let reply = conn
            .call_method(
                Some(rainbow_android::BUS_NAME),
                rainbow_android::OBJECT_PATH,
                Some(rainbow_android::INTERFACE),
                "Request",
                &(service, HashMap::from([("profile", Value::from(target_profile))]), payload),
            )
            .unwrap();
        reply.body().deserialize().unwrap()
    }

    fn installed_version(&self, profile: &str, package: &str) -> Option<i64> {
        let list = self.json(&["packages", profile]);
        list.as_array()?.iter().find(|p| p["packageName"] == package).and_then(|p| p["versionCode"].as_i64())
    }
}

fn error_of(reply: &Reply) -> String {
    reply.1.get("error").map(|v| String::try_from(v.try_clone().unwrap()).unwrap()).unwrap_or_default()
}

#[test]
fn app_install_requests() {
    use sha2::{Digest, Sha256};
    const ASK: &str = "android.permission.REQUEST_INSTALL_PACKAGES";
    const STORE: &str = "org.example.store";
    const TARGET: &str = "org.example.target";
    let s = Session::start("appinstall");
    s.ok(&["profile-create", "Work", "work"]);
    s.ok(&["profile-create", "Other", "custom"]);
    // The store and an app without the permission, both installed in Work only.
    s.ok(&[
        "install",
        "work",
        s.store_apk("store.apk", STORE, 1, &"ab".repeat(32), "install", &[ASK, "android.permission.INTERNET"])
            .to_str()
            .unwrap(),
    ]);
    s.ok(&[
        "install",
        "work",
        s.store_apk("plain.apk", "org.example.plain", 1, &"de".repeat(32), "install", &[]).to_str().unwrap(),
    ]);
    let v1 = s.store_apk("target1.apk", TARGET, 1, &"cd".repeat(32), "install", &[]);
    let v2 = s.store_apk("target2.apk", TARGET, 2, &"cd".repeat(32), "update", &[]);
    let forged = s.store_apk("forged.apk", TARGET, 3, &"ff".repeat(32), "install", &[]);
    s.confirm_mode("allow");

    // A caller outside an app scope, whatever it sends, is refused and nobody is asked.
    s.caller(None);
    assert!(!s.can_request_installs(), "a visible bus service is not a scoped app");
    let r = s.request("atl.install", "work", &v1, None);
    assert_eq!(r.0, "deny");
    assert_eq!(s.questions(), 0);
    assert_eq!(s.installed_version("work", TARGET), None);

    // Other profile, a service other than atl.install, an app that is not installed in its
    // profile, and an app without the manifest permission: all denied before any question.
    s.caller(Some("work org.example.store"));
    assert!(s.can_request_installs(), "the registered active app has a native prompt route");
    assert_eq!(s.request("atl.install", "personal", &v1, None).0, "deny", "another profile");
    assert_eq!(s.request("atl.install", "other", &v1, None).0, "deny", "another profile");
    assert_eq!(s.request("atl.intent.view", "work", &v1, None).0, "deny", "other services stay refused");
    s.caller(Some("work org.example.ghost"));
    assert!(!s.can_request_installs());
    assert_eq!(error_of(&s.request("atl.install", "work", &v1, None)), "NoSuchPackage");
    s.caller(Some("personal org.example.store"));
    assert_eq!(s.request("atl.install", "personal", &v1, None).0, "deny", "the store is not in Personal");
    s.caller(Some("work org.example.plain"));
    let r = s.request("atl.install", "work", &v1, None);
    assert_eq!((r.0.as_str(), error_of(&r).as_str()), ("deny", "NotAllowed"));
    assert_eq!(s.questions(), 0);
    assert_eq!(s.installed_version("work", TARGET), None);

    // Checks before the question: wrong package, a different signer than the installed app.
    s.caller(Some("work org.example.store"));
    let r = s.request("atl.install", "work", &v1, Some("org.example.other"));
    assert_eq!((r.0.as_str(), error_of(&r).as_str()), ("deny", "Invalid"));
    assert_eq!(s.questions(), 0);

    // The person refuses: nothing is installed.
    s.confirm_mode("cancel");
    assert_eq!(s.request("atl.install", "work", &v1, None).0, "cancelled");
    assert_eq!(s.questions(), 1);
    assert_eq!(s.installed_version("work", TARGET), None);
    // No screen to ask on: denied, not installed.
    s.confirm_mode("nodisplay");
    let r = s.request("atl.install", "work", &v1, None);
    assert_eq!((r.0.as_str(), error_of(&r).as_str()), ("deny", "NotAllowed"));
    assert_eq!(s.installed_version("work", TARGET), None);
    // The file is replaced while the question is open: the approved bytes are the only ones installed.
    s.confirm_mode("tamper");
    let r = s.request("atl.install", "work", &v1, None);
    assert_eq!((r.0.as_str(), error_of(&r).as_str()), ("deny", "Invalid"));
    assert_eq!(s.installed_version("work", TARGET), None);
    let asked = s.questions();

    // Approved: installed with the exact digest, from the app that asked, in its own profile only.
    s.confirm_mode("allow");
    let r = s.request("atl.install", "work", &v1, Some(TARGET));
    assert_eq!(r.0, "allow");
    assert_eq!(String::try_from(r.1["package"].try_clone().unwrap()).unwrap(), TARGET);
    assert_eq!(s.installed_version("work", TARGET), Some(1));
    assert_eq!(s.installed_version("personal", TARGET), None);
    assert_eq!(s.installed_version("other", TARGET), None);
    let rec: serde_json::Value = serde_json::from_str(
        &fs::read_to_string(s.data().join(format!("profiles/work/_registry_/{TARGET}.json"))).unwrap(),
    )
    .unwrap();
    assert_eq!(rec["source"], "app:org.example.store");
    let sha = rainbow_android::store::hex(&Sha256::digest(fs::read(&v1).unwrap()));
    assert_eq!(rec["apkSha256"], sha.as_str());
    let log = fs::read_to_string(s.root.join("confirm.log")).unwrap();
    let last: serde_json::Value = serde_json::from_str(log.lines().rfind(|l| !l.is_empty()).unwrap()).unwrap();
    assert_eq!(s.questions(), asked + 1);
    assert_eq!(last["app"]["sha256"], sha.as_str(), "the person was shown the digest that was installed");
    assert_eq!(last["app"]["package"], TARGET);
    assert_eq!(last["requester"]["package"], STORE);
    assert_eq!(last["profile"]["id"], "work");
    assert!(
        !fs::read_dir(s.data().join("_apks_"))
            .unwrap()
            .flatten()
            .any(|e| e.file_name().to_string_lossy().starts_with('.')),
        "no temporary copy kept"
    );

    // The same package can have independent files in two profiles.
    let work_file = s.data().join(format!("profiles/work/{TARGET}_/files/state"));
    let personal_file = s.data().join(format!("{TARGET}_/files/state"));
    for (file, value) in [(&work_file, "work"), (&personal_file, "personal")] {
        fs::create_dir_all(file.parent().unwrap()).unwrap();
        fs::write(file, value).unwrap();
    }

    // An update by the same signer, then one by another signer, which is refused before the question.
    assert_eq!(s.request("atl.install", "work", &v2, None).0, "allow");
    assert_eq!(s.installed_version("work", TARGET), Some(2));
    let asked = s.questions();
    assert_eq!(fs::read_to_string(&work_file).unwrap(), "work");
    assert_eq!(fs::read_to_string(&personal_file).unwrap(), "personal");
    assert_eq!(s.installed_version("personal", TARGET), None);
    let r = s.request("atl.install", "work", &forged, None);
    assert_eq!((r.0.as_str(), error_of(&r).as_str()), ("deny", "SignerMismatch"));
    let r = s.request("atl.install", "work", &v1, None);
    assert_eq!((r.0.as_str(), error_of(&r).as_str()), ("deny", "Downgrade"));
    assert_eq!(s.questions(), asked);
    assert_eq!(s.installed_version("work", TARGET), Some(2));
}
