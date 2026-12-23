//! A small InnerTube client for music.youtube.com: search, browse, next, like.

use std::sync::RwLock;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use rand::Rng;
use reqwest::header::{HeaderMap, HeaderValue};
use serde_json::{json, Value};
use sha1::{Digest, Sha1};

use crate::error::{CoreError, Result};
use crate::model::{SearchFilter, Session};

const ORIGIN: &str = "https://music.youtube.com";
const BASE: &str = "https://music.youtube.com/youtubei/v1";
const CLIENT_NAME: &str = "WEB_REMIX";
const CLIENT_ID: &str = "67";
const CLIENT_VERSION: &str = "1.20251208.03.00";
const USER_AGENT: &str = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15";

pub struct Api {
    http: RwLock<reqwest::Client>,
    session: RwLock<Option<Session>>,
}

impl Api {
    pub fn new() -> Result<Self> {
        Ok(Self { http: RwLock::new(Self::client()?), session: RwLock::new(None) })
    }

    /// A new client has no connections yet; the old one's may lead nowhere after a network change.
    fn client() -> Result<reqwest::Client> {
        let mut headers = HeaderMap::new();
        headers.insert("Origin", HeaderValue::from_static(ORIGIN));
        headers.insert("Referer", HeaderValue::from_static("https://music.youtube.com/"));
        headers.insert("X-Youtube-Client-Name", HeaderValue::from_static(CLIENT_ID));
        headers.insert("X-Youtube-Client-Version", HeaderValue::from_static(CLIENT_VERSION));
        headers.insert("Accept-Language", HeaderValue::from_static("en-US,en;q=0.9"));
        // One shared client keeps its connections open (fetching rule 7).
        let builder = reqwest::Client::builder();
        #[cfg(target_os = "android")]
        let builder = builder.tls_certs_only(
            webpki_root_certs::TLS_SERVER_ROOT_CERTS
                .iter()
                .filter_map(|c| reqwest::Certificate::from_der(c.as_ref()).ok()),
        );
        let http = builder
            .user_agent(USER_AGENT)
            .default_headers(headers)
            .connect_timeout(Duration::from_secs(5))
            .timeout(Duration::from_secs(10))
            .pool_idle_timeout(Duration::from_secs(90))
            .gzip(true)
            .build()
            .map_err(CoreError::internal)?;
        Ok(http)
    }

    pub fn http(&self) -> reqwest::Client {
        self.http.read().unwrap().clone()
    }

    /// Drop every open connection: the network changed, or one just broke.
    pub fn reset(&self) {
        if let Ok(c) = Self::client() {
            *self.http.write().unwrap() = c;
        }
    }

    pub fn session(&self) -> Option<Session> {
        self.session.read().ok().and_then(|s| s.clone())
    }

    pub fn set_session(&self, s: Option<Session>) {
        *self.session.write().unwrap() = s;
    }

    pub fn signed_in(&self) -> bool {
        self.session.read().unwrap().is_some()
    }

    fn context(&self) -> Value {
        json!({
            "client": {
                "clientName": CLIENT_NAME,
                "clientVersion": CLIENT_VERSION,
                "hl": "en",
                "gl": "US",
                "userAgent": USER_AGENT,
            },
            "user": { "lockedSafetyMode": false }
        })
    }

    /// POST an InnerTube endpoint. Reads are tried three times over about two seconds after a
    /// broken connection, a timeout or a server error, on fresh connections: a VPN reconnecting
    /// or a network switch breaks the open ones, and that passes.
    pub async fn post(&self, endpoint: &str, mut body: Value, signed: bool, retry: bool) -> Result<Value> {
        body["context"] = self.context();
        let mut attempt = 0;
        loop {
            match self.post_once(endpoint, &body, signed).await {
                Ok(v) => return Ok(v),
                Err(e) if retry && attempt < 2 && e.retryable() => {
                    attempt += 1;
                    if matches!(e, CoreError::Offline) {
                        self.reset();
                    }
                    let wait = if attempt == 1 { 300..700 } else { 1200..2000 };
                    let ms = rand::rng().random_range(wait);
                    tokio::time::sleep(Duration::from_millis(ms)).await;
                }
                Err(e) => return Err(e),
            }
        }
    }

    async fn post_once(&self, endpoint: &str, body: &Value, signed: bool) -> Result<Value> {
        let url = format!("{BASE}/{endpoint}?prettyPrint=false");
        let mut req = self.http().post(&url).json(body);
        if signed {
            let session = self.session.read().unwrap().clone();
            let Some(s) = session else { return Err(CoreError::SignedOut) };
            let auth = sapisid_hash(&s.cookie).ok_or(CoreError::SignedOut)?;
            req = req
                .header("Cookie", s.cookie)
                .header("Authorization", auth)
                .header("X-Goog-AuthUser", s.auth_user.to_string())
                .header("X-Origin", ORIGIN);
        }
        let resp = req.send().await?;
        let status = resp.status();
        if status.as_u16() == 429 {
            let secs = resp
                .headers()
                .get("retry-after")
                .and_then(|v| v.to_str().ok())
                .and_then(|v| v.parse().ok())
                .unwrap_or(30);
            return Err(CoreError::RateLimited { retry_after_secs: secs });
        }
        if status.as_u16() == 401 || (signed && status.as_u16() == 403) {
            return Err(CoreError::SignedOut);
        }
        if status.as_u16() == 404 {
            return Err(CoreError::NotFound);
        }
        if !status.is_success() {
            return Err(CoreError::Http { status: status.as_u16() });
        }
        let bytes = resp.bytes().await?;
        serde_json::from_slice(&bytes).map_err(|e| CoreError::Parse { detail: e.to_string() })
    }

    pub async fn search(&self, query: &str, filter: SearchFilter) -> Result<Value> {
        let mut body = json!({ "query": query });
        if let Some(p) = search_params(filter) {
            body["params"] = json!(p);
        }
        self.post("search", body, false, true).await
    }

    pub async fn browse(&self, browse_id: &str, signed: bool) -> Result<Value> {
        self.post("browse", json!({ "browseId": browse_id }), signed, true).await
    }

    /// A browse page that needs extra params, such as a mood or genre.
    pub async fn browse_with(&self, browse_id: &str, params: &str, signed: bool) -> Result<Value> {
        self.post("browse", json!({ "browseId": browse_id, "params": params }), signed, true).await
    }

    pub async fn suggestions(&self, input: &str) -> Result<Value> {
        self.post("music/get_search_suggestions", json!({ "input": input }), false, false).await
    }

    pub async fn browse_continuation(&self, token: &str, signed: bool) -> Result<Value> {
        self.post("browse", json!({ "continuation": token }), signed, true).await
    }

    /// The watch queue for a song. With a radio playlist id it returns a radio.
    pub async fn next(&self, video_id: &str, playlist_id: Option<&str>) -> Result<Value> {
        let mut body = json!({
            "videoId": video_id,
            "isAudioOnly": true,
            "enablePersistentPlaylistPanel": true,
            "tunerSettingValue": "AUTOMIX_SETTING_NORMAL",
        });
        if let Some(p) = playlist_id {
            body["playlistId"] = json!(p);
        }
        self.post("next", body, false, true).await
    }

    pub async fn account_menu(&self) -> Result<Value> {
        self.post("account/account_menu", json!({}), true, true).await
    }

    /// Never retried automatically.
    pub async fn set_liked(&self, video_id: &str, liked: bool) -> Result<()> {
        let ep = if liked { "like/like" } else { "like/removelike" };
        self.post(ep, json!({ "target": { "videoId": video_id } }), true, false).await?;
        Ok(())
    }
}

fn search_params(filter: SearchFilter) -> Option<&'static str> {
    // "EgWKAQ" + filter + "AWoMEA4QChADEAQQCRAF", as used by the web client.
    match filter {
        SearchFilter::All => None,
        SearchFilter::Songs => Some("EgWKAQIIAWoMEA4QChADEAQQCRAF"),
        SearchFilter::Albums => Some("EgWKAQIYAWoMEA4QChADEAQQCRAF"),
        SearchFilter::Artists => Some("EgWKAQIgAWoMEA4QChADEAQQCRAF"),
        SearchFilter::Playlists => Some("EgWKAQIoAWoMEA4QChADEAQQCRAF"),
    }
}

/// `SAPISIDHASH <ts>_<sha1(ts SAPISID origin)>`, which the web client sends when signed in.
pub fn sapisid_hash(cookie: &str) -> Option<String> {
    let sapisid = cookie_value(cookie, "SAPISID").or_else(|| cookie_value(cookie, "__Secure-3PAPISID"))?;
    let ts = SystemTime::now().duration_since(UNIX_EPOCH).ok()?.as_secs();
    let mut h = Sha1::new();
    h.update(format!("{ts} {sapisid} {ORIGIN}"));
    Some(format!("SAPISIDHASH {ts}_{}", hex::encode(h.finalize())))
}

fn cookie_value<'a>(cookie: &'a str, name: &str) -> Option<&'a str> {
    cookie.split(';').map(str::trim).find_map(|kv| {
        let (k, v) = kv.split_once('=')?;
        (k == name).then_some(v)
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hash_uses_sapisid() {
        let h = sapisid_hash("A=1; SAPISID=abc/def; B=2").unwrap();
        assert!(h.starts_with("SAPISIDHASH "));
        assert_eq!(h.split('_').nth(1).unwrap().len(), 40);
        assert!(sapisid_hash("A=1").is_none());
    }
}
