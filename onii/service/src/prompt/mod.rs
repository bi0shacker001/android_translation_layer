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
    use std::os::unix::fs::PermissionsExt;

    fn script(name: &str, body: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("rainbow-android-prompt-{}-{name}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let path = dir.join("helper");
        fs::write(&path, format!("#!/bin/sh\n{body}\n")).unwrap();
        fs::set_permissions(&path, fs::Permissions::from_mode(0o755)).unwrap();
        path
    }

    #[test]
    fn answers_come_from_status_and_line() {
        let t = Duration::from_secs(10);
        let allow = script("allow", "cat >/dev/null; echo allow");
        assert_eq!(ask_with(&allow, "{}", t), Answer::Allow);
        let cancel = script("cancel", "cat >/dev/null; echo cancelled; exit 10");
        assert_eq!(ask_with(&cancel, "{}", t), Answer::Cancelled);
        // "allow" with a failing status, or a status without the line, is not an allow.
        let liar = script("liar", "cat >/dev/null; echo allow; exit 3");
        assert!(matches!(ask_with(&liar, "{}", t), Answer::Refused(_)));
        let silent = script("silent", "cat >/dev/null; exit 0");
        assert!(matches!(ask_with(&silent, "{}", t), Answer::Refused(_)));
        let nodisplay = script("nodisplay", "echo no display >&2; exit 12");
        assert!(matches!(ask_with(&nodisplay, "{}", t), Answer::Refused(m) if m.contains("screen")));
        assert!(matches!(ask_with(std::path::Path::new("/nonexistent/helper"), "{}", t), Answer::Refused(_)));
    }

    #[test]
    fn the_metadata_arrives_on_standard_input_only() {
        let out = std::env::temp_dir().join(format!("rainbow-android-prompt-stdin-{}", std::process::id()));
        let helper = script(
            "stdin",
            &format!(
                "test \"$#\" = 1 && test \"$1\" = --confirm-install || exit 5\ncat > {}\necho allow",
                out.display()
            ),
        );
        assert_eq!(ask_with(&helper, "{\"x\":1}", Duration::from_secs(10)), Answer::Allow);
        assert_eq!(fs::read_to_string(&out).unwrap(), "{\"x\":1}");
        let _ = fs::remove_file(&out);
    }

    #[test]
    fn no_answer_in_time_is_refused_and_the_program_is_stopped() {
        let helper = script("slow", "cat >/dev/null; sleep 60; echo allow");
        let started = Instant::now();
        let answer = ask_with(&helper, "{}", Duration::from_millis(300));
        assert!(matches!(answer, Answer::Refused(m) if m.contains("in time")));
        assert!(started.elapsed() < Duration::from_secs(10));
    }
}
