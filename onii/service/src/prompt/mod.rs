// SPDX-License-Identifier: GPL-3.0-only
//! Questions the service puts to the person. Today there is one: the install confirmation for
//! `atl.install` (`doc/RuntimeService.md`). It is the trusted Android apps program's own native
//! dialog, `rainbow-android-apps --confirm-install`: the service writes the metadata it
//! reviewed as one JSON object to the program's standard input and reads the answer from the
//! exit status and the one line the program prints. Nothing an Android app wrote is ever put
//! on a command line. The rest of tracker#1019 piece P3 (the general question dialog for
//! `ask` rules) is not here.

use crate::caller;
use std::io::{Read, Write};
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::time::{Duration, Instant};

/// How long the person has to answer before the install is refused.
pub const ASK_TIMEOUT: Duration = Duration::from_secs(300);

const EXIT_ALLOW: i32 = 0;
const EXIT_CANCELLED: i32 = 10;
const EXIT_NO_DISPLAY: i32 = 12;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Answer {
    /// The person chose Install.
    Allow,
    /// The person chose Cancel or closed the question.
    Cancelled,
    /// There was no answer: the program is missing, there is no display, it failed or it timed
    /// out. The sentence says which.
    Refused(String),
}

/// The confirmation program: the one the build installed, which must be on the fixed list of
/// trusted desktop programs. The test build lets the tests name a stand-in.
pub fn helper_path() -> Option<PathBuf> {
    #[cfg(feature = "testing")]
    if let Some(p) = std::env::var_os("RAINBOW_ANDROID_CONFIRM_HELPER").filter(|p| !p.is_empty()) {
        return Some(PathBuf::from(p));
    }
    let path = PathBuf::from(option_env!("RAINBOW_ANDROID_APPS_DEFAULT").unwrap_or("/usr/bin/rainbow-android-apps"));
    caller::allowed_callers().contains(&path).then_some(path)
}

/// Shows the install question for `review_json` and waits at most `timeout`. Blocks the
/// calling thread, so the service runs it on a thread of its own.
pub fn ask_install(review_json: &str, timeout: Duration) -> Answer {
    let Some(helper) = helper_path() else {
        return Answer::Refused("The install confirmation is not available".into());
    };
    ask_with(&helper, review_json, timeout)
}

fn ask_with(helper: &std::path::Path, review_json: &str, timeout: Duration) -> Answer {
    // A bounded payload fits the Linux minimum pipe capacity without waiting on the dialog.
    if review_json.len() > 4096 {
        return Answer::Refused("The install review is too large".into());
    }
    let mut child = match Command::new(helper)
        .arg("--confirm-install")
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
    {
        Ok(c) => c,
        Err(_) => return Answer::Refused("The install confirmation could not be started".into()),
    };
    if let Some(mut stdin) = child.stdin.take() {
        // The program reads to the end, so closing the pipe is part of the message. If it
        // already ended, its exit status below says why.
        let _ = stdin.write_all(review_json.as_bytes());
    }
    let deadline = Instant::now() + timeout;
    let status = loop {
        match child.try_wait() {
            Ok(Some(status)) => break status,
            Ok(None) if Instant::now() < deadline => std::thread::sleep(Duration::from_millis(50)),
            Ok(None) => {
                let _ = child.kill();
                let _ = child.wait();
                return Answer::Refused("There was no answer to the install question in time".into());
            }
            Err(_) => {
                let _ = child.kill();
                let _ = child.wait();
                return Answer::Refused("The install confirmation failed".into());
            }
        }
    };
    let mut line = String::new();
    if let Some(out) = child.stdout.take() {
        let _ = out.take(64).read_to_string(&mut line);
    }
    match (status.code(), line.as_str()) {
        (Some(EXIT_ALLOW), "allow\n") => Answer::Allow,
        (Some(EXIT_CANCELLED), "cancelled\n") => Answer::Cancelled,
        (Some(EXIT_NO_DISPLAY), _) => Answer::Refused("There is no screen to ask on".into()),
        _ => Answer::Refused("The install confirmation failed".into()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use std::os::unix::fs::{DirBuilderExt, PermissionsExt};
    use std::path::Path;

    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::sync::Mutex;

    /// Writing an executable and spawning processes must not overlap between test threads.
    /// A fork in one thread copies a write descriptor another thread still holds open for its
    /// script until the child execs; executing that script then fails with ETXTBSY, which
    /// `ask_with` correctly reports as "could not be started". Every fixture is therefore
    /// written, closed and executed while holding this lock.
    static FIXTURE_LOCK: Mutex<()> = Mutex::new(());
    static NEXT_DIR: AtomicUsize = AtomicUsize::new(0);

    /// A private, unique, empty test directory that is removed afterwards.
    struct TestDir(PathBuf);

    impl TestDir {
        fn new(name: &str) -> TestDir {
            Self::create_in(&std::env::temp_dir(), name, || {
                NEXT_DIR.fetch_add(1, Ordering::SeqCst)
            })
        }

        /// Atomically creates a new 0700 directory. Only `AlreadyExists` is retried, with a new
        /// counter; an existing path is never adopted, so drop only removes what this created.
        fn create_in(base: &Path, name: &str, mut next: impl FnMut() -> usize) -> TestDir {
            loop {
                let n = next();
                let dir =
                    base.join(format!("rainbow-android-prompt-{}-{n}-{name}", std::process::id()));
                match fs::DirBuilder::new().mode(0o700).create(&dir) {
                    Ok(()) => return TestDir(dir),
                    Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => continue,
                    Err(e) => panic!("cannot create test directory {}: {e}", dir.display()),
                }
            }
        }
    }

    impl Drop for TestDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    /// Writes a helper script into its own directory and asks it, as one step under the lock.
    fn ask_script(name: &str, body: &str, review: &str, timeout: Duration) -> Answer {
        let dir = TestDir::new(name);
        let _guard = FIXTURE_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let path = dir.0.join("helper");
        fs::write(&path, format!("#!/bin/sh\n{body}\n")).unwrap();
        fs::set_permissions(&path, fs::Permissions::from_mode(0o755)).unwrap();
        ask_with(&path, review, timeout)
    }

    #[test]
    fn answers_come_from_status_and_line() {
        let t = Duration::from_secs(10);
        assert_eq!(ask_script("allow", "cat >/dev/null; echo allow", "{}", t), Answer::Allow);
        assert_eq!(
            ask_script("cancel", "cat >/dev/null; echo cancelled; exit 10", "{}", t),
            Answer::Cancelled
        );
        // "allow" with a failing status, or a status without the line, is not an allow.
        let liar = ask_script("liar", "cat >/dev/null; echo allow; exit 3", "{}", t);
        assert!(matches!(liar, Answer::Refused(_)));
        let silent = ask_script("silent", "cat >/dev/null; exit 0", "{}", t);
        assert!(matches!(silent, Answer::Refused(_)));
        let nodisplay = ask_script("nodisplay", "echo no display >&2; exit 12", "{}", t);
        assert!(matches!(nodisplay, Answer::Refused(m) if m.contains("screen")));
        assert!(matches!(ask_with(std::path::Path::new("/nonexistent/helper"), "{}", t), Answer::Refused(_)));
    }

    #[test]
    fn test_dir_never_adopts_or_removes_an_existing_path() {
        let base = TestDir::new("existing-base");
        let existing =
            base.0.join(format!("rainbow-android-prompt-{}-0-x", std::process::id()));
        fs::create_dir(&existing).unwrap();
        let marker = existing.join("keep");
        fs::write(&marker, "x").unwrap();

        let mut counter = 0..;
        let created = TestDir::create_in(&base.0, "x", || counter.next().unwrap());
        assert_ne!(created.0, existing);
        assert!(created.0.ends_with(format!("rainbow-android-prompt-{}-1-x", std::process::id())));
        assert_eq!(fs::metadata(&created.0).unwrap().permissions().mode() & 0o777, 0o700);

        drop(created);
        assert!(marker.exists(), "a preexisting directory must survive");
    }

    #[test]
    fn the_metadata_arrives_on_standard_input_only() {
        let dir = TestDir::new("stdin-out");
        let out = dir.0.join("received");
        let body = format!(
            "test \"$#\" = 1 && test \"$1\" = --confirm-install || exit 5\ncat > {}\necho allow",
            out.display()
        );
        let answer = ask_script("stdin", &body, "{\"x\":1}", Duration::from_secs(10));
        assert_eq!(answer, Answer::Allow);
        assert_eq!(fs::read_to_string(&out).unwrap(), "{\"x\":1}");
    }

    #[test]
    fn no_answer_in_time_is_refused_and_the_program_is_stopped() {
        let started = Instant::now();
        let answer = ask_script("slow", "cat >/dev/null; sleep 60; echo allow", "{}", Duration::from_millis(300));
        assert!(matches!(answer, Answer::Refused(m) if m.contains("in time")));
        assert!(started.elapsed() < Duration::from_secs(10));
    }

    /// Regression for the intermittent "could not be started" (ETXTBSY): many threads write
    /// and run fresh helper scripts at once, and every one must still be answered.
    #[test]
    fn concurrent_fixture_creation_and_spawning_never_fails_to_start() {
        let threads: Vec<_> = (0..8)
            .map(|t| {
                std::thread::spawn(move || {
                    for i in 0..25 {
                        let name = format!("race-{t}-{i}");
                        let answer = ask_script(&name, "cat >/dev/null; echo allow", "{}", Duration::from_secs(30));
                        assert_eq!(answer, Answer::Allow, "{name}");
                    }
                })
            })
            .collect();
        for thread in threads {
            thread.join().unwrap();
        }
    }
}
