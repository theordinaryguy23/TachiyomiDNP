use crate::model::{ChapterInfo, MangaDetails, MangaSummary, ResolvedPage, SuwayomiSource, SOURCE_SUWAYOMI};
use anyhow::{anyhow, ensure, Result};
use reqwest::Client;
use serde_json::{json, Value};

#[derive(Clone)]
pub struct SuwayomiClient {
    client: Client,
    base_url: String,
    username: Option<String>,
    password: Option<String>,
}

impl SuwayomiClient {
    pub fn new(client: Client, base_url: &str, username: &str, password: &str) -> Self {
        let user = username.trim();
        Self {
            client,
            base_url: normalize_base_url(base_url),
            username: (!user.is_empty()).then(|| user.to_string()),
            password: (!password.is_empty()).then(|| password.to_string()),
        }
    }

    fn apply_auth(&self, req: reqwest::RequestBuilder) -> reqwest::RequestBuilder {
        match &self.username {
            Some(user) => req.basic_auth(user, self.password.as_deref()),
            None => req,
        }
    }

    async fn graphql(&self, query: &str, variables: Value) -> Result<Value> {
        ensure!(!self.base_url.is_empty(), "Suwayomi server URL is empty");
        let url = format!("{}/api/graphql", self.base_url);
        let body = json!({ "query": query, "variables": variables });
        let req = self
            .apply_auth(self.client.post(&url))
            .header("Accept", "application/json")
            .json(&body);
        let resp = req.send().await?;
        let status = resp.status();
        if !status.is_success() {
            return Err(anyhow!("Suwayomi server returned HTTP {}", status.as_u16()));
        }
        let payload: Value = resp.json().await?;
        if let Some(errors) = payload.get("errors").and_then(Value::as_array) {
            if let Some(msg) = errors.first().and_then(|e| e.get("message")).and_then(Value::as_str) {
                return Err(anyhow!("Suwayomi GraphQL error: {msg}"));
            }
        }
        payload
            .get("data")
            .cloned()
            .ok_or_else(|| anyhow!("Suwayomi response missing 'data'"))
    }

    pub async fn list_sources(&self) -> Result<Vec<SuwayomiSource>> {
        let query = r#"
            query ListSources {
              sources {
                nodes {
                  id
                  displayName
                  lang
                }
              }
            }
        "#;
        let data = self.graphql(query, json!({})).await?;
        Ok(parse_sources(&data))
    }

    pub async fn search(&self, source_id: &str, source_name: &str, query_text: &str) -> Result<Vec<MangaSummary>> {
        let query = r#"
            mutation SearchSource($input: FetchSourceMangaInput!) {
              fetchSourceManga(input: $input) {
                mangas {
                  id
                  title
                  url
                  thumbnailUrl
                  description
                }
              }
            }
        "#;
        let vars = json!({
            "input": {
                "source": source_id,
                "type": "SEARCH",
                "page": 1,
                "query": query_text.trim(),
            }
        });
        let data = self.graphql(query, vars).await?;
        Ok(parse_search_results(&self.base_url, source_id, source_name, &data))
    }

    pub async fn details(&self, manga_id: &str, source_id: &str, source_name: &str) -> Result<MangaDetails> {
        let id_num: i64 = manga_id
            .parse()
            .map_err(|_| anyhow!("Invalid Suwayomi manga ID: {manga_id}"))?;
        let query = r#"
            mutation FetchManga($input: FetchMangaInput!) {
              fetchManga(input: $input) {
                manga {
                  id
                  title
                  url
                  realUrl
                  description
                  status
                  author
                  artist
                  thumbnailUrl
                }
              }
            }
        "#;
        let data = self.graphql(query, json!({"input": {"id": id_num}})).await?;
        parse_details(&self.base_url, source_id, source_name, &data)
    }

    pub async fn chapters(&self, manga_id: &str) -> Result<Vec<ChapterInfo>> {
        let id_num: i64 = manga_id
            .parse()
            .map_err(|_| anyhow!("Invalid Suwayomi manga ID: {manga_id}"))?;
        let query = r#"
            mutation FetchChapters($input: FetchChaptersInput!) {
              fetchChapters(input: $input) {
                chapters {
                  id
                  name
                  chapterNumber
                  scanlator
                  pageCount
                }
              }
            }
        "#;
        let data = self
            .graphql(query, json!({"input": {"mangaId": id_num}}))
            .await?;
        Ok(parse_chapters(&data))
    }

    pub async fn resolve_pages(&self, chapter_id: &str) -> Result<Vec<ResolvedPage>> {
        let id_num: i64 = chapter_id
            .parse()
            .map_err(|_| anyhow!("Invalid Suwayomi chapter ID: {chapter_id}"))?;
        let query = r#"
            mutation FetchPages($input: FetchChapterPagesInput!) {
              fetchChapterPages(input: $input) {
                pages
              }
            }
        "#;
        let data = self
            .graphql(query, json!({"input": {"chapterId": id_num}}))
            .await?;
        parse_pages(&self.base_url, &data)
    }

    pub async fn fetch_bytes(&self, url: &str) -> Result<Vec<u8>> {
        let resp = self.apply_auth(self.client.get(url)).send().await?;
        if !resp.status().is_success() {
            return Err(anyhow!("Suwayomi image HTTP {}", resp.status().as_u16()));
        }
        Ok(resp.bytes().await?.to_vec())
    }
}

pub fn normalize_base_url(url: &str) -> String {
    url.trim().trim_end_matches('/').to_string()
}

pub fn absolutize_url(base_url: &str, path_or_url: &str) -> String {
    if path_or_url.starts_with("http://") || path_or_url.starts_with("https://") {
        path_or_url.to_string()
    } else {
        format!(
            "{}/{}",
            base_url.trim_end_matches('/'),
            path_or_url.trim_start_matches('/')
        )
    }
}

pub fn parse_sources(data: &Value) -> Vec<SuwayomiSource> {
    let Some(nodes) = data
        .get("sources")
        .and_then(|s| s.get("nodes"))
        .and_then(Value::as_array)
    else {
        return Vec::new();
    };
    nodes
        .iter()
        .filter_map(|node| {
            let id = match node.get("id")? {
                Value::String(s) => s.clone(),
                Value::Number(n) => n.to_string(),
                _ => return None,
            };
            let name = node
                .get("displayName")
                .and_then(Value::as_str)
                .unwrap_or("Unknown source")
                .to_string();
            let lang = node
                .get("lang")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_string();
            Some(SuwayomiSource { id, name, lang })
        })
        .collect()
}

pub fn parse_search_results(
    base_url: &str,
    source_id: &str,
    source_name: &str,
    data: &Value,
) -> Vec<MangaSummary> {
    let Some(mangas) = data
        .get("fetchSourceManga")
        .and_then(|f| f.get("mangas"))
        .and_then(Value::as_array)
    else {
        return Vec::new();
    };
    mangas
        .iter()
        .filter_map(|m| {
            let id = m.get("id").and_then(Value::as_i64)?.to_string();
            let title = m
                .get("title")
                .and_then(Value::as_str)
                .unwrap_or("Untitled")
                .to_string();
            let raw_url = m.get("url").and_then(Value::as_str).unwrap_or("");
            let cover_url = m
                .get("thumbnailUrl")
                .and_then(Value::as_str)
                .filter(|s| !s.is_empty())
                .map(|s| absolutize_url(base_url, s));
            Some(MangaSummary {
                source_type: SOURCE_SUWAYOMI.to_string(),
                source_id: source_id.to_string(),
                source_name: source_name.to_string(),
                remote_id: id,
                title,
                url: absolutize_url(base_url, raw_url),
                cover_url,
                description: m.get("description").and_then(Value::as_str).map(ToString::to_string),
            })
        })
        .collect()
}

pub fn parse_details(
    base_url: &str,
    source_id: &str,
    source_name: &str,
    data: &Value,
) -> Result<MangaDetails> {
    let m = data
        .get("fetchManga")
        .and_then(|f| f.get("manga"))
        .ok_or_else(|| anyhow!("Suwayomi response missing fetchManga.manga"))?;
    let id = m
        .get("id")
        .and_then(Value::as_i64)
        .ok_or_else(|| anyhow!("Suwayomi manga missing numeric id"))?
        .to_string();
    let authors = m
        .get("author")
        .and_then(Value::as_str)
        .filter(|s| !s.trim().is_empty())
        .map(|s| vec![s.trim().to_string()])
        .unwrap_or_default();
    let artists = m
        .get("artist")
        .and_then(Value::as_str)
        .filter(|s| !s.trim().is_empty())
        .map(|s| vec![s.trim().to_string()])
        .unwrap_or_default();
    let url = m
        .get("realUrl")
        .and_then(Value::as_str)
        .or_else(|| m.get("url").and_then(Value::as_str))
        .unwrap_or("");
    let cover_url = m
        .get("thumbnailUrl")
        .and_then(Value::as_str)
        .filter(|s| !s.is_empty())
        .map(|s| absolutize_url(base_url, s));

    Ok(MangaDetails {
        source_type: SOURCE_SUWAYOMI.to_string(),
        source_id: source_id.to_string(),
        source_name: source_name.to_string(),
        remote_id: id,
        title: m
            .get("title")
            .and_then(Value::as_str)
            .unwrap_or("Untitled")
            .to_string(),
        url: absolutize_url(base_url, url),
        description: m.get("description").and_then(Value::as_str).map(ToString::to_string),
        status: m.get("status").and_then(Value::as_str).map(ToString::to_string),
        authors,
        artists,
        cover_url,
    })
}

pub fn parse_chapters(data: &Value) -> Vec<ChapterInfo> {
    let Some(chapters) = data
        .get("fetchChapters")
        .and_then(|f| f.get("chapters"))
        .and_then(Value::as_array)
    else {
        return Vec::new();
    };
    chapters
        .iter()
        .filter_map(|c| {
            let id = c.get("id").and_then(Value::as_i64)?.to_string();
            let title = c.get("name").and_then(Value::as_str).unwrap_or("").to_string();
            let chapter_number = c
                .get("chapterNumber")
                .and_then(Value::as_f64)
                .filter(|n| *n >= 0.0)
                .map(|n| {
                    if n.fract() == 0.0 {
                        format!("{}", n as i64)
                    } else {
                        format!("{n}")
                    }
                });
            Some(ChapterInfo {
                remote_id: id,
                title,
                chapter_number,
                volume: None,
                language: None,
                scanlator: c.get("scanlator").and_then(Value::as_str).map(ToString::to_string),
                page_count: c.get("pageCount").and_then(Value::as_u64).map(|p| p as u32),
            })
        })
        .collect()
}

pub fn parse_pages(base_url: &str, data: &Value) -> Result<Vec<ResolvedPage>> {
    let pages = data
        .get("fetchChapterPages")
        .and_then(|f| f.get("pages"))
        .and_then(Value::as_array)
        .ok_or_else(|| anyhow!("Suwayomi response missing fetchChapterPages.pages"))?;
    Ok(pages
        .iter()
        .enumerate()
        .filter_map(|(idx, p)| {
            let raw = p.as_str()?;
            Some(ResolvedPage {
                index: idx,
                url: absolutize_url(base_url, raw),
            })
        })
        .collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn url_helpers_handle_relative_and_absolute_paths() {
        assert_eq!(normalize_base_url("http://127.0.0.1:4567/// "), "http://127.0.0.1:4567");
        assert_eq!(
            absolutize_url("http://localhost:4567/", "/api/v1/manga/1/thumbnail"),
            "http://localhost:4567/api/v1/manga/1/thumbnail"
        );
        assert_eq!(
            absolutize_url("http://localhost:4567", "https://cdn.example/img.jpg"),
            "https://cdn.example/img.jpg"
        );
    }

    #[test]
    fn parses_suwayomi_sources_chapters_and_pages() {
        let sources_data = json!({
            "sources": {
                "nodes": [
                    {"id": "123", "displayName": "ExampleSource (EN)", "lang": "en"}
                ]
            }
        });
        let sources = parse_sources(&sources_data);
        assert_eq!(sources.len(), 1);
        assert_eq!(sources[0].id, "123");

        let ch_data = json!({
            "fetchChapters": {
                "chapters": [
                    {"id": 9, "name": "Ch. 1 - Pilot", "chapterNumber": 1.0, "scanlator": "Group", "pageCount": 22}
                ]
            }
        });
        let chapters = parse_chapters(&ch_data);
        assert_eq!(chapters.len(), 1);
        assert_eq!(chapters[0].chapter_number.as_deref(), Some("1"));
        assert_eq!(chapters[0].page_count, Some(22));

        let pages_data = json!({
            "fetchChapterPages": {
                "pages": ["/api/v1/manga/1/chapter/9/page/0", "/api/v1/manga/1/chapter/9/page/1"]
            }
        });
        let pages = parse_pages("http://127.0.0.1:4567", &pages_data).unwrap();
        assert_eq!(pages[0].url, "http://127.0.0.1:4567/api/v1/manga/1/chapter/9/page/0");
    }
}
