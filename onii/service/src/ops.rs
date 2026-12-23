// SPDX-License-Identifier: GPL-3.0-only
//! Long operations: ids, cancellation (`doc/RuntimeService.md`, "Operations").

use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};

#[derive(Default)]
pub struct Ops {
    next: AtomicU64,
    flags: Mutex<HashMap<String, Arc<AtomicBool>>>,
}

impl Ops {
    pub fn start(&self) -> (String, Arc<AtomicBool>) {
        let id = format!("op{}", self.next.fetch_add(1, Ordering::Relaxed) + 1);
        let flag = Arc::new(AtomicBool::new(false));
        self.flags.lock().unwrap().insert(id.clone(), Arc::clone(&flag));
        (id, flag)
    }

    pub fn finish(&self, id: &str) {
        self.flags.lock().unwrap().remove(id);
    }

    /// Asks a running operation to stop. False when it is unknown or already finished.
    pub fn cancel(&self, id: &str) -> bool {
        match self.flags.lock().unwrap().get(id) {
            Some(flag) => {
                flag.store(true, Ordering::Relaxed);
                true
            }
            None => false,
        }
    }
}
