use crate::model::{
    AppSettings, Category, HistoryEntry, LibraryManga, MangaDetails, ReadingMode, ReadingProgress,
};
use anyhow::{Context, Result};
use chrono::Utc;
use rusqlite::{params, Connection, OptionalExtension};
use std::collections::HashMap;
use std::path::Path;

pub struct Database {
    conn: Connection,
}

impl Database {
    pub fn open(path: &Path) -> Result<Self> {
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent)
                .with_context(|| format!("failed to create database directory {}", parent.display()))?;
        }
        let conn = Connection::open(path)
            .with_context(|| format!("failed to open SQLite database {}", path.display()))?;
        let db = Self { conn };
        db.init_schema()?;
        Ok(db)
    }

    #[cfg(test)]
    pub fn open_in_memory() -> Result<Self> {
        let conn = Connection::open_in_memory()?;
        let db = Self { conn };
        db.init_schema()?;
        Ok(db)
    }

    fn init_schema(&self) -> Result<()> {
        self.conn.execute_batch(
            "
            PRAGMA journal_mode = WAL;
            PRAGMA foreign_keys = ON;

            CREATE TABLE IF NOT EXISTS mangas (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                source_type TEXT NOT NULL,
                source_id TEXT NOT NULL,
                source_name TEXT NOT NULL,
                remote_id TEXT NOT NULL,
                title TEXT NOT NULL,
                url TEXT NOT NULL,
                cover_url TEXT,
                description TEXT,
                status TEXT,
                authors TEXT NOT NULL DEFAULT '',
                artists TEXT NOT NULL DEFAULT '',
                favorite INTEGER NOT NULL DEFAULT 0,
                date_added INTEGER NOT NULL DEFAULT 0,
                last_read_at INTEGER,
                UNIQUE(source_type, source_id, remote_id)
            );

            CREATE TABLE IF NOT EXISTS categories (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL UNIQUE COLLATE NOCASE,
                sort_order INTEGER NOT NULL DEFAULT 0
            );

            CREATE TABLE IF NOT EXISTS manga_categories (
                manga_id INTEGER NOT NULL,
                category_id INTEGER NOT NULL,
                PRIMARY KEY (manga_id, category_id),
                FOREIGN KEY (manga_id) REFERENCES mangas(id) ON DELETE CASCADE,
                FOREIGN KEY (category_id) REFERENCES categories(id) ON DELETE CASCADE
            );

            CREATE TABLE IF NOT EXISTS reading_history (
                source_type TEXT NOT NULL,
                source_id TEXT NOT NULL,
                source_name TEXT NOT NULL,
                manga_remote_id TEXT NOT NULL,
                manga_title TEXT NOT NULL,
                manga_url TEXT NOT NULL,
                cover_url TEXT,
                chapter_remote_id TEXT NOT NULL,
                chapter_label TEXT NOT NULL,
                last_page_index INTEGER NOT NULL DEFAULT 0,
                total_pages INTEGER NOT NULL DEFAULT 0,
                completed INTEGER NOT NULL DEFAULT 0,
                last_read_at INTEGER NOT NULL,
                PRIMARY KEY (source_type, manga_remote_id, chapter_remote_id)
            );

            CREATE INDEX IF NOT EXISTS idx_history_last_read ON reading_history(last_read_at DESC);

            CREATE TABLE IF NOT EXISTS settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );
            ",
        )?;
        Ok(())
    }

    pub fn upsert_manga(&self, details: &MangaDetails, set_favorite: Option<bool>) -> Result<LibraryManga> {
        let now = Utc::now().timestamp_millis();
        let existing = self.get_manga_by_key(&details.source_type, &details.source_id, &details.remote_id)?;
        let favorite = set_favorite.unwrap_or_else(|| existing.as_ref().map(|m| m.favorite).unwrap_or(false));
        let date_added = if favorite {
            existing
                .as_ref()
                .filter(|m| m.date_added > 0)
                .map(|m| m.date_added)
                .unwrap_or(now)
        } else {
            0
        };

        let authors = details.authors.join(", ");
        let artists = details.artists.join(", ");

        self.conn.execute(
            "
            INSERT INTO mangas (
                source_type, source_id, source_name, remote_id, title, url, cover_url,
                description, status, authors, artists, favorite, date_added
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)
            ON CONFLICT(source_type, source_id, remote_id) DO UPDATE SET
                source_name = excluded.source_name,
                title = excluded.title,
                url = excluded.url,
                cover_url = excluded.cover_url,
                description = excluded.description,
                status = excluded.status,
                authors = excluded.authors,
                artists = excluded.artists,
                favorite = excluded.favorite,
                date_added = excluded.date_added
            ",
            params![
                details.source_type,
                details.source_id,
                details.source_name,
                details.remote_id,
                details.title,
                details.url,
                details.cover_url,
                details.description,
                details.status,
                authors,
                artists,
                i32::from(favorite),
                date_added,
            ],
        )?;

        self.get_manga_by_key(&details.source_type, &details.source_id, &details.remote_id)?
            .context("manga missing immediately after upsert")
    }

    pub fn set_favorite(&self, details: &MangaDetails, favorite: bool) -> Result<LibraryManga> {
        self.upsert_manga(details, Some(favorite))
    }

    pub fn get_manga_by_key(
        &self,
        source_type: &str,
        source_id: &str,
        remote_id: &str,
    ) -> Result<Option<LibraryManga>> {
        let row = self
            .conn
            .query_row(
                "
                SELECT id, source_type, source_id, source_name, remote_id, title, url, cover_url,
                       description, status, authors, artists, favorite, date_added, last_read_at
                FROM mangas
                WHERE source_type = ?1 AND source_id = ?2 AND remote_id = ?3
                LIMIT 1
                ",
                params![source_type, source_id, remote_id],
                |r| {
                    Ok(LibraryManga {
                        id: r.get(0)?,
                        source_type: r.get(1)?,
                        source_id: r.get(2)?,
                        source_name: r.get(3)?,
                        remote_id: r.get(4)?,
                        title: r.get(5)?,
                        url: r.get(6)?,
                        cover_url: r.get(7)?,
                        description: r.get(8)?,
                        status: r.get(9)?,
                        authors: r.get(10)?,
                        artists: r.get(11)?,
                        favorite: r.get::<_, i32>(12)? != 0,
                        date_added: r.get(13)?,
                        last_read_at: r.get(14)?,
                        category_ids: Vec::new(),
                    })
                },
            )
            .optional()?;

        if let Some(mut manga) = row {
            manga.category_ids = self.get_category_ids_for_manga(manga.id)?;
            Ok(Some(manga))
        } else {
            Ok(None)
        }
    }

    pub fn list_favorites(&self, category_id: Option<i64>, filter: &str) -> Result<Vec<LibraryManga>> {
        let mut stmt = self.conn.prepare(
            "
            SELECT id, source_type, source_id, source_name, remote_id, title, url, cover_url,
                   description, status, authors, artists, favorite, date_added, last_read_at
            FROM mangas
            WHERE favorite = 1
            ORDER BY LOWER(title) ASC
            ",
        )?;

        let all_links = self.all_manga_category_map()?;
        let normalized_filter = filter.trim().to_lowercase();

        let iter = stmt.query_map([], |r| {
            let id: i64 = r.get(0)?;
            Ok(LibraryManga {
                id,
                source_type: r.get(1)?,
                source_id: r.get(2)?,
                source_name: r.get(3)?,
                remote_id: r.get(4)?,
                title: r.get(5)?,
                url: r.get(6)?,
                cover_url: r.get(7)?,
                description: r.get(8)?,
                status: r.get(9)?,
                authors: r.get(10)?,
                artists: r.get(11)?,
                favorite: r.get::<_, i32>(12)? != 0,
                date_added: r.get(13)?,
                last_read_at: r.get(14)?,
                category_ids: Vec::new(),
            })
        })?;

        let mut results = Vec::new();
        for item in iter {
            let mut manga = item?;
            manga.category_ids = all_links.get(&manga.id).cloned().unwrap_or_default();
            if let Some(cat_id) = category_id {
                if !manga.category_ids.contains(&cat_id) {
                    continue;
                }
            }
            if !normalized_filter.is_empty()
                && !manga.title.to_lowercase().contains(&normalized_filter)
                && !manga.authors.to_lowercase().contains(&normalized_filter)
            {
                continue;
            }
            results.push(manga);
        }
        Ok(results)
    }

    fn all_manga_category_map(&self) -> Result<HashMap<i64, Vec<i64>>> {
        let mut stmt = self
            .conn
            .prepare("SELECT manga_id, category_id FROM manga_categories ORDER BY category_id ASC")?;
        let mut map: HashMap<i64, Vec<i64>> = HashMap::new();
        let rows = stmt.query_map([], |r| Ok((r.get::<_, i64>(0)?, r.get::<_, i64>(1)?)))?;
        for row in rows {
            let (manga_id, cat_id) = row?;
            map.entry(manga_id).or_default().push(cat_id);
        }
        Ok(map)
    }

    fn get_category_ids_for_manga(&self, manga_id: i64) -> Result<Vec<i64>> {
        let mut stmt = self
            .conn
            .prepare("SELECT category_id FROM manga_categories WHERE manga_id = ?1 ORDER BY category_id ASC")?;
        let rows = stmt.query_map(params![manga_id], |r| r.get::<_, i64>(0))?;
        rows.collect::<std::result::Result<Vec<_>, _>>().map_err(Into::into)
    }

    pub fn list_categories(&self) -> Result<Vec<Category>> {
        let mut stmt = self
            .conn
            .prepare("SELECT id, name, sort_order FROM categories ORDER BY sort_order ASC, LOWER(name) ASC")?;
        let rows = stmt.query_map([], |r| {
            Ok(Category {
                id: r.get(0)?,
                name: r.get(1)?,
                sort_order: r.get(2)?,
            })
        })?;
        rows.collect::<std::result::Result<Vec<_>, _>>().map_err(Into::into)
    }

    pub fn create_category(&self, name: &str) -> Result<Category> {
        let trimmed = name.trim();
        anyhow::ensure!(!trimmed.is_empty(), "Category name cannot be empty");
        let next_order: i64 = self
            .conn
            .query_row("SELECT COALESCE(MAX(sort_order) + 1, 0) FROM categories", [], |r| r.get(0))?;
        self.conn.execute(
            "INSERT INTO categories (name, sort_order) VALUES (?1, ?2)",
            params![trimmed, next_order],
        )?;
        let id = self.conn.last_insert_rowid();
        Ok(Category {
            id,
            name: trimmed.to_string(),
            sort_order: next_order,
        })
    }

    pub fn delete_category(&self, category_id: i64) -> Result<()> {
        self.conn
            .execute("DELETE FROM categories WHERE id = ?1", params![category_id])?;
        Ok(())
    }

    pub fn set_manga_category(&self, manga_id: i64, category_id: i64, assigned: bool) -> Result<()> {
        if assigned {
            self.conn.execute(
                "INSERT OR IGNORE INTO manga_categories (manga_id, category_id) VALUES (?1, ?2)",
                params![manga_id, category_id],
            )?;
        } else {
            self.conn.execute(
                "DELETE FROM manga_categories WHERE manga_id = ?1 AND category_id = ?2",
                params![manga_id, category_id],
            )?;
        }
        Ok(())
    }

    #[allow(clippy::too_many_arguments)]
    pub fn save_reading_progress(
        &self,
        source_type: &str,
        source_id: &str,
        source_name: &str,
        manga_remote_id: &str,
        manga_title: &str,
        manga_url: &str,
        cover_url: Option<&str>,
        chapter_remote_id: &str,
        chapter_label: &str,
        page_index: usize,
        total_pages: usize,
    ) -> Result<()> {
        let now = Utc::now().timestamp_millis();
        let clamped_page = if total_pages == 0 {
            0
        } else {
            page_index.min(total_pages - 1)
        } as u32;
        let total = total_pages as u32;
        let completed = total > 0 && clamped_page + 1 >= total;

        self.conn.execute(
            "
            INSERT INTO reading_history (
                source_type, source_id, source_name, manga_remote_id, manga_title, manga_url,
                cover_url, chapter_remote_id, chapter_label, last_page_index, total_pages,
                completed, last_read_at
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)
            ON CONFLICT(source_type, manga_remote_id, chapter_remote_id) DO UPDATE SET
                source_id = excluded.source_id,
                source_name = excluded.source_name,
                manga_title = excluded.manga_title,
                manga_url = excluded.manga_url,
                cover_url = COALESCE(excluded.cover_url, reading_history.cover_url),
                chapter_label = excluded.chapter_label,
                last_page_index = excluded.last_page_index,
                total_pages = excluded.total_pages,
                completed = MAX(reading_history.completed, excluded.completed),
                last_read_at = excluded.last_read_at
            ",
            params![
                source_type,
                source_id,
                source_name,
                manga_remote_id,
                manga_title,
                manga_url,
                cover_url,
                chapter_remote_id,
                chapter_label,
                clamped_page,
                total,
                i32::from(completed),
                now,
            ],
        )?;

        self.conn.execute(
            "UPDATE mangas SET last_read_at = ?1 WHERE source_type = ?2 AND remote_id = ?3",
            params![now, source_type, manga_remote_id],
        )?;
        Ok(())
    }

    pub fn get_progress_for_manga(
        &self,
        source_type: &str,
        manga_remote_id: &str,
    ) -> Result<HashMap<String, ReadingProgress>> {
        let mut stmt = self.conn.prepare(
            "
            SELECT source_type, manga_remote_id, chapter_remote_id, manga_title, chapter_label,
                   last_page_index, total_pages, completed, last_read_at
            FROM reading_history
            WHERE source_type = ?1 AND manga_remote_id = ?2
            ",
        )?;
        let rows = stmt.query_map(params![source_type, manga_remote_id], |r| {
            Ok(ReadingProgress {
                source_type: r.get(0)?,
                manga_remote_id: r.get(1)?,
                chapter_remote_id: r.get(2)?,
                manga_title: r.get(3)?,
                chapter_label: r.get(4)?,
                last_page_index: r.get(5)?,
                total_pages: r.get(6)?,
                completed: r.get::<_, i32>(7)? != 0,
                last_read_at: r.get(8)?,
            })
        })?;
        let mut map = HashMap::new();
        for row in rows {
            let progress = row?;
            map.insert(progress.chapter_remote_id.clone(), progress);
        }
        Ok(map)
    }

    pub fn get_chapter_progress(
        &self,
        source_type: &str,
        manga_remote_id: &str,
        chapter_remote_id: &str,
    ) -> Result<Option<ReadingProgress>> {
        self.conn
            .query_row(
                "
                SELECT source_type, manga_remote_id, chapter_remote_id, manga_title, chapter_label,
                       last_page_index, total_pages, completed, last_read_at
                FROM reading_history
                WHERE source_type = ?1 AND manga_remote_id = ?2 AND chapter_remote_id = ?3
                LIMIT 1
                ",
                params![source_type, manga_remote_id, chapter_remote_id],
                |r| {
                    Ok(ReadingProgress {
                        source_type: r.get(0)?,
                        manga_remote_id: r.get(1)?,
                        chapter_remote_id: r.get(2)?,
                        manga_title: r.get(3)?,
                        chapter_label: r.get(4)?,
                        last_page_index: r.get(5)?,
                        total_pages: r.get(6)?,
                        completed: r.get::<_, i32>(7)? != 0,
                        last_read_at: r.get(8)?,
                    })
                },
            )
            .optional()
            .map_err(Into::into)
    }

    pub fn list_history(&self, limit: usize) -> Result<Vec<HistoryEntry>> {
        let mut stmt = self.conn.prepare(
            "
            SELECT source_type, source_id, source_name, manga_remote_id, manga_title, manga_url,
                   cover_url, chapter_remote_id, chapter_label, last_page_index, total_pages,
                   completed, last_read_at
            FROM reading_history
            ORDER BY last_read_at DESC
            LIMIT ?1
            ",
        )?;
        let rows = stmt.query_map(params![limit as i64], |r| {
            Ok(HistoryEntry {
                source_type: r.get(0)?,
                source_id: r.get(1)?,
                source_name: r.get(2)?,
                manga_remote_id: r.get(3)?,
                manga_title: r.get(4)?,
                manga_url: r.get(5)?,
                cover_url: r.get(6)?,
                chapter_remote_id: r.get(7)?,
                chapter_label: r.get(8)?,
                last_page_index: r.get(9)?,
                total_pages: r.get(10)?,
                completed: r.get::<_, i32>(11)? != 0,
                last_read_at: r.get(12)?,
            })
        })?;
        rows.collect::<std::result::Result<Vec<_>, _>>().map_err(Into::into)
    }

    pub fn clear_history(&self) -> Result<()> {
        self.conn.execute("DELETE FROM reading_history", [])?;
        self.conn.execute("UPDATE mangas SET last_read_at = NULL", [])?;
        Ok(())
    }

    pub fn load_settings(&self) -> Result<AppSettings> {
        let mut settings = AppSettings::default();
        let mut stmt = self.conn.prepare("SELECT key, value FROM settings")?;
        let rows = stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?;
        for row in rows {
            let (key, val) = row?;
            match key.as_str() {
                "data_saver" => settings.data_saver = val == "true",
                "reading_mode" => settings.reading_mode = ReadingMode::from_db(&val),
                "suwayomi_url" => settings.suwayomi_url = val,
                "suwayomi_username" => settings.suwayomi_username = val,
                "suwayomi_password" => settings.suwayomi_password = val,
                "preferred_language" => settings.preferred_language = val,
                _ => {}
            }
        }
        Ok(settings)
    }

    pub fn save_settings(&self, settings: &AppSettings) -> Result<()> {
        let pairs = [
            ("data_saver", if settings.data_saver { "true" } else { "false" }),
            ("reading_mode", settings.reading_mode.as_str()),
            ("suwayomi_url", settings.suwayomi_url.trim()),
            ("suwayomi_username", settings.suwayomi_username.trim()),
            ("suwayomi_password", settings.suwayomi_password.as_str()),
            ("preferred_language", settings.preferred_language.trim()),
        ];
        let tx = self.conn.unchecked_transaction()?;
        for (k, v) in pairs {
            tx.execute(
                "INSERT INTO settings (key, value) VALUES (?1, ?2) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                params![k, v],
            )?;
        }
        tx.commit()?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::SOURCE_MANGADEX;

    fn sample_details(id: &str, title: &str) -> MangaDetails {
        MangaDetails {
            source_type: SOURCE_MANGADEX.to_string(),
            source_id: SOURCE_MANGADEX.to_string(),
            source_name: "MangaDex".to_string(),
            remote_id: id.to_string(),
            title: title.to_string(),
            url: format!("https://mangadex.org/title/{id}"),
            description: Some("Test description".to_string()),
            status: Some("ongoing".to_string()),
            authors: vec!["Alice".to_string()],
            artists: vec!["Bob".to_string()],
            cover_url: Some("https://uploads.mangadex.org/covers/x/y.256.jpg".to_string()),
        }
    }

    #[test]
    fn favorites_categories_and_filtering_work() {
        let db = Database::open_in_memory().unwrap();
        let cat_action = db.create_category("Action").unwrap();
        let cat_drama = db.create_category("Drama").unwrap();

        let m1 = db.set_favorite(&sample_details("id-1", "Alpha Blade"), true).unwrap();
        let m2 = db.set_favorite(&sample_details("id-2", "Beta Story"), true).unwrap();
        assert!(m1.favorite);
        assert!(m2.favorite);

        db.set_manga_category(m1.id, cat_action.id, true).unwrap();
        db.set_manga_category(m2.id, cat_drama.id, true).unwrap();

        assert_eq!(db.list_favorites(None, "").unwrap().len(), 2);
        assert_eq!(db.list_favorites(Some(cat_action.id), "").unwrap().len(), 1);
        assert_eq!(db.list_favorites(None, "beta").unwrap()[0].title, "Beta Story");

        db.set_favorite(&sample_details("id-1", "Alpha Blade"), false).unwrap();
        assert_eq!(db.list_favorites(None, "").unwrap().len(), 1);

        db.delete_category(cat_drama.id).unwrap();
        assert_eq!(db.list_categories().unwrap().len(), 1);
    }

    #[test]
    fn reading_progress_clamps_and_persists_completed_state() {
        let db = Database::open_in_memory().unwrap();
        db.save_reading_progress(
            SOURCE_MANGADEX,
            SOURCE_MANGADEX,
            "MangaDex",
            "m-1",
            "Sample",
            "https://mangadex.org/title/m-1",
            None,
            "c-1",
            "Chapter 1",
            99,
            10,
        )
        .unwrap();

        let prog = db.get_chapter_progress(SOURCE_MANGADEX, "m-1", "c-1").unwrap().unwrap();
        assert_eq!(prog.last_page_index, 9);
        assert_eq!(prog.total_pages, 10);
        assert!(prog.completed);

        // Re-reading an earlier page keeps completed = true
        db.save_reading_progress(
            SOURCE_MANGADEX,
            SOURCE_MANGADEX,
            "MangaDex",
            "m-1",
            "Sample",
            "https://mangadex.org/title/m-1",
            None,
            "c-1",
            "Chapter 1",
            2,
            10,
        )
        .unwrap();
        let prog2 = db.get_chapter_progress(SOURCE_MANGADEX, "m-1", "c-1").unwrap().unwrap();
        assert_eq!(prog2.last_page_index, 2);
        assert!(prog2.completed);

        assert_eq!(db.list_history(10).unwrap().len(), 1);
        db.clear_history().unwrap();
        assert!(db.list_history(10).unwrap().is_empty());
    }

    #[test]
    fn settings_round_trip() {
        let db = Database::open_in_memory().unwrap();
        let custom = AppSettings {
            data_saver: false,
            reading_mode: ReadingMode::VerticalScroll,
            suwayomi_url: "http://192.168.1.20:4567".to_string(),
            suwayomi_username: "admin".to_string(),
            suwayomi_password: "secret".to_string(),
            preferred_language: "en".to_string(),
        };
        db.save_settings(&custom).unwrap();
        assert_eq!(db.load_settings().unwrap(), custom);
    }
}
