pub mod mangadex;
pub mod suwayomi;

use anyhow::{anyhow, Result};
use reqwest::{Client, StatusCode};
use serde_json::Value;
use std::time::Duration;

pub const USER_AGENT: &str = "TachiyomiDNP-Desktop/1.9.5";

pub fn build_http_client() -> Result<Client> {
    Ok(Client::builder()
        .user_agent(USER_AGENT)
        .connect_timeout(Duration::from_secs(10))
        .timeout(Duration::from_secs(30))
        .build()?)
}

pub async fn get_json_with_retry(client: &Client, url: &str) -> Result<Value> {
    let max_attempts = 3usize;
    for attempt in 0..max_attempts {
        let resp = client
            .get(url)
            .header("Accept", "application/json")
            .send()
            .await?;

        let status = resp.status();
        if status.is_success() {
            return Ok(resp.json::<Value>().await?);
        }

        if status == StatusCode::TOO_MANY_REQUESTS && attempt + 1 < max_attempts {
            let retry_after_secs = resp
                .headers()
                .get("retry-after")
                .and_then(|v| v.to_str().ok())
                .and_then(|s| s.parse::<u64>().ok())
                .map(|s| s.clamp(1, 10));
            let wait_secs = retry_after_secs.unwrap_or(1u64 << attempt);
            tokio::time::sleep(Duration::from_secs(wait_secs)).await;
            continue;
        }

        return Err(anyhow!("HTTP {} from {}", status.as_u16(), url));
    }

    Err(anyhow!("Request exhausted retries for {}", url))
}
