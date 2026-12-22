use crate::model::{ChapterInfo, MangaDetails, MangaSummary, ResolvedPage, SOURCE_MANGADEX};
use crate::sources::get_json_with_retry;
use anyhow::{anyhow, ensure, Result};
use reqwest::Client;
use serde_json::Value;

const API_BASE: &str = "https://api.mangadex.org";

#[derive(Clone)]
pub struct MangaDexClient {
    client: Client,
}

impl MangaDexClient {
    pub fn new(client: Client) -> Self {
        Self { client }
    }

    pub async fn search(&self, query: &str) -> Result<Vec<MangaSummary>> {
        let trimmed = query.trim();
        if trimmed.is_empty() {
            return Ok(Vec::new());
        }
        let encoded = urlencoding::encode(trimmed);
        let url = format!(
            "{API_BASE}/manga?title={encoded}&limit=20&contentRating%5B%5D=safe&contentRating%5B%5D=suggestive&includes%5B%5D=cover_art"
        );
        let payload = get_json_with_retry(&self.client, &url).await?;
        Ok(parse_search_results(&payload))
    }

    pub async fn details(&self, manga_id: &str) -> Result<MangaDetails> {
        ensure!(is_uuid(manga_id), "Invalid MangaDex manga ID");
        let url = format!(
            "{API_BASE}/manga/{manga_id}?includes%5B%5D=cover_art&includes%5B%5D=author&includes%5B%5D=artist"
        );
        let payload = get_json_with_retry(&self.client, &url).await?;
        parse_details(manga_id, &payload)
    }

    pub async fn chapters(&self, manga_id: &str, language: &str) -> Result<Vec<ChapterInfo>> {
        ensure!(is_uuid(manga_id), "Invalid MangaDex manga ID");
        let lang = if language.trim().is_empty() {
            "en"
        } else {
            language.trim()
        };
        let encoded_lang = urlencoding::encode(lang);
        let url = format!(
            "{API_BASE}/chapter?manga={manga_id}&limit=100&translatedLanguage%5B%5D={encoded_lang}&order%5Bchapter%5D=asc&order%5Bvolume%5D=asc&includes%5B%5D=scanlation_group"
        );
        let payload = get_json_with_retry(&self.client, &url).await?;
        Ok(parse_chapters(&payload))
    }

    pub async fn resolve_pages(&self, chapter_id: &str, data_saver: bool) -> Result<Vec<ResolvedPage>> {
        ensure!(is_uuid(chapter_id), "Invalid MangaDex chapter ID");
        let url = format!("{API_BASE}/at-home/server/{chapter_id}");
        let payload = get_json_with_retry(&self.client, &url).await?;
        parse_at_home_pages(&payload, data_saver)
    }

    pub async fn fetch_bytes(&self, url: &str) -> Result<Vec<u8>> {
        let resp = self.client.get(url).send().await?;
        if !resp.status().is_success() {
            return Err(anyhow!("Image request failed with HTTP {}", resp.status().as_u16()));
        }
        Ok(resp.bytes().await?.to_vec())
    }
}

pub fn is_uuid(value: &str) -> bool {
    let bytes = value.as_bytes();
    if bytes.len() != 36 {
        return false;
    }
    for (i, &b) in bytes.iter().enumerate() {
        if matches!(i, 8 | 13 | 18 | 23) {
            if b != b'-' {
                return false;
            }
        } else if !b.is_ascii_hexdigit() {
            return false;
        }
    }
    true
}

pub fn localized_value(values: Option<&Value>) -> Option<String> {
    let map = values?.as_object()?;
    if let Some(s) = map.get("en").and_then(Value::as_str) {
        if !s.is_empty() {
            return Some(s.to_string());
        }
    }
    if let Some(s) = map.get("ja-ro").and_then(Value::as_str) {
        if !s.is_empty() {
            return Some(s.to_string());
        }
    }
    map.values()
        .find_map(Value::as_str)
        .filter(|s| !s.is_empty())
        .map(ToString::to_string)
}

fn relationship_names(relationships: &[Value], rel_type: &str) -> Vec<String> {
    relationships
        .iter()
        .filter(|rel| rel.get("type").and_then(Value::as_str) == Some(rel_type))
        .filter_map(|rel| {
            rel.get("attributes")
                .and_then(|a| a.get("name"))
                .and_then(Value::as_str)
                .map(ToString::to_string)
        })
        .collect()
}

fn cover_filename(relationships: &[Value]) -> Option<String> {
    relationships
        .iter()
        .find(|rel| rel.get("type").and_then(Value::as_str) == Some("cover_art"))
        .and_then(|rel| rel.get("attributes"))
        .and_then(|a| a.get("fileName"))
        .and_then(Value::as_str)
        .map(ToString::to_string)
}

pub fn parse_search_results(payload: &Value) -> Vec<MangaSummary> {
    let Some(entries) = payload.get("data").and_then(Value::as_array) else {
        return Vec::new();
    };
    entries
        .iter()
        .filter_map(|item| {
            let manga_id = item.get("id").and_then(Value::as_str)?;
            let attrs = item.get("attributes")?;
            let rels = item
                .get("relationships")
                .and_then(Value::as_array)
                .map(Vec::as_slice)
                .unwrap_or(&[]);
            let cover_url = cover_filename(rels)
                .map(|file| format!("https://uploads.mangadex.org/covers/{manga_id}/{file}.256.jpg"));
            Some(MangaSummary {
                source_type: SOURCE_MANGADEX.to_string(),
                source_id: SOURCE_MANGADEX.to_string(),
                source_name: "MangaDex".to_string(),
                remote_id: manga_id.to_string(),
                title: localized_value(attrs.get("title")).unwrap_or_else(|| "Untitled manga".to_string()),
                url: format!("https://mangadex.org/title/{manga_id}"),
                cover_url,
                description: localized_value(attrs.get("description")),
            })
        })
        .collect()
}

pub fn parse_details(manga_id: &str, payload: &Value) -> Result<MangaDetails> {
    let item = payload
        .get("data")
        .ok_or_else(|| anyhow!("MangaDex response missing 'data'"))?;
    let attrs = item
        .get("attributes")
        .ok_or_else(|| anyhow!("MangaDex response missing 'attributes'"))?;
    let rels = item
        .get("relationships")
        .and_then(Value::as_array)
        .map(Vec::as_slice)
        .unwrap_or(&[]);

    Ok(MangaDetails {
        source_type: SOURCE_MANGADEX.to_string(),
        source_id: SOURCE_MANGADEX.to_string(),
        source_name: "MangaDex".to_string(),
        remote_id: manga_id.to_string(),
        title: localized_value(attrs.get("title")).unwrap_or_else(|| "Untitled manga".to_string()),
        url: format!("https://mangadex.org/title/{manga_id}"),
        description: localized_value(attrs.get("description")),
        status: attrs.get("status").and_then(Value::as_str).map(ToString::to_string),
        authors: relationship_names(rels, "author"),
        artists: relationship_names(rels, "artist"),
        cover_url: cover_filename(rels)
            .map(|file| format!("https://uploads.mangadex.org/covers/{manga_id}/{file}.512.jpg")),
    })
}

pub fn parse_chapters(payload: &Value) -> Vec<ChapterInfo> {
    let Some(entries) = payload.get("data").and_then(Value::as_array) else {
        return Vec::new();
    };
    entries
        .iter()
        .filter_map(|item| {
            let id = item.get("id").and_then(Value::as_str)?;
            let attrs = item.get("attributes")?;
            let rels = item
                .get("relationships")
                .and_then(Value::as_array)
                .map(Vec::as_slice)
                .unwrap_or(&[]);
            let scanlator = relationship_names(rels, "scanlation_group").into_iter().next();
            Some(ChapterInfo {
                remote_id: id.to_string(),
                title: attrs
                    .get("title")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .to_string(),
                chapter_number: attrs.get("chapter").and_then(Value::as_str).map(ToString::to_string),
                volume: attrs.get("volume").and_then(Value::as_str).map(ToString::to_string),
                language: attrs
                    .get("translatedLanguage")
                    .and_then(Value::as_str)
                    .map(ToString::to_string),
                scanlator,
                page_count: attrs.get("pages").and_then(Value::as_u64).map(|p| p as u32),
            })
        })
        .collect()
}

pub fn parse_at_home_pages(payload: &Value, data_saver: bool) -> Result<Vec<ResolvedPage>> {
    let base_url = payload
        .get("baseUrl")
        .and_then(Value::as_str)
        .ok_or_else(|| anyhow!("MangaDex@Home response missing baseUrl"))?
        .trim_end_matches('/');
    let chapter = payload
        .get("chapter")
        .ok_or_else(|| anyhow!("MangaDex@Home response missing chapter"))?;
    let hash = chapter
        .get("hash")
        .and_then(Value::as_str)
        .ok_or_else(|| anyhow!("MangaDex@Home response missing chapter hash"))?;

    let (segment, field) = if data_saver {
        ("data-saver", "dataSaver")
    } else {
        ("data", "data")
    };
    let files = chapter
        .get(field)
        .and_then(Value::as_array)
        .ok_or_else(|| anyhow!("MangaDex@Home response missing {field} list"))?;

    Ok(files
        .iter()
        .enumerate()
        .filter_map(|(idx, f)| {
            let name = f.as_str()?;
            Some(ResolvedPage {
                index: idx,
                url: format!("{base_url}/{segment}/{hash}/{name}"),
            })
        })
        .collect())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn uuid_validation_works() {
        assert!(is_uuid("a1b2c3d4-e5f6-4789-abcd-0123456789ef"));
        assert!(is_uuid("A1B2C3D4-E5F6-4789-ABCD-0123456789EF"));
        assert!(!is_uuid("not-a-uuid"));
        assert!(!is_uuid("a1b2c3d4-e5f6-4789-abcd-0123456789ef/x"));
        assert!(!is_uuid(""));
    }

    #[test]
    fn localized_value_fallback_order() {
        let with_en = json!({"ja": "日本語", "ja-ro": "Nihongo", "en": "English"});
        assert_eq!(localized_value(Some(&with_en)).as_deref(), Some("English"));

        let with_jaro = json!({"ja": "日本語", "ja-ro": "Nihongo"});
        assert_eq!(localized_value(Some(&with_jaro)).as_deref(), Some("Nihongo"));

        let with_other = json!({"fr": "Titre"});
        assert_eq!(localized_value(Some(&with_other)).as_deref(), Some("Titre"));

        assert_eq!(localized_value(None), None);
    }

    #[test]
    fn parses_search_details_chapters_and_pages() {
        let search_payload = json!({
            "data": [{
                "id": "12345678-1234-1234-1234-1234567890ab",
                "attributes": {
                    "title": {"en": "Sample Manga"},
                    "description": {"en": "Desc"}
                },
                "relationships": [{
                    "type": "cover_art",
                    "attributes": {"fileName": "cover.jpg"}
                }]
            }]
        });
        let results = parse_search_results(&search_payload);
        assert_eq!(results.len(), 1);
        assert_eq!(results[0].title, "Sample Manga");
        assert!(results[0].cover_url.as_deref().unwrap().ends_with("cover.jpg.256.jpg"));

        let details_payload = json!({
            "data": {
                "attributes": {
                    "title": {"ja-ro": "Test Title"},
                    "description": {"en": "Story"},
                    "status": "ongoing"
                },
                "relationships": [
                    {"type": "author", "attributes": {"name": "Alice"}},
                    {"type": "artist", "attributes": {"name": "Bob"}},
                    {"type": "cover_art", "attributes": {"fileName": "c.png"}}
                ]
            }
        });
        let details = parse_details("12345678-1234-1234-1234-1234567890ab", &details_payload).unwrap();
        assert_eq!(details.authors, vec!["Alice"]);
        assert_eq!(details.artists, vec!["Bob"]);
        assert_eq!(details.status.as_deref(), Some("ongoing"));

        let chapters_payload = json!({
            "data": [{
                "id": "ch-1",
                "attributes": {
                    "title": "Start",
                    "chapter": "1",
                    "volume": "1",
                    "translatedLanguage": "en",
                    "pages": 18
                },
                "relationships": [
                    {"type": "scanlation_group", "attributes": {"name": "TeamX"}}
                ]
            }]
        });
        let chapters = parse_chapters(&chapters_payload);
        assert_eq!(chapters.len(), 1);
        assert_eq!(chapters[0].scanlator.as_deref(), Some("TeamX"));
        assert_eq!(chapters[0].page_count, Some(18));

        let at_home = json!({
            "baseUrl": "https://cdn.example/",
            "chapter": {
                "hash": "abc123",
                "data": ["1.png", "2.png"],
                "dataSaver": ["1.webp", "2.webp"]
            }
        });
        let saver = parse_at_home_pages(&at_home, true).unwrap();
        assert_eq!(saver[0].url, "https://cdn.example/data-saver/abc123/1.webp");
        let full = parse_at_home_pages(&at_home, false).unwrap();
        assert_eq!(full[1].url, "https://cdn.example/data/abc123/2.png");
    }
}
