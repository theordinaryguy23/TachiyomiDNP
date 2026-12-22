use serde::{Deserialize, Serialize};

pub const SOURCE_MANGADEX: &str = "mangadex";
pub const SOURCE_SUWAYOMI: &str = "suwayomi";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum ReadingMode {
    SinglePage,
    VerticalScroll,
}

impl ReadingMode {
    pub fn as_str(&self) -> &'static str {
        match self {
            ReadingMode::SinglePage => "single",
            ReadingMode::VerticalScroll => "vertical",
        }
    }

    pub fn from_db(value: &str) -> Self {
        match value {
            "vertical" => ReadingMode::VerticalScroll,
            _ => ReadingMode::SinglePage,
        }
    }

    pub fn label(&self) -> &'static str {
        match self {
            ReadingMode::SinglePage => "Single page",
            ReadingMode::VerticalScroll => "Vertical scroll",
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct MangaSummary {
    pub source_type: String,
    pub source_id: String,
    pub source_name: String,
    pub remote_id: String,
    pub title: String,
    pub url: String,
    pub cover_url: Option<String>,
    pub description: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct MangaDetails {
    pub source_type: String,
    pub source_id: String,
    pub source_name: String,
    pub remote_id: String,
    pub title: String,
    pub url: String,
    pub description: Option<String>,
    pub status: Option<String>,
    pub authors: Vec<String>,
    pub artists: Vec<String>,
    pub cover_url: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct ChapterInfo {
    pub remote_id: String,
    pub title: String,
    pub chapter_number: Option<String>,
    pub volume: Option<String>,
    pub language: Option<String>,
    pub scanlator: Option<String>,
    pub page_count: Option<u32>,
}

impl ChapterInfo {
    pub fn display_label(&self) -> String {
        let mut parts = Vec::new();
        match &self.chapter_number {
            Some(num) if !num.trim().is_empty() => parts.push(format!("Chapter {}", num.trim())),
            _ => parts.push("Chapter —".to_string()),
        }
        if let Some(vol) = &self.volume {
            if !vol.trim().is_empty() {
                parts.push(format!("Vol. {}", vol.trim()));
            }
        }
        if !self.title.trim().is_empty() {
            parts.push(self.title.trim().to_string());
        }
        if let Some(group) = &self.scanlator {
            if !group.trim().is_empty() {
                parts.push(format!("[{}]", group.trim()));
            }
        }
        parts.join("  •  ")
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct LibraryManga {
    pub id: i64,
    pub source_type: String,
    pub source_id: String,
    pub source_name: String,
    pub remote_id: String,
    pub title: String,
    pub url: String,
    pub cover_url: Option<String>,
    pub description: Option<String>,
    pub status: Option<String>,
    pub authors: String,
    pub artists: String,
    pub favorite: bool,
    pub date_added: i64,
    pub last_read_at: Option<i64>,
    pub category_ids: Vec<i64>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct Category {
    pub id: i64,
    pub name: String,
    pub sort_order: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct ReadingProgress {
    pub source_type: String,
    pub manga_remote_id: String,
    pub chapter_remote_id: String,
    pub manga_title: String,
    pub chapter_label: String,
    pub last_page_index: u32,
    pub total_pages: u32,
    pub completed: bool,
    pub last_read_at: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct HistoryEntry {
    pub source_type: String,
    pub source_id: String,
    pub source_name: String,
    pub manga_remote_id: String,
    pub manga_title: String,
    pub manga_url: String,
    pub cover_url: Option<String>,
    pub chapter_remote_id: String,
    pub chapter_label: String,
    pub last_page_index: u32,
    pub total_pages: u32,
    pub completed: bool,
    pub last_read_at: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct AppSettings {
    pub data_saver: bool,
    pub reading_mode: ReadingMode,
    pub suwayomi_url: String,
    pub suwayomi_username: String,
    pub suwayomi_password: String,
    pub preferred_language: String,
}

impl Default for AppSettings {
    fn default() -> Self {
        Self {
            data_saver: true,
            reading_mode: ReadingMode::SinglePage,
            suwayomi_url: "http://127.0.0.1:4567".to_string(),
            suwayomi_username: String::new(),
            suwayomi_password: String::new(),
            preferred_language: "en".to_string(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct SuwayomiSource {
    pub id: String,
    pub name: String,
    pub lang: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ResolvedPage {
    pub index: usize,
    pub url: String,
}
