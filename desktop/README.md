# TachiyomiDNP Desktop (Rust)

Native desktop edition built with **Rust**, **eframe/egui** (`glow` OpenGL backend), **reqwest** (`rustls`), and **SQLite** (`rusqlite` bundled). Replaces the scrapped Kotlin Compose Desktop prototype.

## Features
- **Library & Categories** — Add/remove favorites, create/delete custom categories, assign manga to categories, filter by title/author, backed by local SQLite.
- **Native MangaDex Source** — Search titles, load manga details and chapters (preferred language filter), resolve MangaDex@Home pages (Data Saver or Original quality), and retry on HTTP `429`.
- **Online Reader** — Single-page mode (with adjacent page preloading & slider) and continuous Vertical Scroll mode, keyboard shortcuts (`ArrowLeft`/`A`, `ArrowRight`/`D`/`Space`, `Esc`), and automatic reading progress persistence.
- **Reading History** — Chronological history of recently read chapters with resume page tracking and clear history support.
- **Optional Suwayomi / Mihon-Compatible Server Bridge** — Android Tachiyomi/Keiyoushi `.apk` extensions cannot execute natively in Rust. Connect a local or remote Suwayomi-Server in **Settings** to browse and read Android extension sources inside this desktop app.
- **Startup Diagnostics** — Logs initialization details and panics to:
  - Windows: `%LOCALAPPDATA%\kanade\TachiyomiDNP\data\logs\startup.log`
  - Linux: `~/.local/share/tachiyomidnp/logs/startup.log`

## Development

```bash
cd desktop
cargo test
cargo run
```

## Release Build

```bash
cd desktop
cargo build --release
```

Windows binaries (`TachiyomiDNP.exe` and `TachiyomiDNP-windows-x86_64.zip`) are built automatically by `.github/workflows/windows-desktop.yml`.
