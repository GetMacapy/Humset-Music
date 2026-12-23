//! Stream lookup through a long-running yt-dlp worker.
//!
//! Links are kept in memory until shortly before they expire, never in SQLite.
//! Lookups always run signed out: the worker never sees account cookies.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use futures::future::{BoxFuture, FutureExt, Shared};
use serde_json::Value;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::process::{Child, ChildStdin, Command};
use tokio::sync::oneshot;

use crate::error::{CoreError, Result};
use crate::model::{AudioStream, Header};
use crate::util::now;

pub const WORKER_SCRIPT: &str = include_str!("ytdlp_worker.py");
/// Use a link only while it has at least this long left.
const EXPIRY_MARGIN_SECS: i64 = 10 * 60;
const LOOKUP_TIMEOUT: Duration = Duration::from_secs(30);
/// A minimum local cooldown after a refusal, doubled after unsuccessful attempts.
const QUIET_FIRST_SECS: i64 = 90;
const QUIET_MOST_SECS: i64 = 15 * 60;
const VERIFICATION_DETAIL: &str = "YouTube asked the viewer to confirm they're not a bot.";
/// Lookups ahead of time: a few at once, then one every this long.
const AHEAD_BURST: i64 = 3;
const AHEAD_EVERY_SECS: i64 = 20;

type Pending = Arc<Mutex<HashMap<u64, oneshot::Sender<Value>>>>;
type Lookup = Shared<BoxFuture<'static, Result<AudioStream>>>;

#[derive(Default)]
struct LookupPause {
    until: i64,
    strikes: u32,
    verification: bool,
}

impl LookupPause {
    fn remaining(&self, at: i64) -> u64 {
        self.until.saturating_sub(at).max(0) as u64
    }

    fn error(&self, at: i64) -> Option<CoreError> {
        let remaining = self.remaining(at);
        if remaining == 0 {
            None
        } else if self.verification {
            Some(CoreError::Helper { detail: VERIFICATION_DETAIL.into() })
        } else {
            Some(CoreError::RateLimited { retry_after_secs: remaining })
        }
    }

    /// Another network is judged on its own, so it may be asked at once. The strikes stay: if it
    /// is refused too, the wait goes on growing, and a connection that flaps can't hammer YouTube.
    fn new_network(&mut self) {
        self.until = 0;
        self.verification = false;
    }

    fn record(&mut self, result: &Result<AudioStream>, at: i64) {
        let upstream = match result {
            Ok(_) if self.remaining(at) == 0 => { *self = Self::default(); return; }
            Err(CoreError::RateLimited { retry_after_secs }) => *retry_after_secs,
            Err(e) if e.needs_verification() => 0,
            _ => return,
        };
        let verification = result.as_ref().is_err_and(|e| e.needs_verification());
        if self.remaining(at) == 0 {
            self.strikes = (self.strikes + 1).min(7);
            self.verification = false;
        }
        self.verification |= verification;
        let local = (QUIET_FIRST_SECS << (self.strikes - 1)).min(QUIET_MOST_SECS);
        let delay = local.max(i64::try_from(upstream).unwrap_or(i64::MAX));
        self.until = self.until.max(at.saturating_add(delay));
    }
}

struct Worker {
    stdin: ChildStdin,
    _child: Child,
    version: String,
    alive: Arc<std::sync::atomic::AtomicBool>,
}

/// Looks up audio links in the app's own process instead of a yt-dlp worker process.
/// The Android app implements it by calling the same worker script through embedded Python.
#[uniffi::export(with_foreign)]
pub trait Resolver: Send + Sync {
    /// The worker's JSON answer for one song (see `ytdlp_worker.answer`). Blocks.
    fn resolve(&self, video_id: String) -> String;
    /// yt-dlp's version, or None when it can't be loaded.
    fn version(&self) -> Option<String>;
}

pub struct Streams {
    inner: Arc<Inner>,
}

struct Inner {
    helpers: PathBuf,
    resolver: Option<Arc<dyn Resolver>>,
    worker: tokio::sync::Mutex<Option<Worker>>,
    pending: Pending,
    links: Mutex<HashMap<String, AudioStream>>,
    inflight: Mutex<HashMap<String, Lookup>>,
    next_id: AtomicU64,
    pause: Mutex<LookupPause>,
    /// When the bucket for lookups ahead of time is full again.
    ahead_full_at: AtomicI64,
    /// Listen in the smallest audio there is, to save data.
    saver: AtomicBool,
    python: Mutex<Option<String>>,
}

impl Streams {
    pub fn new(helpers: PathBuf, resolver: Option<Arc<dyn Resolver>>) -> Self {
        Self {
            inner: Arc::new(Inner {
                helpers,
                resolver,
                worker: tokio::sync::Mutex::new(None),
                pending: Arc::new(Mutex::new(HashMap::new())),
                links: Mutex::new(HashMap::new()),
                inflight: Mutex::new(HashMap::new()),
                next_id: AtomicU64::new(1),
                pause: Mutex::new(LookupPause::default()),
                ahead_full_at: AtomicI64::new(0),
                saver: AtomicBool::new(false),
                python: Mutex::new(None),
            }),
        }
    }

    pub fn helpers_dir(&self) -> &Path {
        &self.inner.helpers
    }

    /// A reusable link from memory, if one is still good.
    pub fn cached(&self, id: &str) -> Option<AudioStream> {
        self.cached_as(id, self.saver())
    }

    fn cached_as(&self, id: &str, low: bool) -> Option<AudioStream> {
        let links = self.inner.links.lock().unwrap();
        links.get(&key(id, low)).filter(|s| s.expires_at - EXPIRY_MARGIN_SECS > now()).cloned().map(|mut s| {
            s.lookup_ms = 0;
            s
        })
    }

    pub fn saver(&self) -> bool {
        self.inner.saver.load(Ordering::Relaxed)
    }

    pub fn set_saver(&self, on: bool) {
        self.inner.saver.store(on, Ordering::Relaxed);
    }

    /// Look up a song's audio link. Two callers asking for the same song share one lookup.
    pub async fn lookup(&self, id: &str, refresh: bool) -> Result<AudioStream> {
        self.lookup_as(id, self.saver(), refresh).await
    }

    /// The same, in a chosen quality instead of the one for listening.
    pub async fn lookup_as(&self, id: &str, low: bool, refresh: bool) -> Result<AudioStream> {
        let key = key(id, low);
        if refresh {
            self.inner.links.lock().unwrap().remove(&key);
        } else if let Some(s) = self.cached_as(id, low) {
            return Ok(s);
        }
        let fut = {
            let mut inflight = self.inner.inflight.lock().unwrap();
            if let Some(e) = self.inner.pause.lock().unwrap().error(now()) {
                return Err(e);
            }
            if let Some(f) = inflight.get(&key) {
                f.clone()
            } else {
                let inner = self.inner.clone();
                let id = id.to_string();
                let slot = key.clone();
                let f = async move {
                    let mut r = inner.resolve(&id, low).await;
                    let mut inflight = inner.inflight.lock().unwrap();
                    {
                        let mut pause = inner.pause.lock().unwrap();
                        let at = now();
                        pause.record(&r, at);
                        if matches!(&r, Err(CoreError::RateLimited { .. })) {
                            if let Some(e) = pause.error(at) { r = Err(e); }
                        }
                    }
                    if let Ok(s) = &r {
                        inner.links.lock().unwrap().insert(key.clone(), s.clone());
                    }
                    inflight.remove(&key);
                    r
                }
                .boxed()
                .shared();
                inflight.insert(slot, f.clone());
                f
            }
        };
        fut.await
    }

    /// Start a lookup in the background; the result lands in the link cache.
    pub fn prepare(self: &Arc<Self>, rt: &tokio::runtime::Handle, ids: Vec<String>) {
        if self.quiet_secs() > 0 {
            return;
        }
        for id in ids {
            if self.cached(&id).is_some() || self.inner.inflight.lock().unwrap().contains_key(&key(&id, self.saver())) {
                continue;
            }
            if !self.take_ahead_turn() {
                return;
            }
            let me = self.clone();
            rt.spawn(async move {
                let _ = me.lookup(&id, false).await;
            });
        }
    }

    /// A token bucket: AHEAD_BURST lookups ahead of time, refilled one per AHEAD_EVERY_SECS.
    fn take_ahead_turn(&self) -> bool {
        let t = now();
        let full_at = self.inner.ahead_full_at.load(Ordering::Relaxed).max(t);
        // Each turn pushes the moment the bucket is full again further out.
        let next = full_at + AHEAD_EVERY_SECS;
        if next - t > AHEAD_BURST * AHEAD_EVERY_SECS {
            return false;
        }
        self.inner.ahead_full_at.store(next, Ordering::Relaxed);
        true
    }

    pub fn quiet_secs(&self) -> u64 {
        self.inner.pause.lock().unwrap().remaining(now())
    }

    /// See `Core::network_changed`.
    pub fn network_changed(&self, rt: &tokio::runtime::Handle) {
        self.inner.pause.lock().unwrap().new_network();
        // Links stay: most changes keep the address, and one that stopped working is looked up
        // again when it is turned down. Throwing them all away costs lookups, which YouTube counts.
        let inner = self.inner.clone();
        rt.spawn(async move {
            let mut w = inner.worker.lock().await;
            if let Some(worker) = w.as_mut() {
                let _ = worker.stdin.write_all(b"{\"cmd\":\"network_changed\"}\n").await;
                let _ = worker.stdin.flush().await;
            }
        });
    }

    pub fn python(&self) -> Option<String> {
        self.inner.python.lock().unwrap().clone()
    }

    /// Stop the worker; the next lookup starts a fresh one (after a yt-dlp update).
    pub async fn restart(&self) {
        *self.inner.worker.lock().await = None;
        self.inner.links.lock().unwrap().clear();
    }

    /// Start the worker if needed and report its yt-dlp version.
    pub async fn warm_up(&self) -> Result<String> {
        if let Some(r) = self.inner.resolver.clone() {
            let v = tokio::task::spawn_blocking(move || r.version())
                .await
                .ok()
                .flatten()
                .ok_or_else(|| CoreError::Helper { detail: "yt-dlp is not installed yet".into() })?;
            return Ok(v);
        }
        let mut w = self.inner.worker.lock().await;
        self.inner.ensure_worker(&mut w).await?;
        Ok(w.as_ref().map(|w| w.version.clone()).unwrap_or_default())
    }
}

impl Inner {
    async fn resolve(&self, id: &str, low: bool) -> Result<AudioStream> {
        let started = Instant::now();
        if let Some(r) = self.resolver.clone() {
            if !self.helpers.join("yt-dlp").exists() {
                return Err(CoreError::Helper { detail: "yt-dlp is not installed yet".into() });
            }
            let vid = id.to_string();
            let job = tokio::task::spawn_blocking(move || r.resolve(vid));
            let text = match tokio::time::timeout(LOOKUP_TIMEOUT, job).await {
                Ok(Ok(t)) => t,
                Ok(Err(e)) => return Err(CoreError::Helper { detail: format!("lookup crashed: {e}") }),
                Err(_) => return Err(CoreError::Timeout),
            };
            let v: Value = serde_json::from_str(&text).map_err(|e| CoreError::Helper { detail: e.to_string() })?;
            return parse_reply(id, &v, started.elapsed().as_millis() as u64);
        }
        let rid = self.next_id.fetch_add(1, Ordering::Relaxed);
        let (tx, rx) = oneshot::channel();
        self.pending.lock().unwrap().insert(rid, tx);
        {
            let mut w = self.worker.lock().await;
            if let Err(e) = self.send(&mut w, rid, id, low).await {
                // The worker may have died; start a fresh one and try once more.
                *w = None;
                if let Err(e2) = self.send(&mut w, rid, id, low).await {
                    self.pending.lock().unwrap().remove(&rid);
                    log::warn!("worker failed twice: {e}; {e2}");
                    return Err(e2);
                }
            }
        }
        let reply = match tokio::time::timeout(LOOKUP_TIMEOUT, rx).await {
            Ok(Ok(v)) => v,
            Ok(Err(_)) => return Err(CoreError::Helper { detail: "the yt-dlp helper stopped".into() }),
            Err(_) => {
                self.pending.lock().unwrap().remove(&rid);
                return Err(CoreError::Timeout);
            }
        };
        parse_reply(id, &reply, started.elapsed().as_millis() as u64)
    }

    async fn send(&self, w: &mut Option<Worker>, rid: u64, id: &str, low: bool) -> Result<()> {
        self.ensure_worker(w).await?;
        let worker = w.as_mut().unwrap();
        let line = format!("{}\n", serde_json::json!({ "id": rid, "video": id, "low": low }));
        worker
            .stdin
            .write_all(line.as_bytes())
            .await
            .map_err(|e| CoreError::Helper { detail: format!("couldn't reach the helper: {e}") })?;
        worker.stdin.flush().await.map_err(|e| CoreError::Helper { detail: e.to_string() })
    }

    async fn ensure_worker(&self, w: &mut Option<Worker>) -> Result<()> {
        if let Some(existing) = w {
            if existing.alive.load(Ordering::Relaxed) {
                return Ok(());
            }
        }
        *w = None;
        let ytdlp = self.helpers.join("yt-dlp");
        if !ytdlp.exists() {
            return Err(CoreError::Helper { detail: "yt-dlp is not installed yet".into() });
        }
        let script = self.helpers.join("ytdlp_worker.py");
        let current = std::fs::read_to_string(&script).unwrap_or_default();
        if current != WORKER_SCRIPT {
            std::fs::write(&script, WORKER_SCRIPT).map_err(|e| CoreError::Helper { detail: e.to_string() })?;
        }
        let mut last_err = String::from("no Python 3.10 or newer was found");
        for py in python_candidates() {
            match self.spawn(&py, &script).await {
                Ok(worker) => {
                    *self.python.lock().unwrap() = Some(py);
                    *w = Some(worker);
                    return Ok(());
                }
                Err(e) => last_err = format!("{py}: {e}"),
            }
        }
        Err(CoreError::Helper { detail: last_err })
    }

    async fn spawn(&self, python: &str, script: &Path) -> Result<Worker> {
        let mut cmd = Command::new(python);
        // -B: the Python inside the Mac app must not write into the signed app.
        cmd.args(["-I", "-B"]).arg(script);
        cmd.stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::null()).kill_on_drop(true);
        cmd.current_dir(&self.helpers);
        cmd.env("PATH", "/usr/bin:/bin:/usr/sbin:/sbin:/opt/homebrew/bin:/usr/local/bin");
        // python.org builds ship without a CA bundle; macOS keeps one here.
        if Path::new("/etc/ssl/cert.pem").exists() {
            cmd.env("SSL_CERT_FILE", "/etc/ssl/cert.pem");
        }
        for node in ["/opt/homebrew/bin/node", "/usr/local/bin/node"] {
            if Path::new(node).exists() {
                cmd.env("HUMSET_NODE", node);
                break;
            }
        }
        let mut child = cmd.spawn().map_err(|e| CoreError::Helper { detail: e.to_string() })?;
        let stdin = child.stdin.take().unwrap();
        let stdout = child.stdout.take().unwrap();
        let mut lines = BufReader::new(stdout).lines();

        let ready = tokio::time::timeout(Duration::from_secs(15), lines.next_line())
            .await
            .map_err(|_| CoreError::Helper { detail: "helper did not start in 15 s".into() })?
            .map_err(|e| CoreError::Helper { detail: e.to_string() })?
            .ok_or_else(|| CoreError::Helper { detail: "helper exited at start (Python too old?)".into() })?;
        let v: Value = serde_json::from_str(&ready).map_err(|e| CoreError::Helper { detail: e.to_string() })?;
        if v.get("ready").and_then(Value::as_bool) != Some(true) {
            return Err(CoreError::Helper { detail: format!("unexpected first line: {ready}") });
        }
        let version = v.get("version").and_then(Value::as_str).unwrap_or("").to_string();

        let alive = Arc::new(std::sync::atomic::AtomicBool::new(true));
        let pending = self.pending.clone();
        let alive2 = alive.clone();
        tokio::spawn(async move {
            while let Ok(Some(line)) = lines.next_line().await {
                let Ok(v) = serde_json::from_str::<Value>(&line) else { continue };
                let Some(id) = v.get("id").and_then(Value::as_u64) else { continue };
                if let Some(tx) = pending.lock().unwrap().remove(&id) {
                    let _ = tx.send(v);
                }
            }
            alive2.store(false, Ordering::Relaxed);
            // Wake everyone still waiting; their senders drop here.
            pending.lock().unwrap().clear();
        });
        Ok(Worker { stdin, _child: child, version, alive })
    }
}

/// Links in the two qualities are kept side by side.
fn key(id: &str, low: bool) -> String {
    if low { format!("{id}#low") } else { id.to_string() }
}

fn python_candidates() -> Vec<String> {
    let mut out = vec![];
    // The Mac app carries its own: Contents/MacOS/../Resources/python.
    let own = std::env::current_exe().ok().and_then(|e| Some(e.parent()?.parent()?.join("Resources/python/bin/python3")));
    if let Some(p) = own.filter(|p| p.exists()) {
        out.push(p.to_string_lossy().into_owned());
    }
    for p in [
        "/opt/homebrew/bin/python3",
        "/usr/local/bin/python3",
        "/Library/Frameworks/Python.framework/Versions/Current/bin/python3",
        "/usr/bin/python3",
    ] {
        if Path::new(p).exists() && !out.iter().any(|x: &String| x == p) {
            out.push(p.to_string());
        }
    }
    out
}

fn parse_reply(id: &str, v: &Value, ms: u64) -> Result<AudioStream> {
    if v.get("ok").and_then(Value::as_bool) != Some(true) {
        let msg = v.get("error").and_then(Value::as_str).unwrap_or("unknown error").to_string();
        let msg = msg.trim_start_matches("ERROR: ").to_string();
        return Err(match v.get("kind").and_then(Value::as_str) {
            Some("unavailable") => CoreError::Unavailable { reason: short_reason(&msg) },
            Some("rate_limited") => CoreError::RateLimited { retry_after_secs: 60 },
            Some("blocked") => CoreError::Helper { detail: VERIFICATION_DETAIL.into() },
            _ => CoreError::Helper { detail: msg },
        });
    }
    let url = v.get("url").and_then(Value::as_str).unwrap_or_default().to_string();
    if url.is_empty() {
        return Err(CoreError::Helper { detail: "no link in the helper's answer".into() });
    }
    let ext = v.get("ext").and_then(Value::as_str).unwrap_or("m4a");
    let mime = match ext {
        "m4a" | "mp4" => "audio/mp4",
        "webm" => "audio/webm",
        "mp3" => "audio/mpeg",
        _ => "audio/mp4",
    }
    .to_string();
    let headers = v
        .get("headers")
        .and_then(Value::as_object)
        .map(|m| {
            m.iter()
                .filter_map(|(k, v)| Some(Header { name: k.clone(), value: v.as_str()?.to_string() }))
                .collect()
        })
        .unwrap_or_default();
    Ok(AudioStream {
        track_id: id.into(),
        expires_at: expiry(&url),
        url,
        mime,
        bitrate_kbps: v.get("abr").and_then(Value::as_f64).map(|x| x.round() as u32),
        duration_secs: v.get("duration").and_then(Value::as_f64),
        lookup_ms: ms,
        http_headers: headers,
    })
}

fn short_reason(msg: &str) -> String {
    // "[youtube] abc: Video unavailable. This video is not available in your country" → after the id.
    let m = msg.split_once("]").map(|x| x.1).unwrap_or(msg);
    let m = m.split_once(": ").map(|x| x.1).unwrap_or(m);
    m.trim().chars().take(200).collect()
}

/// Links carry `expire=<unix seconds>`; assume five hours when they don't.
pub fn expiry(link: &str) -> i64 {
    url::Url::parse(link)
        .ok()
        .and_then(|u| u.query_pairs().find(|(k, _)| k == "expire").and_then(|(_, v)| v.parse().ok()))
        .unwrap_or_else(|| now() + 5 * 3600)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_expiry() {
        assert_eq!(expiry("https://x.googlevideo.com/videoplayback?expire=1797551327&ei=a"), 1797551327);
        assert!(expiry("https://x/y") > now());
    }

    #[test]
    fn maps_errors() {
        let v = serde_json::json!({"id": 1, "ok": false, "kind": "unavailable",
            "error": "ERROR: [youtube] abc: Video unavailable. This video is private"});
        match parse_reply("abc", &v, 5) {
            Err(CoreError::Unavailable { reason }) => assert!(reason.starts_with("Video unavailable")),
            other => panic!("{other:?}"),
        }
        let ok = serde_json::json!({"id": 1, "ok": true, "url": "https://h/v?expire=5", "ext": "m4a", "abr": 129.5});
        let s = parse_reply("abc", &ok, 7).unwrap();
        assert_eq!((s.mime.as_str(), s.bitrate_kbps, s.expires_at), ("audio/mp4", Some(130), 5));
    }
}

#[cfg(test)]
mod pacing_tests {
    use super::*;

    #[test]
    fn lookups_ahead_come_a_few_at_a_time() {
        let s = Streams::new(PathBuf::from("/nonexistent"), None);
        let turns = (0..10).filter(|_| s.take_ahead_turn()).count();
        assert_eq!(turns as i64, AHEAD_BURST);
        // A turn comes back after one interval.
        s.inner.ahead_full_at.fetch_sub(AHEAD_EVERY_SECS, Ordering::Relaxed);
        assert!(s.take_ahead_turn());
        assert!(!s.take_ahead_turn());
    }

    #[tokio::test]
    async fn cooldown_survives_refresh_but_not_a_new_network() {
        let s = Streams::new(PathBuf::from("/nonexistent"), None);
        s.inner.pause.lock().unwrap().record(&Err(CoreError::RateLimited { retry_after_secs: 300 }), now());
        for refresh in [false, true] {
            match s.lookup("example", refresh).await {
                Err(CoreError::RateLimited { retry_after_secs }) => assert!(retry_after_secs >= 295),
                other => panic!("expected to wait, got {other:?}"),
            }
        }
        s.network_changed(&tokio::runtime::Handle::current());
        assert_eq!(s.quiet_secs(), 0);
    }

    #[test]
    fn a_refusal_on_each_new_network_still_waits_longer() {
        let mut pause = LookupPause::default();
        let refused = parse_reply("example", &serde_json::json!({"kind":"blocked"}), 0);
        pause.record(&refused, 0);
        assert_eq!(pause.remaining(0), 90);
        pause.new_network();
        assert!(pause.error(1).is_none());
        pause.record(&refused, 1);
        assert_eq!(pause.remaining(1), 180);
    }

    #[test]
    fn verification_survives_an_inflight_success_and_rate_limit() {
        let mut pause = LookupPause::default();
        pause.record(&parse_reply("example", &serde_json::json!({"kind":"blocked"}), 0), 10);
        let success = parse_reply("example", &serde_json::json!({"ok": true, "url":"https://example.test/audio"}), 0);
        pause.record(&success, 15);
        assert!(pause.error(15).unwrap().needs_verification());
        pause.record(&Err(CoreError::RateLimited { retry_after_secs: 150 }), 20);
        assert!(pause.error(169).unwrap().needs_verification());
        assert!(pause.error(170).is_none());
    }
}
