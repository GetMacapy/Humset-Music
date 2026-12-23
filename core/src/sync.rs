//! Sync between the Mac and the phone over the home network, with no server in between.
//!
//! The Mac listens on the local network and announces itself over Bonjour; the phone finds
//! it, pairs once with a six-digit code shown on the Mac, and from then on sends one request
//! per sync: its state goes up, the Mac merges it and answers with its own, the phone merges
//! that. Merging is idempotent, so a sync can repeat or fail halfway without harm.
//!
//! What syncs: where playback is (queue and position), listening history, recent searches,
//! and lyrics choices. The Mac's YouTube sign-in goes to a paired phone only when sharing
//! is turned on in the Mac's settings, sealed with that phone's own pairing key; turning
//! sharing off or signing out on the Mac signs the phone out at its next sync.

use std::sync::atomic::Ordering;
use std::sync::Arc;
use std::time::Duration;

use rand::Rng;
use serde::{Deserialize, Serialize};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};

use crate::error::{CoreError, Result};
use crate::model::{Lyrics, Track};
use crate::util::{now, now_ms};
use crate::Shared;

/// Tried first, so the phone can also be pointed at the Mac by address alone.
pub const PORT: u16 = 47853;
const PROTOCOL: u32 = 2;
const PLAYS_SENT: u32 = 300;
const MAX_BODY: usize = 16 << 20;
/// A song paused this recently is still this device's own; the other device's place doesn't
/// replace it. Moving music on purpose (see `link`) always does.
const IN_USE_SECS: i64 = 10 * 60;
const CODE_LIFETIME_SECS: i64 = 10 * 60;
const CODE_ATTEMPTS: u32 = 10;

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct Bundle {
    pub protocol: u32,
    pub device: String,
    pub handoff: Option<HandoffState>,
    pub plays: Vec<(Track, i64)>,
    /// (query, last used or removed at, removed)
    pub searches: Vec<(String, i64, bool)>,
    /// (song, chosen lyrics or None for automatic, changed at)
    pub picks: Vec<(String, Option<Lyrics>, i64)>,
    /// Only from the Mac: its sign-in, if shared. Absent from older versions.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub account: Option<AccountShare>,
}

/// The Mac's answer about its account: `sealed` is the session encrypted for this phone,
/// or None when it isn't shared (or the Mac is signed out), which signs the phone out.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct AccountShare {
    pub sealed: Option<String>,
}

const SEAL_CONTEXT: &[u8] = b"humset account v1";

fn seal_key(token: &str) -> ring::aead::LessSafeKey {
    use sha2::Digest;
    let mut h = sha2::Sha256::new();
    h.update(SEAL_CONTEXT);
    h.update(token.as_bytes());
    let key = ring::aead::UnboundKey::new(&ring::aead::CHACHA20_POLY1305, &h.finalize()).expect("32-byte key");
    ring::aead::LessSafeKey::new(key)
}

/// Encrypts a session for the phone holding `token`: hex of nonce then ciphertext.
pub(crate) fn seal(token: &str, session: &crate::model::Session) -> Option<String> {
    let mut data = serde_json::to_vec(session).ok()?;
    let nonce_bytes: [u8; 12] = rand::rng().random();
    let nonce = ring::aead::Nonce::assume_unique_for_key(nonce_bytes);
    seal_key(token).seal_in_place_append_tag(nonce, ring::aead::Aad::from(SEAL_CONTEXT), &mut data).ok()?;
    let mut out = nonce_bytes.to_vec();
    out.extend(data);
    Some(hex::encode(out))
}

pub(crate) fn open(token: &str, sealed: &str) -> Option<crate::model::Session> {
    let bytes = hex::decode(sealed).ok()?;
    if bytes.len() < 12 + 16 {
        return None;
    }
    let (n, rest) = bytes.split_at(12);
    let nonce = ring::aead::Nonce::assume_unique_for_key(n.try_into().ok()?);
    let mut data = rest.to_vec();
    let plain = seal_key(token).open_in_place(nonce, ring::aead::Aad::from(SEAL_CONTEXT), &mut data).ok()?;
    serde_json::from_slice(plain).ok()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HandoffState {
    /// The queue as stored (crate::queue::Queue as JSON).
    pub queue: String,
    pub position: f64,
    pub updated_ms: i64,
    pub device: String,
}

#[derive(Debug, Default, PartialEq)]
pub struct Merged {
    pub plays: usize,
    pub searches: usize,
    pub picks: usize,
    pub handoff: bool,
}

impl Merged {
    pub fn any(&self) -> bool {
        self.plays + self.searches + self.picks > 0 || self.handoff
    }
}

impl Shared {
    /// On the phone: take the Mac's shared sign-in, or sign out if it stopped sharing.
    /// Only a sign-in that came from the Mac is ever removed here.
    pub(crate) fn adopt_account(&self, token: &str, sealed: Option<&str>) {
        let had = self.store.get("sync.account").ok().flatten();
        if self.own_account() {
            // Signed in on the phone itself: keep the Mac's only for after a sign-out here.
            if sealed.is_none() || sealed.is_some_and(|s| open(token, s).is_some()) {
                let _ = self.store.set("sync.account", sealed);
            }
            return;
        }
        match sealed.and_then(|s| open(token, s).map(|sess| (s, sess))) {
            Some((s, session)) => {
                if had.as_deref() != Some(s) {
                    let _ = self.store.set("sync.account", Some(s));
                    if self.api.session() != Some(session.clone()) {
                        self.api.set_session(Some(session));
                        self.generation.fetch_add(1, Ordering::SeqCst);
                    }
                }
            }
            None => {
                if had.is_some() {
                    let _ = self.store.set("sync.account", None);
                    self.api.set_session(None);
                    self.forget_account_pages();
                    self.generation.fetch_add(1, Ordering::SeqCst);
                }
            }
        }
    }

    /// Someone signed in on this phone, rather than through the Mac.
    pub(crate) fn own_account(&self) -> bool {
        self.store.get("account.own").ok().flatten().is_some()
    }

    /// What belonged to whoever was signed in.
    pub(crate) fn forget_account_pages(&self) {
        for k in ["liked", "lib-playlists", "lib-albums", "home"] {
            let _ = self.store.drop_page(k);
        }
    }

    /// At launch on the phone: sign back in with the account the Mac shared last time.
    pub(crate) fn restore_account(&self) {
        if self.own_account() {
            return;
        }
        let (Ok(Some(token)), Ok(Some(sealed))) = (self.store.get("sync.token"), self.store.get("sync.account")) else {
            return;
        };
        if let Some(session) = open(&token, &sealed) {
            self.api.set_session(Some(session));
        }
    }

    pub(crate) fn bundle(&self) -> Bundle {
        Bundle {
            protocol: PROTOCOL,
            device: self.device.clone(),
            handoff: self.store.handoff().ok().flatten().map(|(queue, position, updated_ms, device)| HandoffState {
                queue,
                position,
                updated_ms,
                device,
            }),
            plays: self.store.recent_plays(PLAYS_SENT).unwrap_or_default(),
            searches: self.store.search_rows().unwrap_or_default(),
            picks: self.store.pick_rows().unwrap_or_default(),
            account: None,
        }
    }

    /// Take in another device's state. Newer wins for each search, lyrics choice and the
    /// handoff; plays are added up. A device that is playing keeps its own queue.
    pub(crate) fn merge(&self, b: Bundle) -> Merged {
        let n = now();
        let mut m = Merged { plays: self.store.add_plays(&b.plays, n).unwrap_or(0), ..Default::default() };
        for (q, at, deleted) in &b.searches {
            if self.store.put_search(q, *at, *deleted).unwrap_or(false) {
                m.searches += 1;
            }
        }
        for (id, l, at) in &b.picks {
            if self.store.put_pick(id, l.as_ref(), *at).unwrap_or(false) {
                m.picks += 1;
            }
        }
        if let Some(h) = b.handoff {
            let newer = match self.store.handoff().ok().flatten() {
                Some((_, _, mine, _)) => h.updated_ms > mine,
                None => true,
            };
            let in_use = self.playing.load(Ordering::Relaxed) || n - self.last_active.load(Ordering::Relaxed) < IN_USE_SECS;
            if newer && !in_use {
                if let Ok(q) = serde_json::from_str::<crate::queue::Queue>(&h.queue) {
                    {
                        let mut mine = self.queue.lock().unwrap();
                        *mine = q;
                        let _ = self.store.save_queue(&mine, n);
                    }
                    let _ = self.store.put_handoff(&h.queue, h.position, h.updated_ms, &h.device);
                    self.prepare_current();
                    m.handoff = true;
                }
            }
        }
        if m.any() {
            self.generation.fetch_add(1, Ordering::Relaxed);
        }
        if m.handoff {
            self.handoff_generation.fetch_add(1, Ordering::Relaxed);
        }
        m
    }

    /// Save where playback is, so another device can pick up from here.
    pub(crate) fn note_handoff(&self, position: f64) {
        let json = {
            let q = self.queue.lock().unwrap();
            serde_json::to_string(&*q).unwrap_or_default()
        };
        let _ = self.store.put_handoff(&json, position.max(0.0), now_ms(), &self.device);
    }

    fn note_sync(&self, peer: &str, err: Option<String>) {
        *self.last_sync.lock().unwrap() = Some((now(), peer.to_string(), err));
    }

    // ----- pairing (Mac side) -----

    pub(crate) fn new_pairing_code(&self) -> (String, i64) {
        let code = format!("{:06}", rand::rng().random_range(0..1_000_000));
        let expires = now() + CODE_LIFETIME_SECS;
        *self.pairing.lock().unwrap() = Some((code.clone(), expires, 0));
        (code, expires)
    }

    fn check_code(&self, given: &str) -> bool {
        let mut p = self.pairing.lock().unwrap();
        let Some((code, expires, tries)) = p.as_mut() else { return false };
        if now() > *expires || *tries >= CODE_ATTEMPTS {
            *p = None;
            return false;
        }
        if given.trim() == code {
            *p = None;
            return true;
        }
        *tries += 1;
        false
    }
}

// ----- the Mac's side: a tiny HTTP server -----

pub(crate) async fn serve(sh: Arc<Shared>, listener: TcpListener) {
    loop {
        let Ok((stream, _)) = listener.accept().await else {
            tokio::time::sleep(Duration::from_millis(200)).await;
            continue;
        };
        let sh = sh.clone();
        tokio::spawn(async move {
            // A request is over in seconds; a live link stays open.
            if let Ok(Some(link)) = tokio::time::timeout(Duration::from_secs(30), handle(sh.clone(), stream)).await {
                crate::link::serve(&sh, link).await;
            }
        });
    }
}

struct Request {
    method: String,
    path: String,
    token: Option<String>,
    link: Option<String>,
    body: Vec<u8>,
}

async fn read_request(s: &mut TcpStream) -> Option<Request> {
    let mut buf = Vec::with_capacity(4096);
    let mut chunk = [0u8; 8192];
    let head_end = loop {
        let n = s.read(&mut chunk).await.ok()?;
        if n == 0 {
            return None;
        }
        buf.extend_from_slice(&chunk[..n]);
        if let Some(i) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
            break i;
        }
        if buf.len() > 32 * 1024 {
            return None;
        }
    };
    let head = String::from_utf8_lossy(&buf[..head_end]).to_string();
    let mut lines = head.split("\r\n");
    let mut first = lines.next()?.split_whitespace();
    let (method, path) = (first.next()?.to_string(), first.next()?.to_string());
    let mut len = 0usize;
    let (mut token, mut link) = (None, None);
    for l in lines {
        let Some((k, v)) = l.split_once(':') else { continue };
        match k.trim().to_ascii_lowercase().as_str() {
            "content-length" => len = v.trim().parse().ok()?,
            "authorization" => token = v.trim().strip_prefix("Bearer ").map(|t| t.trim().to_string()),
            "x-humset-link" => link = Some(v.trim().to_string()),
            _ => {}
        }
    }
    if len > MAX_BODY {
        return None;
    }
    let mut body = buf[head_end + 4..].to_vec();
    while body.len() < len {
        let n = s.read(&mut chunk).await.ok()?;
        if n == 0 {
            return None;
        }
        body.extend_from_slice(&chunk[..n]);
    }
    body.truncate(len);
    Some(Request { method, path, token, link, body })
}

async fn respond(s: &mut TcpStream, status: u16, body: &serde_json::Value) {
    let text = body.to_string();
    let reason = match status {
        200 => "OK",
        400 => "Bad Request",
        401 => "Unauthorized",
        403 => "Forbidden",
        _ => "Not Found",
    };
    let head = format!(
        "HTTP/1.1 {status} {reason}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        text.len()
    );
    let _ = s.write_all(head.as_bytes()).await;
    let _ = s.write_all(text.as_bytes()).await;
    let _ = s.shutdown().await;
}

async fn handle(sh: Arc<Shared>, mut s: TcpStream) -> Option<crate::link::Upgrade> {
    let req = read_request(&mut s).await?;
    if let ("/link", Some(ask)) = (req.path.as_str(), &req.link) {
        return crate::link::accept(&sh, s, ask).await;
    }
    answer(sh, s, req).await;
    None
}

async fn answer(sh: Arc<Shared>, mut s: TcpStream, req: Request) {
    let json = |v: serde_json::Value| v;
    match (req.method.as_str(), req.path.as_str()) {
        ("GET", "/hello") => {
            respond(&mut s, 200, &json(serde_json::json!({ "app": "humset", "name": sh.device, "protocol": PROTOCOL }))).await
        }
        ("POST", "/pair") => {
            #[derive(Deserialize)]
            struct Ask {
                code: String,
                name: String,
                #[serde(default)]
                protocol: u32,
            }
            let Ok(ask) = serde_json::from_slice::<Ask>(&req.body) else {
                return respond(&mut s, 400, &serde_json::json!({ "error": "bad request" })).await;
            };
            if ask.protocol != PROTOCOL {
                return respond(&mut s, 409, &serde_json::json!({ "error": "Pair with the current Humset Music app on both devices." })).await;
            }
            if !sh.check_code(&ask.code) {
                return respond(&mut s, 403, &serde_json::json!({ "error": "That code is wrong or has expired. Show a new one on the Mac." })).await;
            }
            let token: String = hex::encode(rand::rng().random::<[u8; 32]>());
            let _ = sh.store.add_peer(&token, ask.name.trim(), now());
            sh.note_sync(ask.name.trim(), None);
            respond(&mut s, 200, &serde_json::json!({ "token": token, "name": sh.device, "protocol": PROTOCOL })).await
        }
        ("POST", "/sync") => {
            let peer = req.token.as_deref().and_then(|t| sh.store.peer(t, now()).ok().flatten());
            let Some(peer) = peer else {
                return respond(&mut s, 401, &serde_json::json!({ "error": "This device isn't paired any more. Pair it again." })).await;
            };
            let Ok(b) = serde_json::from_slice::<Bundle>(&req.body) else {
                return respond(&mut s, 400, &serde_json::json!({ "error": "bad sync data" })).await;
            };
            if b.protocol != PROTOCOL {
                return respond(&mut s, 409, &serde_json::json!({ "error": "Sync requires the same Humset Music protocol on both devices." })).await;
            }
            sh.merge(b);
            sh.note_sync(&peer, None);
            let mut out = sh.bundle();
            let token = req.token.as_deref().unwrap_or_default();
            let shared = sh.store.get("sync.share_account").ok().flatten().as_deref() == Some("1");
            let session = if shared { sh.api.session() } else { None };
            out.account = Some(AccountShare { sealed: session.and_then(|s| seal(token, &s)) });
            let mine = serde_json::to_value(out).unwrap_or_default();
            respond(&mut s, 200, &mine).await
        }
        _ => respond(&mut s, 404, &serde_json::json!({ "error": "not found" })).await,
    }
}

// ----- the phone's side -----

fn base(host: &str, port: u16) -> String {
    if host.contains(':') && !host.starts_with('[') {
        format!("http://[{host}]:{port}")
    } else {
        format!("http://{host}:{port}")
    }
}

fn sync_err(e: impl std::fmt::Display) -> CoreError {
    CoreError::Sync { detail: e.to_string() }
}

/// Network failures on the home network read better as "can't reach the Mac".
fn unreachable(e: CoreError, peer: &str) -> CoreError {
    match e {
        CoreError::Offline | CoreError::Timeout => {
            sync_err(format!("Couldn't reach {peer}. Check that Humset Music is open on it and both are on the same Wi-Fi."))
        }
        other => other,
    }
}

/// Pair with the Mac using the code it shows. Returns the Mac's name.
pub(crate) async fn pair(sh: &Shared, host: &str, port: u16, code: &str) -> Result<String> {
    let r = sh
        .api
        .http()
        .post(format!("{}/pair", base(host, port)))
        .json(&serde_json::json!({ "code": code, "name": sh.device, "protocol": PROTOCOL }))
        .timeout(Duration::from_secs(8))
        .send()
        .await
        .map_err(|e| unreachable(e.into(), "the Mac"))?;
    let status = r.status().as_u16();
    let v: serde_json::Value = r.json().await.unwrap_or_default();
    if status != 200 {
        let msg = v.get("error").and_then(|e| e.as_str()).unwrap_or("pairing failed").to_string();
        return Err(sync_err(msg));
    }
    if v.get("protocol").and_then(serde_json::Value::as_u64) != Some(u64::from(PROTOCOL)) {
        return Err(sync_err("Pair with the current Humset Music app on both devices."));
    }
    let token = v.get("token").and_then(|t| t.as_str()).ok_or_else(|| sync_err("the Mac sent no token"))?;
    let name = v.get("name").and_then(|t| t.as_str()).unwrap_or("Mac").to_string();
    sh.store.set("sync.token", Some(token))?;
    sh.store.set("sync.peer", Some(&name))?;
    sh.store.set("sync.host", Some(host))?;
    sh.store.set("sync.port", Some(&port.to_string()))?;
    sh.note_sync(&name, None);
    Ok(name)
}

/// One round trip with the paired Mac.
pub(crate) async fn sync_now(sh: &Shared) -> Result<Merged> {
    let token = sh.store.get("sync.token")?.ok_or_else(|| sync_err("not paired with a Mac yet"))?;
    let host = sh.store.get("sync.host")?.ok_or_else(|| sync_err("the Mac's address isn't known yet"))?;
    let port: u16 = sh.store.get("sync.port")?.and_then(|p| p.parse().ok()).unwrap_or(PORT);
    let peer = sh.store.get("sync.peer")?.unwrap_or_else(|| "Mac".into());
    let result = async {
        let r = sh
            .api
            .http()
            .post(format!("{}/sync", base(&host, port)))
            .bearer_auth(&token)
            .json(&sh.bundle())
            .timeout(Duration::from_secs(15))
            .send()
            .await
            .map_err(|e| unreachable(e.into(), &peer))?;
        if r.status().as_u16() == 401 {
            sh.store.set("sync.token", None)?;
            return Err(sync_err("The Mac no longer knows this phone. Pair again."));
        }
        if !r.status().is_success() {
            return Err(CoreError::Http { status: r.status().as_u16() });
        }
        let mut b: Bundle = r.json().await.map_err(sync_err)?;
        if b.protocol != PROTOCOL {
            return Err(sync_err("Sync requires the same Humset Music protocol on both devices."));
        }
        let account = b.account.take();
        let merged = sh.merge(b);
        if let Some(a) = account {
            sh.adopt_account(&token, a.sealed.as_deref());
        }
        Ok(merged)
    }
    .await;
    sh.note_sync(&peer, result.as_ref().err().map(|e| e.to_string()));
    result
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{QueueAction, Track};

    fn track(id: &str) -> Track {
        Track {
            id: id.into(),
            title: id.into(),
            artists: vec![],
            album: None,
            duration_secs: Some(100),
            thumbnail: None,
            explicit: false,
            unavailable: false,
            catalog_audio: None,
        }
    }

    #[test]
    fn sealed_account_opens_only_with_its_token() {
        let s = crate::model::Session { cookie: "SAPISID=abc; other=1".into(), auth_user: 0 };
        let sealed = seal("token-a", &s).unwrap();
        assert_eq!(open("token-a", &sealed), Some(s.clone()));
        assert_eq!(open("token-b", &sealed), None);
        assert!(!sealed.contains("SAPISID"));

        let phone = Shared::for_tests("Phone");
        phone.store.set("sync.token", Some("token-a")).unwrap();
        phone.adopt_account("token-a", Some(&sealed));
        assert_eq!(phone.api.session(), Some(s));
        // The Mac stopped sharing: the phone signs out.
        phone.adopt_account("token-a", None);
        assert_eq!(phone.api.session(), None);

        // Signed in on the phone itself: nothing the Mac does changes that.
        let own = crate::model::Session { cookie: "SAPISID=own".into(), auth_user: 0 };
        phone.store.set("account.own", Some("1")).unwrap();
        phone.api.set_session(Some(own.clone()));
        phone.adopt_account("token-a", Some(&sealed));
        assert_eq!(phone.api.session(), Some(own.clone()));
        phone.restore_account();
        assert_eq!(phone.api.session(), Some(own.clone()));
        phone.adopt_account("token-a", None);
        assert_eq!(phone.api.session(), Some(own));
    }

    #[test]
    fn two_devices_converge() {
        let mac = Shared::for_tests("Mac");
        let phone = Shared::for_tests("Phone");

        mac.store.record_play(&track("a"), 100).unwrap();
        phone.store.record_play(&track("b"), 200).unwrap();
        mac.store.put_search("punjabi", 10, false).unwrap();
        phone.store.put_search("Punjabi", 20, true).unwrap(); // removed later on the phone
        phone.store.put_search("diljit", 30, false).unwrap();
        let l = Lyrics { synced: true, lines: vec![], source: "LRCLIB".into() };
        mac.store.put_pick("a", Some(&l), 50).unwrap();

        {
            let mut q = phone.queue.lock().unwrap();
            q.apply(QueueAction::Replace { tracks: vec![track("x"), track("y")], start: 1 });
        }
        phone.note_handoff(42.0);

        // The phone syncs: its bundle goes up, the Mac's comes back.
        let up = phone.bundle();
        let m1 = mac.merge(up);
        assert!(m1.handoff);
        let down = mac.bundle();
        let m2 = phone.merge(down);
        assert!(!m2.handoff, "the phone's own handoff must not come back as new");

        for s in [&mac, &phone] {
            assert_eq!(s.store.history(10).unwrap().len(), 2);
            assert_eq!(s.store.recent_searches(10).unwrap(), vec!["diljit".to_string()]);
            assert_eq!(s.store.lyrics("a").unwrap().map(|x| x.2), Some(true));
            let snap = s.queue.lock().unwrap().snapshot();
            assert_eq!(snap.entries.len(), 2);
            assert_eq!(snap.current, Some(1));
            assert_eq!(s.store.handoff().unwrap().unwrap().1, 42.0);
        }

        // Syncing again changes nothing.
        assert!(!mac.merge(phone.bundle()).any());
        assert!(!phone.merge(mac.bundle()).any());
    }

    #[test]
    fn playing_device_keeps_its_queue() {
        let mac = Shared::for_tests("Mac");
        let phone = Shared::for_tests("Phone");
        phone.queue.lock().unwrap().apply(QueueAction::Replace { tracks: vec![track("x")], start: 0 });
        phone.note_handoff(5.0);
        mac.playing.store(true, Ordering::Relaxed);
        assert!(!mac.merge(phone.bundle()).handoff);
        assert!(mac.queue.lock().unwrap().snapshot().entries.is_empty());
        // Just paused: still its own. Long after, the other device's place is taken over.
        mac.playing.store(false, Ordering::Relaxed);
        mac.last_active.store(now() - 30, Ordering::Relaxed);
        assert!(!mac.merge(phone.bundle()).handoff);
        mac.last_active.store(now() - IN_USE_SECS - 1, Ordering::Relaxed);
        assert!(mac.merge(phone.bundle()).handoff);
    }

    #[test]
    fn pair_and_sync_over_the_network() {
        let rt = tokio::runtime::Builder::new_multi_thread().enable_all().build().unwrap();
        rt.block_on(async {
            let mac = Shared::for_tests("Mac");
            let phone = Shared::for_tests("Phone");
            let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
            let port = listener.local_addr().unwrap().port();
            tokio::spawn(serve(mac.clone(), listener));

            assert!(pair(&phone, "127.0.0.1", port, "000000").await.is_err());
            let (code, _) = mac.new_pairing_code();
            assert_eq!(pair(&phone, "127.0.0.1", port, &code).await.unwrap(), "Mac");
            assert_eq!(mac.store.peers().unwrap()[0].0, "Phone");

            phone.store.put_search("cheema y", 5, false).unwrap();
            mac.store.record_play(&track("m"), 9).unwrap();
            sync_now(&phone).await.unwrap();
            assert_eq!(mac.store.recent_searches(5).unwrap(), vec!["cheema y".to_string()]);
            assert_eq!(phone.store.history(5).unwrap()[0].id, "m");

            // Unpaired on the Mac: the phone is told to pair again.
            mac.store.clear_peers().unwrap();
            let e = sync_now(&phone).await.unwrap_err();
            assert!(e.to_string().contains("Pair again"), "{e}");
        });
    }

    #[test]
    fn pairing_codes() {
        let mac = Shared::for_tests("Mac");
        assert!(!mac.check_code("000000"));
        let (code, _) = mac.new_pairing_code();
        let wrong = if code == "123456" { "654321" } else { "123456" };
        assert!(!mac.check_code(wrong));
        assert!(mac.check_code(&code));
        assert!(!mac.check_code(&code), "a code works once");
    }
}
