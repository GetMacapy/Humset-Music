//! Humset core: fetching, parsing, caching, storage, queue and stream lookup.
//!
//! Swift makes coarse calls through [`Core`] and gets display-ready values back.

uniffi::setup_scaffolding!();

pub mod api;
pub mod error;
pub mod lyrics;
pub mod model;
pub mod parse;
pub mod queue;
mod recording;
pub mod store;
pub mod stream;
pub mod link;
pub mod sync;
pub mod updater;
pub mod util;

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};

use error::{CoreError, Result};
use model::*;
use util::{now, SingleFlight};

const SEARCH_FRESH_SECS: i64 = 10 * 60;
/// How long a song may wait for the search for its catalog recording.
const RECORDING_WAIT: std::time::Duration = std::time::Duration::from_secs(3);
const LYRICS_FRESH_SECS: i64 = 30 * 24 * 3600;
const MAX_CONTINUATIONS: usize = 60;

struct Shared {
    api: api::Api,
    store: store::Store,
    streams: Arc<stream::Streams>,
    queue: Mutex<queue::Queue>,
    pages: SingleFlight<String, Result<Page>>,
    recordings: SingleFlight<String, String>,
    failed_dir: PathBuf,
    /// Unix seconds until which YouTube asked us to wait.
    backoff_until: AtomicI64,
    rt: tokio::runtime::Handle,
    /// This device's name, as the other device sees it.
    device: String,
    /// Playing right now; a playing device keeps its own queue when syncing.
    playing: AtomicBool,
    /// When it last played (unix seconds); for a while after, its queue is still in use.
    last_active: AtomicI64,
    generation: AtomicU64,
    handoff_generation: AtomicU64,
    /// Mac side: the code a phone must send to pair (code, expires at, failed tries).
    pairing: Mutex<Option<(String, i64, u32)>>,
    /// (at, with whom, error)
    last_sync: Mutex<Option<(i64, String, Option<String>)>>,
    server_port: Mutex<Option<u16>>,
    /// The live connection with the other device.
    link: link::Hub,
}

#[derive(uniffi::Object)]
pub struct Core {
    rt: tokio::runtime::Runtime,
    sh: Arc<Shared>,
    tasks: Mutex<HashMap<RequestId, tokio::task::AbortHandle>>,
    last_search: Mutex<Option<RequestId>>,
    last_suggest: Mutex<Option<RequestId>>,
    internal_ids: AtomicU64,
}

#[uniffi::export]
impl Core {
    /// `resolver` looks up audio links in-process (Android); without one, a yt-dlp worker
    /// process does it (Mac).
    #[uniffi::constructor]
    pub fn new(config: CoreConfig, resolver: Option<Arc<dyn stream::Resolver>>) -> Result<Arc<Self>> {
        let data = PathBuf::from(&config.data_dir);
        let helpers = data.join("helpers");
        let failed_dir = data.join("failed-responses");
        for d in [&data, &helpers, &failed_dir] {
            std::fs::create_dir_all(d).map_err(|e| CoreError::Storage { detail: e.to_string() })?;
        }
        let rt = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(4)
            .thread_name("humset-core")
            .enable_all()
            .build()
            .map_err(CoreError::internal)?;
        let store = store::Store::open(&data.join("humset.sqlite"))?;
        let queue = store.load_queue().ok().flatten().unwrap_or_default();
        let sh = Arc::new(Shared {
            api: api::Api::new()?,
            store,
            streams: Arc::new(stream::Streams::new(helpers, resolver)),
            queue: Mutex::new(queue),
            pages: SingleFlight::new(),
            recordings: SingleFlight::new(),
            failed_dir,
            backoff_until: AtomicI64::new(0),
            rt: rt.handle().clone(),
            device: config.device_name.clone(),
            playing: AtomicBool::new(false),
            last_active: AtomicI64::new(0),
            generation: AtomicU64::new(0),
            handoff_generation: AtomicU64::new(0),
            pairing: Mutex::new(None),
            last_sync: Mutex::new(None),
            server_port: Mutex::new(None),
            link: link::Hub::default(),
        });
        sh.restore_account();
        // Warm start: get the helper running and the restored song's link ready. Android
        // asks for that link itself, when the app opens and the song isn't saved.
        {
            let sh2 = sh.clone();
            let mac = cfg!(target_os = "macos");
            rt.spawn(async move {
                let _ = sh2.streams.warm_up().await;
                if mac {
                    sh2.prepare_current();
                }
            });
        }
        Ok(Arc::new(Self {
            rt,
            sh,
            tasks: Mutex::new(HashMap::new()),
            last_search: Mutex::new(None),
            last_suggest: Mutex::new(None),
            internal_ids: AtomicU64::new(u64::MAX / 2),
        }))
    }

    /// Stop the request with this id. Its call returns `Cancelled`.
    pub fn cancel(&self, req: RequestId) {
        if let Some(h) = self.tasks.lock().unwrap().remove(&req) {
            h.abort();
        }
    }

    /// The device moved to another network, or a VPN came or went. Open connections lead nowhere
    /// now, and YouTube may judge the new address differently.
    pub fn network_changed(&self) {
        self.sh.api.reset();
        self.sh.streams.network_changed(&self.sh.rt);
    }

    /// Seconds left in the audio lookup cooldown, or 0 when requests can proceed.
    pub fn refused_for(&self) -> u64 {
        self.sh.streams.quiet_secs()
    }

    /// Look up stream links early for songs likely to play soon. Paced, so that browsing never
    /// turns into a burst of lookups.
    pub fn prepare(&self, tracks: Vec<String>) {
        let ids = tracks.into_iter().take(3).filter_map(|id| self.sh.known_recording(&id)).collect();
        self.sh.streams.prepare(&self.sh.rt, ids);
    }

    pub fn set_session(&self, session: Option<Session>) {
        // Restoring the saved session at launch must keep the cache (a relaunch shows the
        // library offline); only signing out clears what belonged to the account.
        let had = self.sh.api.signed_in();
        let has = session.is_some();
        self.sh.api.set_session(session);
        if had && !has {
            self.sh.forget_account_pages();
        }
    }

    /// Someone signed in on this phone. It comes before an account the Mac shares, and stays
    /// when that one changes. The cookie is kept by the app; here only the fact is saved.
    pub fn sign_in(&self, session: Session) {
        let _ = self.sh.store.set("account.own", Some("1"));
        self.sh.api.set_session(Some(session));
        self.sh.forget_account_pages();
        self.sh.generation.fetch_add(1, Ordering::SeqCst);
    }

    /// Sign out of the phone's own account. If the Mac shares one, that one is used again.
    pub fn sign_out(&self) {
        let _ = self.sh.store.set("account.own", None);
        self.sh.api.set_session(None);
        self.sh.forget_account_pages();
        self.sh.restore_account();
        self.sh.generation.fetch_add(1, Ordering::SeqCst);
    }

    pub fn own_account(&self) -> bool {
        self.sh.own_account()
    }

    pub fn signed_in(&self) -> bool {
        self.sh.api.signed_in()
    }

    pub fn queue(&self) -> QueueSnapshot {
        self.sh.queue.lock().unwrap().snapshot()
    }

    pub fn queue_apply(&self, action: QueueAction) -> QueueSnapshot {
        let (snap, moved) = {
            let mut q = self.sh.queue.lock().unwrap();
            let before = q.snapshot();
            let s = q.apply(action);
            if let Err(e) = self.sh.store.save_queue(&q, now()) {
                log::warn!("saving queue: {e}");
            }
            let cur = |s: &QueueSnapshot| s.current.map(|i| s.entries[i as usize].uid);
            let moved = cur(&before) != cur(&s);
            (s, moved)
        };
        // Keep the handoff in step with the queue; a new song starts at 0.
        let pos = if moved { 0.0 } else { self.sh.store.handoff().ok().flatten().map(|h| h.1).unwrap_or(0.0) };
        self.sh.note_handoff(pos);
        snap
    }

    /// Tell the core where playback is: on play, pause, seek, a new song, and now and then
    /// while playing. The other device picks up from the last one of these.
    pub fn note_playback(&self, position_secs: f64, playing: bool) {
        if self.sh.playing.swap(playing, Ordering::Relaxed) || playing {
            self.sh.last_active.store(now(), Ordering::Relaxed);
        }
        self.sh.note_handoff(position_secs);
    }

    /// Where playback was left; after the other device's state was taken over, where to resume.
    pub fn handoff(&self) -> Option<Handoff> {
        self.sh.store.handoff().ok().flatten().map(|(_, position_secs, updated_ms, device)| Handoff {
            position_secs,
            updated_ms,
            device,
        })
    }

    // ----- recent searches (synced) -----

    pub fn recent_searches(&self) -> Vec<String> {
        self.sh.store.recent_searches(12).unwrap_or_default()
    }

    pub fn remember_search(&self, query: String) {
        let q = query.trim();
        if !q.is_empty() {
            let _ = self.sh.store.put_search(q, util::now_ms(), false);
        }
    }

    pub fn forget_search(&self, query: String) {
        let _ = self.sh.store.put_search(query.trim(), util::now_ms(), true);
    }

    pub fn clear_searches(&self) {
        let _ = self.sh.store.clear_searches(util::now_ms());
    }

    // ----- sync -----

    pub fn sync_status(&self) -> SyncStatus {
        let last = self.sh.last_sync.lock().unwrap().clone();
        let store = &self.sh.store;
        SyncStatus {
            generation: self.sh.generation.load(Ordering::Relaxed),
            handoff_generation: self.sh.handoff_generation.load(Ordering::Relaxed),
            last_sync_at: last.as_ref().map(|l| l.0),
            last_peer: last.as_ref().map(|l| l.1.clone()),
            last_error: last.and_then(|l| l.2),
            paired: store.get("sync.token").ok().flatten().is_some(),
            peer_name: store.get("sync.peer").ok().flatten(),
            server_port: *self.sh.server_port.lock().unwrap(),
            account_from_mac: store.get("sync.account").ok().flatten().is_some(),
            sharing_account: store.get("sync.share_account").ok().flatten().as_deref() == Some("1"),
        }
    }

    /// Mac: whether paired phones get this Mac's YouTube sign-in at their next sync.
    pub fn set_share_account(&self, on: bool) {
        let _ = self.sh.store.set("sync.share_account", if on { Some("1") } else { None });
    }

    /// Mac: listen for the phone on the local network. Returns the port, for Bonjour.
    pub fn start_sync_server(&self) -> Result<u16> {
        if let Some(p) = *self.sh.server_port.lock().unwrap() {
            return Ok(p);
        }
        let std = std::net::TcpListener::bind(("0.0.0.0", sync::PORT))
            .or_else(|_| std::net::TcpListener::bind(("0.0.0.0", 0)))
            .map_err(|e| CoreError::Sync { detail: format!("couldn't listen for the phone: {e}") })?;
        std.set_nonblocking(true).map_err(CoreError::internal)?;
        let port = std.local_addr().map_err(CoreError::internal)?.port();
        let _guard = self.rt.enter();
        let listener = tokio::net::TcpListener::from_std(std).map_err(CoreError::internal)?;
        self.rt.spawn(sync::serve(self.sh.clone(), listener));
        *self.sh.server_port.lock().unwrap() = Some(port);
        Ok(port)
    }

    /// Mac: a fresh six-digit code for pairing a phone, good for ten minutes.
    pub fn pairing_code(&self) -> PairingCode {
        let (code, expires_at) = self.sh.new_pairing_code();
        PairingCode { code, expires_at }
    }

    /// Mac: phones paired with it.
    pub fn paired_devices(&self) -> Vec<PairedDevice> {
        self.sh
            .store
            .peers()
            .unwrap_or_default()
            .into_iter()
            .map(|(name, paired_at, last_seen)| PairedDevice { name, paired_at, last_seen })
            .collect()
    }

    /// Mac: forget every paired phone; each must pair again.
    pub fn unpair_all(&self) {
        let _ = self.sh.store.clear_peers();
        self.sh.link.drop_all();
    }

    /// Phone: where the Mac is now (found over Bonjour; its address can change).
    pub fn set_sync_address(&self, host: String, port: u16) {
        let _ = self.sh.store.set("sync.host", Some(&host));
        let _ = self.sh.store.set("sync.port", Some(&port.to_string()));
        self.sh.link.poke();
    }

    /// Phone: stop syncing with the Mac.
    pub fn forget_pairing(&self) {
        // A sign-in that came from the Mac goes with the pairing.
        self.sh.adopt_account("", None);
        for k in ["sync.token", "sync.peer"] {
            let _ = self.sh.store.set(k, None);
        }
        self.sh.link.drop_all();
    }

    /// Add a song to local listening history.
    pub fn record_play(&self, track: Track) {
        let _ = self.sh.store.record_play(&track, now());
    }

    /// Songs liked on YouTube, as last seen here.
    pub fn liked_ids(&self) -> Vec<String> {
        self.sh.store.liked_ids().unwrap_or_default()
    }

    pub fn is_liked(&self, track_id: String) -> bool {
        self.sh.store.liked_ids().map(|ids| ids.contains(&track_id)).unwrap_or(false)
    }

    /// Use these lyrics for the song from now on. None goes back to choosing automatically.
    pub fn set_lyrics(&self, track: String, lyrics: Option<Lyrics>) -> Result<()> {
        self.sh.store.put_pick(&track, lyrics.as_ref(), util::now_ms()).map(|_| ())
    }

    /// Whether the person picked this song's lyrics themselves.
    pub fn lyrics_pinned(&self, track: String) -> bool {
        matches!(self.sh.store.lyrics(&track), Ok(Some((_, _, true))))
    }

    /// Read a .lrc or text file's contents as lyrics and use them for the song.
    pub fn import_lyrics(&self, track: String, text: String, name: String) -> Result<Lyrics> {
        let l = lyrics::from_text(&text, &name)
            .ok_or_else(|| CoreError::Parse { detail: "the file has no lyrics in it".into() })?;
        self.sh.store.put_pick(&track, Some(&l), util::now_ms())?;
        Ok(l)
    }

    /// A stream link already in memory, without waiting.
    pub fn cached_stream(&self, track_id: String) -> Option<AudioStream> {
        let id = self.sh.known_recording(&track_id).unwrap_or(track_id);
        self.sh.streams.cached(&id)
    }
}

#[uniffi::export]
impl Core {
    pub async fn search(&self, req: RequestId, query: String, filter: SearchFilter) -> Result<SearchPage> {
        // Newest search wins: a new one cancels the one before it.
        if let Some(prev) = self.last_search.lock().unwrap().replace(req) {
            self.cancel(prev);
        }
        let sh = self.sh.clone();
        self.run(req, async move { sh.search(query, filter).await }).await
    }

    /// Phone: pair with the Mac at this address using the code it shows. Returns its name.
    pub async fn pair(&self, req: RequestId, host: String, port: u16, code: String) -> Result<String> {
        let sh = self.sh.clone();
        self.run(req, async move { sync::pair(&sh, &host, port, &code).await }).await
    }

    /// Phone: sync with the paired Mac now.
    pub async fn sync_now(&self, req: RequestId) -> Result<SyncStatus> {
        let sh = self.sh.clone();
        self.run(req, async move { sync::sync_now(&sh).await.map(|_| ()) }).await?;
        Ok(self.sync_status())
    }

    /// Completions while typing. A newer call cancels the one before it.
    pub async fn suggest(&self, req: RequestId, query: String) -> Result<Suggestions> {
        if let Some(prev) = self.last_suggest.lock().unwrap().replace(req) {
            self.cancel(prev);
        }
        let sh = self.sh.clone();
        self.run(req, async move {
            let q = query.trim().to_string();
            if q.is_empty() {
                return Ok(Suggestions { query, completions: vec![], items: vec![] });
            }
            let v = sh.api.suggestions(&q).await?;
            let s = parse::suggestions(&query, &v);
            let tracks: Vec<Track> =
                s.items.iter().filter_map(|i| if let Item::Song { track } = i { Some(track.clone()) } else { None }).collect();
            let _ = sh.store.remember_tracks(&tracks, now());
            Ok(s)
        })
        .await
    }

    /// The mood and genre tiles for Search. Kept for a week; the stored copy is used offline.
    pub async fn moods(&self, req: RequestId) -> Result<Vec<MoodGroup>> {
        let sh = self.sh.clone();
        self.run(req, async move {
            let cached: Option<(Vec<MoodGroup>, i64)> = sh
                .store
                .get_page("moods")?
                .and_then(|(j, at)| serde_json::from_str(&j).ok().map(|g| (g, at)));
            if let Some((g, at)) = &cached {
                if now() - at < 7 * 24 * 3600 {
                    return Ok(g.clone());
                }
            }
            let fetched = async {
                let v = sh.api.browse("FEmusic_moods_and_genres", false).await?;
                let g = parse::moods(&v);
                if g.is_empty() {
                    sh.save_failed("moods", &v);
                    return Err(CoreError::Parse { detail: "no moods or genres on the page".into() });
                }
                Ok(g)
            }
            .await;
            match (fetched, cached) {
                (Ok(g), _) => {
                    let _ = sh.store.put_page("moods", &serde_json::to_string(&g).unwrap_or_default(), now());
                    Ok(g)
                }
                (Err(_), Some((g, _))) => Ok(g),
                (Err(e), None) => Err(e),
            }
        })
        .await
    }

    /// Every set of lyrics on offer for the song, to choose from.
    pub async fn lyrics_versions(&self, req: RequestId, track: String, query: Option<String>) -> Result<Vec<LyricsVersion>> {
        let sh = self.sh.clone();
        self.run(req, async move {
            let t = sh.track(&track).await?;
            lyrics::versions(&sh.api, &t, query).await
        })
        .await
    }

    pub async fn page(&self, req: RequestId, id: PageId, policy: CachePolicy) -> Result<Page> {
        let sh = self.sh.clone();
        self.run(req, async move { sh.page(id, policy).await }).await
    }

    pub async fn stream(&self, req: RequestId, track: String, refresh: bool) -> Result<AudioStream> {
        let sh = self.sh.clone();
        self.run(req, async move { sh.streams.lookup(&track, refresh).await }).await
    }

    /// Resolve the catalog recording before choosing a local cache entry or fetching a stream.
    pub async fn audio_recording(&self, req: RequestId, track: Track, online: bool) -> Result<String> {
        let sh = self.sh.clone();
        self.run(req, async move { Ok(sh.audio_recording(track, online).await) }).await
    }

    pub fn cached_audio_recording(&self, track_id: String) -> Option<String> {
        self.sh.known_recording(&track_id)
    }

    /// Listen in the smallest audio there is (true), or the best (false). Used by the Mac app;
    /// on Android the resolver picks the quality itself.
    pub fn set_saver(&self, on: bool) {
        self.sh.streams.set_saver(on);
    }

    /// A link in a chosen quality, for a download.
    pub async fn stream_as(&self, req: RequestId, track: String, low: bool, refresh: bool) -> Result<AudioStream> {
        let sh = self.sh.clone();
        self.run(req, async move { sh.streams.lookup_as(&track, low, refresh).await }).await
    }

    pub async fn lyrics(&self, req: RequestId, track: String) -> Result<Option<Lyrics>> {
        let sh = self.sh.clone();
        self.run(req, async move { sh.lyrics(track).await }).await
    }

    /// Songs for a radio started from this one (the song itself first).
    pub async fn radio(&self, req: RequestId, track: String) -> Result<Vec<Track>> {
        let sh = self.sh.clone();
        self.run(req, async move {
            let v = sh.api.next(&track, Some(&format!("RDAMVM{track}"))).await?;
            let tracks = parse::watch_queue(&v);
            if tracks.is_empty() {
                sh.save_failed("radio", &v);
                return Err(CoreError::Parse { detail: "the radio had no readable songs".into() });
            }
            let _ = sh.store.remember_tracks(&tracks, now());
            Ok(tracks)
        })
        .await
    }

    /// Whose account is signed in: the name, the handle and the photo, for Settings.
    pub async fn account(&self, req: RequestId) -> Result<Account> {
        let sh = self.sh.clone();
        self.run(req, async move {
            let v = sh.api.account_menu().await?;
            parse::account(&v).ok_or_else(|| CoreError::Parse { detail: "the account had no name".into() })
        })
        .await
    }

    /// Never retried automatically.
    pub async fn set_liked(&self, track: String, liked: bool) -> Result<()> {
        let sh = self.sh.clone();
        let id = self.internal_ids.fetch_add(1, Ordering::Relaxed);
        self.run(id, async move {
            let before = sh.store.liked_ids().map(|v| v.contains(&track)).unwrap_or(false);
            sh.store.set_liked(&track, liked, now())?;
            if !sh.api.signed_in() {
                sh.store.set_liked(&track, before, now())?;
                return Err(CoreError::SignedOut);
            }
            if let Err(e) = sh.api.set_liked(&track, liked).await {
                sh.store.set_liked(&track, before, now())?;
                return Err(e);
            }
            sh.store.drop_page("liked")?;
            Ok(())
        })
        .await
    }

    pub async fn helper_status(&self) -> HelperStatus {
        let sh = self.sh.clone();
        let id = self.internal_ids.fetch_add(1, Ordering::Relaxed);
        self.run(id, async move { Ok(updater::status(&sh.streams).await) }).await.unwrap_or(HelperStatus {
            ytdlp_version: None,
            deno_present: false,
            python: None,
            updated: false,
            message: "status check failed".into(),
        })
    }

    /// Install missing helpers and update yt-dlp if a new release is out.
    pub async fn update_helpers(&self) -> Result<HelperStatus> {
        let sh = self.sh.clone();
        let id = self.internal_ids.fetch_add(1, Ordering::Relaxed);
        self.run(id, async move { updater::update(&sh.api.http(), &sh.streams).await }).await
    }

    /// Go back to the yt-dlp release before the last update.
    pub async fn rollback_helpers(&self) -> Result<HelperStatus> {
        let sh = self.sh.clone();
        let id = self.internal_ids.fetch_add(1, Ordering::Relaxed);
        self.run(id, async move {
            updater::rollback(sh.streams.helpers_dir())?;
            sh.streams.restart().await;
            Ok(updater::status(&sh.streams).await)
        })
        .await
    }
}

impl Core {
    /// Run on the core's own runtime, cancellable by request id. A panic becomes an error.
    async fn run<T: Send + 'static>(
        &self,
        req: RequestId,
        fut: impl std::future::Future<Output = Result<T>> + Send + 'static,
    ) -> Result<T> {
        let handle = self.rt.spawn(fut);
        self.tasks.lock().unwrap().insert(req, handle.abort_handle());
        let out = handle.await;
        self.tasks.lock().unwrap().remove(&req);
        match out {
            Ok(r) => r,
            Err(e) if e.is_cancelled() => Err(CoreError::Cancelled),
            Err(e) => Err(CoreError::Internal { detail: format!("core task failed: {e}") }),
        }
    }
}

impl Shared {
    #[cfg(test)]
    pub(crate) fn for_tests(device: &str) -> Arc<Self> {
        let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();
        let handle = rt.handle().clone();
        std::mem::forget(rt);
        Arc::new(Shared {
            api: api::Api::new().unwrap(),
            store: store::Store::memory().unwrap(),
            streams: Arc::new(stream::Streams::new(std::env::temp_dir(), None)),
            queue: Mutex::new(queue::Queue::default()),
            pages: SingleFlight::new(),
            recordings: SingleFlight::new(),
            failed_dir: std::env::temp_dir(),
            backoff_until: AtomicI64::new(0),
            rt: handle,
            device: device.into(),
            playing: AtomicBool::new(false),
            last_active: AtomicI64::new(0),
            generation: AtomicU64::new(0),
            handoff_generation: AtomicU64::new(0),
            pairing: Mutex::new(None),
            last_sync: Mutex::new(None),
            server_port: Mutex::new(None),
            link: link::Hub::default(),
        })
    }

    /// Only the one song: the player asks for the next one once this one plays, so the two
    /// don't compete for the connection, and YouTube sees a third of the requests.
    fn prepare_current(&self) {
        let id = {
            let snap = self.queue.lock().unwrap().snapshot();
            snap.current.map(|c| snap.entries[c as usize].track.id.clone())
        };
        let ids = id.and_then(|id| self.known_recording(&id)).into_iter().collect();
        self.streams.prepare(&self.rt, ids);
    }

    fn known_recording(&self, id: &str) -> Option<String> {
        if self.store.track(id).ok().flatten().is_some_and(|t| t.catalog_audio == Some(true)) {
            return Some(id.to_owned());
        }
        self.cached_recording(id).map(|(id, _)| id)
    }

    fn cached_recording(&self, id: &str) -> Option<(String, i64)> {
        let (json, at) = self.store.get_page(&format!("recording:{id}")).ok().flatten()?;
        Some((serde_json::from_str(&json).ok()?, at))
    }

    /// The catalog search comes before the link, so a slow one must not hold the music up.
    async fn audio_recording(self: &Arc<Self>, mut track: Track, online: bool) -> String {
        if track.catalog_audio == Some(true) {
            return track.id;
        }
        if let Ok(Some(stored)) = self.store.track(&track.id) {
            if stored.catalog_audio == Some(true) {
                return track.id;
            }
            if track.artists.is_empty() {
                track = stored;
            }
        }
        let cached = self.cached_recording(&track.id);
        if let Some((id, at)) = &cached {
            let lifetime = if id == &track.id { SEARCH_FRESH_SECS } else { 7 * 24 * 3600 };
            if now() - at < lifetime {
                return id.clone();
            }
        }
        let fallback = cached.map(|(id, _)| id).unwrap_or_else(|| track.id.clone());
        if !online || self.backing_off().is_some() || self.streams.quiet_secs() > 0 {
            return fallback;
        }
        let Some(query) = recording::query(&track) else { return fallback };
        let sh = self.clone();
        let instead = fallback.clone();
        // On its own task: when it takes too long for this play, the answer is there for the next.
        let me = self.clone();
        let search = self.rt.spawn(async move { me.recordings.run(track.id.clone(), || async move {
            let response = match sh.api.search(&query, SearchFilter::Songs).await {
                Ok(response) => response,
                Err(error) => {
                    sh.note_error(&error);
                    return fallback;
                }
            };
            let Ok(page) = parse::search(&query, SearchFilter::Songs, &response) else { return fallback };
            let id = if let Some(candidate) = recording::preferred(&track, &page) {
                let _ = sh.store.remember_tracks(std::slice::from_ref(candidate), now());
                candidate.id.clone()
            } else {
                track.id.clone()
            };
            if let Ok(json) = serde_json::to_string(&id) {
                let _ = sh.store.put_page(&format!("recording:{}", track.id), &json, now());
            }
            id
        }).await });
        match tokio::time::timeout(RECORDING_WAIT, search).await {
            Ok(Ok(id)) => id,
            _ => instead,
        }
    }

    fn backing_off(&self) -> Option<u64> {
        let until = self.backoff_until.load(Ordering::Relaxed);
        let n = now();
        (until > n).then(|| (until - n) as u64)
    }

    fn note_error(&self, e: &CoreError) {
        if let CoreError::RateLimited { retry_after_secs } = e {
            self.backoff_until.store(now() + *retry_after_secs as i64, Ordering::Relaxed);
        }
    }

    /// Keep the raw response so a new parser test can be written from it.
    fn save_failed(&self, what: &str, v: &serde_json::Value) {
        let safe: String = what.chars().map(|c| if c.is_ascii_alphanumeric() { c } else { '_' }).collect();
        let p = self.failed_dir.join(format!("{}-{}.json", safe, now()));
        let _ = std::fs::write(p, serde_json::to_vec_pretty(v).unwrap_or_default());
    }

    async fn search(&self, query: String, filter: SearchFilter) -> Result<SearchPage> {
        let q = query.trim().to_string();
        if q.is_empty() {
            return Ok(SearchPage { query, filter, shelves: vec![], skipped: 0, from_cache: false });
        }
        let key = format!("search:{filter:?}:{}", q.to_lowercase());
        let cached: Option<(SearchPage, i64)> = self
            .store
            .get_page(&key)?
            .and_then(|(j, at)| serde_json::from_str::<SearchPage>(&j).ok().map(|p| (p, at)));
        if let Some((p, at)) = &cached {
            if now() - at < SEARCH_FRESH_SECS {
                return Ok(SearchPage { from_cache: true, ..p.clone() });
            }
        }
        let result = match self.backing_off() {
            Some(s) => Err(CoreError::RateLimited { retry_after_secs: s }),
            None => match self.api.search(&q, filter).await {
                Ok(v) => parse::search(&q, filter, &v).inspect_err(|_| self.save_failed(&key, &v)),
                Err(e) => Err(e),
            },
        };
        match result {
            Ok(p) => {
                let n = now();
                let tracks: Vec<Track> = p
                    .shelves
                    .iter()
                    .flat_map(|s| &s.items)
                    .filter_map(|i| if let Item::Song { track } = i { Some(track.clone()) } else { None })
                    .collect();
                let _ = self.store.remember_tracks(&tracks, n);
                let _ = self.store.put_page(&key, &serde_json::to_string(&p).unwrap_or_default(), n);
                Ok(p)
            }
            Err(e) => {
                self.note_error(&e);
                if let Some((p, _)) = cached {
                    return Ok(SearchPage { from_cache: true, ..p });
                }
                if e.is_network() {
                    // Offline: search everything seen so far by name.
                    let local = self.store.search_tracks(&q, 50)?;
                    if !local.is_empty() {
                        return Ok(SearchPage {
                            query: q,
                            filter,
                            shelves: vec![Shelf {
                                title: "Songs (offline)".into(),
                                style: ShelfStyle::List,
                                items: local.into_iter().map(|t| Item::Song { track: t }).collect(),
                            }],
                            skipped: 0,
                            from_cache: true,
                        });
                    }
                }
                Err(e)
            }
        }
    }

    fn cached_page(&self, id: &PageId) -> Option<Page> {
        let (json, at) = self.store.get_page(&id.cache_key()).ok().flatten()?;
        let mut p: Page = serde_json::from_str(&json).ok()?;
        p.fetched_at = at;
        p.from_cache = true;
        p.stale = now() - at > id.fresh_for();
        p.offline = false;
        Some(p)
    }

    async fn page(self: Arc<Self>, id: PageId, policy: CachePolicy) -> Result<Page> {
        if id == PageId::History {
            return Ok(Page {
                id,
                title: "History".into(),
                subtitle: "Played on this Mac".into(),
                description: None,
                thumbnail: None,
                tracks: self.store.history(500)?,
                shelves: vec![],
                skipped: 0,
                fetched_at: now(),
                from_cache: true,
                stale: false,
                offline: false,
            });
        }
        if id.needs_session() && !self.api.signed_in() {
            return Err(CoreError::SignedOut);
        }
        let cached = self.cached_page(&id);
        match policy {
            CachePolicy::CacheOnly => return cached.ok_or(CoreError::NotCached),
            CachePolicy::PreferCache => {
                if let Some(p) = &cached {
                    if !p.stale {
                        return Ok(p.clone());
                    }
                }
            }
            CachePolicy::Network => {}
        }
        let fetched = match self.backing_off() {
            Some(s) => Err(CoreError::RateLimited { retry_after_secs: s }),
            None => {
                let me = self.clone();
                let id2 = id.clone();
                self.pages.run(id.cache_key(), move || async move { me.fetch_page(id2).await }).await
            }
        };
        match fetched {
            Ok(p) => Ok(p),
            Err(e) => {
                self.note_error(&e);
                match cached {
                    Some(mut p) if !matches!(e, CoreError::SignedOut | CoreError::NotFound) => {
                        p.offline = e.is_network();
                        Ok(p)
                    }
                    _ => Err(e),
                }
            }
        }
    }

    async fn fetch_page(self: Arc<Self>, id: PageId) -> Result<Page> {
        let signed = self.api.signed_in();
        let mut params = None;
        let (browse_id, needs_auth, paged) = match &id {
            PageId::Home => ("FEmusic_home".to_string(), false, false),
            PageId::Album { id } => (id.clone(), false, false),
            PageId::Artist { id } => (id.clone(), false, false),
            PageId::Playlist { id } => {
                (if id.starts_with("VL") { id.clone() } else { format!("VL{id}") }, false, true)
            }
            PageId::LikedSongs => ("VLLM".into(), true, true),
            PageId::LibraryPlaylists => ("FEmusic_liked_playlists".into(), true, false),
            PageId::LibraryAlbums => ("FEmusic_liked_albums".into(), true, false),
            PageId::History => unreachable!(),
            PageId::Category { params: p, .. } => {
                params = Some(p.clone());
                ("FEmusic_moods_and_genres_category".into(), false, false)
            }
        };
        let use_auth = needs_auth || (signed && matches!(id, PageId::Home | PageId::Playlist { .. }));
        let v = match &params {
            Some(p) => self.api.browse_with(&browse_id, p, use_auth).await?,
            None => self.api.browse(&browse_id, use_auth).await?,
        };
        let n = now();
        let mut p = match parse::page(&id, &v, n) {
            Ok(p) => p,
            Err(e) => {
                self.save_failed(&id.cache_key(), &v);
                return Err(e);
            }
        };
        if paged {
            let mut token = parse::continuation(&v);
            let mut stats = parse::Stats::default();
            for _ in 0..MAX_CONTINUATIONS {
                let Some(t) = token.take() else { break };
                let Ok(more) = self.api.browse_continuation(&t, use_auth).await else { break };
                let extra = parse::continuation_tracks(&more, &mut stats);
                if extra.is_empty() {
                    break;
                }
                p.tracks.extend(extra);
                token = parse::continuation(&more);
            }
            p.skipped += stats.skipped;
        }
        if id == PageId::LikedSongs {
            let ids: Vec<String> = p.tracks.iter().map(|t| t.id.clone()).collect();
            let _ = self.store.replace_liked(&ids, n);
            if p.title.is_empty() {
                p.title = "Liked Songs".into();
            }
        }
        if p.title.is_empty() {
            p.title = match id {
                PageId::Home => "Home".into(),
                PageId::LibraryPlaylists => "Playlists".into(),
                PageId::LibraryAlbums => "Albums".into(),
                PageId::Category { ref title, .. } => title.clone(),
                _ => String::new(),
            };
        }
        let _ = self.store.remember_page(&p, n);
        let _ = self.store.put_page(&id.cache_key(), &serde_json::to_string(&p).unwrap_or_default(), n);
        Ok(p)
    }

    async fn track(&self, track_id: &str) -> Result<Track> {
        if let Some(t) = self.store.track(track_id)? {
            return Ok(t);
        }
        let v = self.api.next(track_id, None).await?;
        parse::watch_queue(&v).into_iter().find(|t| t.id == track_id).ok_or(CoreError::NotFound)
    }

    async fn lyrics(&self, track_id: String) -> Result<Option<Lyrics>> {
        if let Some((l, at, pinned)) = self.store.lyrics(&track_id)? {
            if pinned || now() - at < LYRICS_FRESH_SECS {
                return Ok(l);
            }
        }
        let track = self.track(&track_id).await?;
        let l = lyrics::fetch(&self.api, &track).await?;
        self.store.put_lyrics(&track_id, l.as_ref(), now(), false)?;
        Ok(l)
    }
}
