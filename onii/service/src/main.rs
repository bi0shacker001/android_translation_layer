// SPDX-License-Identifier: GPL-3.0-only
//! `rainbow-android-service`: the ATL runtime service on the session bus.

use rainbow_android::dbus::Service;
use rainbow_android::paths::Layout;
use rainbow_android::{BUS_NAME, OBJECT_PATH};
use std::process::ExitCode;

fn main() -> ExitCode {
    if std::env::args().nth(1).as_deref() == Some("--version") {
        println!("rainbow-android-service {}", env!("CARGO_PKG_VERSION"));
        return ExitCode::SUCCESS;
    }
    match zbus::block_on(run()) {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            eprintln!("rainbow-android-service: {e}");
            ExitCode::FAILURE
        }
    }
}

async fn run() -> zbus::Result<()> {
    let service = Service::new(Layout::from_env());
    let core = service.core();
    core.wipe_stale_disposables();
    let _conn = zbus::connection::Builder::session()?.serve_at(OBJECT_PATH, service)?.name(BUS_NAME)?.build().await?;
    // The service keeps running while the session lasts: it tracks running apps and wipes
    // disposable profiles when their last app ends.
    std::future::pending::<()>().await;
    Ok(())
}
