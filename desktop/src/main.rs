#![cfg_attr(all(target_os = "windows", not(debug_assertions)), windows_subsystem = "windows")]

mod app;
mod db;
mod model;
mod sources;

use app::TachiyomiApp;
use chrono::Local;
use db::Database;
use directories::ProjectDirs;
use eframe::egui;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};

fn resolve_data_dir() -> PathBuf {
    if let Some(proj) = ProjectDirs::from("eu", "kanade", "TachiyomiDNP") {
        proj.data_local_dir().to_path_buf()
    } else {
        std::env::current_dir()
            .unwrap_or_else(|_| PathBuf::from("."))
            .join("tachiyomidnp-data")
    }
}

fn append_log(log_path: &Path, message: &str) {
    if let Some(parent) = log_path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    if let Ok(mut file) = OpenOptions::new().create(true).append(true).open(log_path) {
        let ts = Local::now().format("%Y-%m-%d %H:%M:%S");
        let _ = writeln!(file, "[{ts}] {message}");
    }
}

fn main() -> eframe::Result<()> {
    let data_dir = resolve_data_dir();
    let db_path = data_dir.join("library.db");
    let log_path = data_dir.join("logs").join("startup.log");

    append_log(
        &log_path,
        &format!(
            "Starting TachiyomiDNP Rust Desktop v{} (os={}, arch={})",
            env!("CARGO_PKG_VERSION"),
            std::env::consts::OS,
            std::env::consts::ARCH
        ),
    );

    let panic_log = log_path.clone();
    let default_hook = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |info| {
        append_log(&panic_log, &format!("PANIC: {info}"));
        default_hook(info);
    }));

    let db = match Database::open(&db_path) {
        Ok(db) => db,
        Err(err) => {
            append_log(&log_path, &format!("FATAL: failed to open DB: {err:#}"));
            return Err(eframe::Error::AppCreation(err.into()));
        }
    };

    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("TachiyomiDNP — Desktop")
            .with_inner_size([1180.0, 760.0])
            .with_min_inner_size([820.0, 560.0]),
        ..Default::default()
    };

    eframe::run_native(
        "TachiyomiDNP",
        options,
        Box::new(move |cc| {
            let app = TachiyomiApp::new(cc, db, db_path, log_path.clone())
                .map_err(|err| {
                    append_log(&log_path, &format!("FATAL: app init failed: {err:#}"));
                    let boxed: Box<dyn std::error::Error + Send + Sync> = err.into();
                    boxed
                })?;
            append_log(&log_path, "Window initialized successfully");
            Ok(Box::new(app))
        }),
    )
}
