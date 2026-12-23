//! The live link between the Mac and the phone: one connection that stays open while the
//! phone's app is running, so each side sees at once what the other plays and can control it.
//!
//! The phone connects to the Mac's sync port and asks for `/link`. Both prove they hold the
//! pairing token without sending it: the keys for the connection are derived from the token
//! and two fresh random numbers, and everything after the handshake is sealed with them.
//!
//! Music moves between devices as a handover. The device that has it sends its queue and
//! position and *keeps playing*; it stops only when the other one says it has started. If
//! the other one can't play the song, nothing is lost.

use std::collections::BTreeMap;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use rand::Rng;
use ring::aead::{Aad, LessSafeKey, Nonce, UnboundKey, CHACHA20_POLY1305};
use serde::{Deserialize, Serialize};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::tcp::{OwnedReadHalf, OwnedWriteHalf};
use tokio::net::TcpStream;
use tokio::sync::{mpsc, Notify};

use crate::error::{CoreError, Result};
use crate::model::Track;
use crate::util::now;
use crate::{Core, Shared};

const MAX_FRAME: usize = 16 << 20;
const PING_EVERY: Duration = Duration::from_secs(20);
/// Nothing heard for this long: the other device is gone.
const SILENCE: Duration = Duration::from_secs(50);
const HANDSHAKE: Duration = Duration::from_secs(8);
/// A handover that hasn't started by now isn't going to.
const TAKE_WITHIN: Duration = Duration::from_secs(60);

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum LinkStatus {
    Idle,
    Loading,
    Playing,
    Paused,
    Buffering,
    Failed,
}

/// What a device is playing.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct LinkState {
    pub track: Option<Track>,
    pub status: LinkStatus,
    /// Why it failed, when it did.
    pub message: Option<String>,
    pub position_secs: f64,
    pub duration_secs: f64,
    /// 0 to 1.
    pub volume: f64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Enum)]
pub enum LinkCommand {
    Play,
    Pause,
    Next,
    Previous,
    Seek { secs: f64 },
    SetVolume { level: f64 },
}

/// A device that is connected right now.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct LinkPeer {
    pub id: String,
    pub name: String,
    pub state: Option<LinkState>,
    /// Goes up with every state that arrives, so a position can be counted on from then.
    pub serial: u64,
}

/// What the app does about the other device. Called on a background thread.
#[uniffi::export(with_foreign)]
pub trait LinkListener: Send + Sync {
    /// Connected devices and what they play, whenever any of it changes.
    fn peers(&self, peers: Vec<LinkPeer>);
    /// The other device asks this one to do something.
    fn command(&self, command: LinkCommand);
    /// The other device wants this one's music: answer with `link_hand_over`.
    fn give(&self, to: String);
    /// The other device's queue is now this one's: play it from here. With `running`, the
    /// music is still playing over there and has moved on by the time since this call.
    fn take(&self, from: String, position_secs: f64, running: bool);
    /// The other device has started playing what was handed over: stop here.
    fn taken(&self, by: String);
    /// It couldn't: keep playing here.
    fn refused(&self, by: String, reason: String);
}

#[derive(Debug, Clone, Serialize, Deserialize)]
enum Msg {
    Hello { name: String },
    State(LinkState),
    Command(LinkCommand),
    Give,
    Handover { queue: String, position: f64, running: bool },
    Took,
    Refused { reason: String },
    Ping,
    Pong,
}

struct Conn {
    name: String,
    state: Option<LinkState>,
    serial: u64,
    /// Which connection this is, so an old one closing doesn't remove its replacement.
    number: u64,
    tx: mpsc::UnboundedSender<Msg>,
}

#[derive(Default)]
pub(crate) struct Hub {
    listener: Mutex<Option<Arc<dyn LinkListener>>>,
    conns: Mutex<BTreeMap<String, Conn>>,
    /// This device's own state and when it was told.
    local: Mutex<Option<(LinkState, Instant)>>,
    /// Music being taken over: from whom, which song, since when.
    taking: Mutex<Option<(String, String, Instant)>>,
    numbers: AtomicU64,
    /// Phone: keep a connection to the Mac.
    wanted: AtomicBool,
    started: AtomicBool,
    wake: Notify,
}

impl Hub {
    fn listener(&self) -> Option<Arc<dyn LinkListener>> {
        self.listener.lock().unwrap().clone()
    }

    pub(crate) fn peers(&self) -> Vec<LinkPeer> {
        self.conns
            .lock()
            .unwrap()
            .iter()
            .map(|(id, c)| LinkPeer { id: id.clone(), name: c.name.clone(), state: c.state.clone(), serial: c.serial })
            .collect()
    }

    fn changed(&self) {
        if let Some(l) = self.listener() {
            l.peers(self.peers());
        }
    }

    fn send(&self, to: &str, m: Msg) -> bool {
        self.conns.lock().unwrap().get(to).is_some_and(|c| c.tx.send(m).is_ok())
    }

    /// This device's state as of now; while playing, the position has moved on since.
    fn local_now(&self) -> Option<LinkState> {
        self.local.lock().unwrap().as_ref().map(|(s, at)| {
            let mut s = s.clone();
            if s.status == LinkStatus::Playing {
                s.position_secs += at.elapsed().as_secs_f64();
            }
            s
        })
    }

    pub(crate) fn set_listener(&self, l: Option<Arc<dyn LinkListener>>) {
        *self.listener.lock().unwrap() = l;
        self.changed();
    }

    pub(crate) fn publish(&self, s: LinkState) {
        let answer = {
            let mut t = self.taking.lock().unwrap();
            let answer = t.as_ref().and_then(|(from, song, since)| {
                let same = s.track.as_ref().is_some_and(|x| &x.id == song);
                match s.status {
                    _ if since.elapsed() > TAKE_WITHIN => Some((from.clone(), Msg::Refused { reason: "It took too long to start.".into() })),
                    LinkStatus::Playing if same => Some((from.clone(), Msg::Took)),
                    LinkStatus::Failed if same => {
                        Some((from.clone(), Msg::Refused { reason: s.message.clone().unwrap_or_else(|| "The song couldn't be played.".into()) }))
                    }
                    _ => None,
                }
            });
            if answer.is_some() {
                *t = None;
            }
            answer
        };
        *self.local.lock().unwrap() = Some((s.clone(), Instant::now()));
        for c in self.conns.lock().unwrap().values() {
            let _ = c.tx.send(Msg::State(s.clone()));
        }
        if let Some((to, m)) = answer {
            self.send(&to, m);
        }
    }

    pub(crate) fn command(&self, to: &str, c: LinkCommand) -> bool {
        self.send(to, Msg::Command(c))
    }

    pub(crate) fn ask(&self, from: &str) -> bool {
        self.send(from, Msg::Give)
    }

    pub(crate) fn want(&self, on: bool) {
        self.wanted.store(on, Ordering::SeqCst);
        if !on {
            self.drop_all();
        }
        self.wake.notify_one();
    }

    pub(crate) fn poke(&self) {
        self.wake.notify_one();
    }

    /// Close every connection, for example because the devices were unpaired.
    pub(crate) fn drop_all(&self) {
        let had = {
            let mut c = self.conns.lock().unwrap();
            let had = !c.is_empty();
            c.clear();
            had
        };
        if had {
            self.changed();
        }
    }
}

// ----- keys -----

/// Says which pairing this is without giving the token away.
fn link_id(token: &str) -> String {
    use sha2::Digest;
    let mut h = sha2::Sha256::new();
    h.update(b"humset link id v1");
    h.update(token.as_bytes());
    hex::encode(h.finalize())
}

struct Seal {
    key: LessSafeKey,
    count: u64,
}

impl Seal {
    fn nonce(&mut self) -> Nonce {
        let mut n = [0u8; 12];
        n[4..].copy_from_slice(&self.count.to_be_bytes());
        self.count += 1;
        Nonce::assume_unique_for_key(n)
    }

    fn seal(&mut self, m: &Msg) -> Option<Vec<u8>> {
        let mut data = serde_json::to_vec(m).ok()?;
        let n = self.nonce();
        self.key.seal_in_place_append_tag(n, Aad::empty(), &mut data).ok()?;
        let mut out = (data.len() as u32).to_be_bytes().to_vec();
        out.extend(data);
        Some(out)
    }

    fn open(&mut self, mut data: Vec<u8>) -> Option<Vec<u8>> {
        let n = self.nonce();
        let len = self.key.open_in_place(n, Aad::empty(), &mut data).ok()?.len();
        data.truncate(len);
        Some(data)
    }
}

struct KeyLen;
impl ring::hkdf::KeyType for KeyLen {
    fn len(&self) -> usize {
        32
    }
}

/// A key for each direction: (phone to Mac, Mac to phone).
fn keys(token: &str, phone: &[u8; 32], mac: &[u8; 32]) -> (Seal, Seal) {
    let salt = ring::hkdf::Salt::new(ring::hkdf::HKDF_SHA256, &[phone.as_slice(), mac.as_slice()].concat());
    let prk = salt.extract(token.as_bytes());
    let key = |label: &[u8]| {
        let mut k = [0u8; 32];
        prk.expand(&[label], KeyLen).and_then(|o| o.fill(&mut k)).expect("32 bytes");
        Seal { key: LessSafeKey::new(UnboundKey::new(&CHACHA20_POLY1305, &k).expect("32-byte key")), count: 0 }
    };
    (key(b"humset link v1 phone to mac"), key(b"humset link v1 mac to phone"))
}

fn number(h: &str) -> Option<[u8; 32]> {
    hex::decode(h).ok()?.try_into().ok()
}

// ----- one open connection -----

async fn read(r: &mut OwnedReadHalf, seal: &mut Seal) -> Option<Vec<u8>> {
    let mut len = [0u8; 4];
    r.read_exact(&mut len).await.ok()?;
    let len = u32::from_be_bytes(len) as usize;
    if len > MAX_FRAME {
        return None;
    }
    let mut data = vec![0u8; len];
    r.read_exact(&mut data).await.ok()?;
    seal.open(data)
}

async fn write(w: &mut OwnedWriteHalf, seal: &mut Seal, m: &Msg) -> Option<()> {
    let data = seal.seal(m)?;
    tokio::time::timeout(Duration::from_secs(10), w.write_all(&data)).await.ok()?.ok()
}

/// Run a connection until it closes. Returns whether it ever worked.
async fn run(sh: &Arc<Shared>, stream: TcpStream, id: String, mut out: Seal, mut inn: Seal, pings: bool) -> bool {
    let _ = stream.set_nodelay(true);
    let (mut r, mut w) = stream.into_split();
    // Each side's first message is sealed, which proves it holds the token.
    if write(&mut w, &mut out, &Msg::Hello { name: sh.device.clone() }).await.is_none() {
        return false;
    }
    let name = match tokio::time::timeout(HANDSHAKE, read(&mut r, &mut inn)).await {
        Ok(Some(d)) => match serde_json::from_slice(&d) {
            Ok(Msg::Hello { name }) => name,
            _ => return false,
        },
        _ => return false,
    };
    let hub = &sh.link;
    let (tx, mut rx) = mpsc::unbounded_channel();
    let this = hub.numbers.fetch_add(1, Ordering::Relaxed) + 1;
    if let Some(s) = hub.local_now() {
        let _ = tx.send(Msg::State(s));
    }
    // Replaces an older connection from the same device, whose channel closes with it.
    hub.conns.lock().unwrap().insert(id.clone(), Conn { name, state: None, serial: 0, number: this, tx: tx.clone() });
    hub.changed();

    let writer = async {
        let mut ping = tokio::time::interval_at(tokio::time::Instant::now() + PING_EVERY, PING_EVERY);
        loop {
            let m = tokio::select! {
                m = rx.recv() => match m { Some(m) => m, None => break },
                _ = ping.tick(), if pings => Msg::Ping,
            };
            if write(&mut w, &mut out, &m).await.is_none() {
                break;
            }
        }
    };
    let weak = tx.downgrade();
    drop(tx);
    let reader = async {
        while let Ok(Some(data)) = tokio::time::timeout(SILENCE, read(&mut r, &mut inn)).await {
            // A message this version doesn't know is skipped, not an error.
            let Ok(m) = serde_json::from_slice::<Msg>(&data) else { continue };
            if let Msg::Ping = m {
                let Some(tx) = weak.upgrade() else { break };
                let _ = tx.send(Msg::Pong);
            } else {
                received(sh, &id, m);
            }
        }
    };
    tokio::select! { _ = writer => {}, _ = reader => {} }
    let removed = {
        let mut c = hub.conns.lock().unwrap();
        let mine = c.get(&id).is_some_and(|c| c.number == this);
        if mine {
            c.remove(&id);
        }
        mine
    };
    if removed {
        hub.changed();
    }
    true
}

fn received(sh: &Arc<Shared>, from: &str, m: Msg) {
    let hub = &sh.link;
    let l = hub.listener();
    match m {
        Msg::State(s) => {
            if let Some(c) = hub.conns.lock().unwrap().get_mut(from) {
                c.state = Some(s);
                c.serial += 1;
            }
            hub.changed();
        }
        Msg::Command(c) => {
            if let Some(l) = l {
                l.command(c);
            }
        }
        Msg::Give => {
            if let Some(l) = l {
                l.give(from.to_string());
            }
        }
        Msg::Handover { queue, position, running } => {
            let Some(song) = sh.adopt_queue(&queue, position) else {
                hub.send(from, Msg::Refused { reason: "There was nothing to play.".into() });
                return;
            };
            *hub.taking.lock().unwrap() = Some((from.to_string(), song, Instant::now()));
            if let Some(l) = l {
                l.take(from.to_string(), position, running);
            }
        }
        Msg::Took => {
            if let Some(l) = l {
                l.taken(from.to_string());
            }
        }
        Msg::Refused { reason } => {
            if let Some(l) = l {
                l.refused(from.to_string(), reason);
            }
        }
        Msg::Hello { .. } | Msg::Ping | Msg::Pong => {}
    }
}

impl Shared {
    /// Make another device's queue this one's. Returns the current song's id.
    fn adopt_queue(&self, json: &str, position: f64) -> Option<String> {
        let q: crate::queue::Queue = serde_json::from_str(json).ok()?;
        let snap = q.snapshot();
        let song = snap.entries.get(snap.current? as usize)?.track.id.clone();
        {
            let mut mine = self.queue.lock().unwrap();
            *mine = q;
            let _ = self.store.save_queue(&mine, now());
        }
        self.note_handoff(position);
        self.prepare_current();
        Some(song)
    }

    /// Offer this device's queue to the other one, which starts it from `position`.
    pub(crate) fn hand_over(&self, to: &str, position: f64, running: bool) -> bool {
        let queue = {
            let q = self.queue.lock().unwrap();
            serde_json::to_string(&*q).unwrap_or_default()
        };
        self.link.send(to, Msg::Handover { queue, position: position.max(0.0), running })
    }
}

// ----- the Mac's side -----

/// A connection that asked for `/link`, with the phone's half of the handshake checked.
pub(crate) struct Upgrade {
    stream: TcpStream,
    id: String,
    up: Seal,
    down: Seal,
}

/// Answer a phone's `/link` request. `ask` is "<link id>.<phone's random number>".
pub(crate) async fn accept(sh: &Shared, mut stream: TcpStream, ask: &str) -> Option<Upgrade> {
    let found = ask.split_once('.').and_then(|(id, n)| {
        let token = sh.store.peer_tokens().ok()?.into_iter().find(|t| link_id(t) == id)?;
        Some((id.to_string(), token, number(n)?))
    });
    let Some((id, token, phone)) = found else {
        let _ = stream.write_all(b"HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").await;
        return None;
    };
    let mac: [u8; 32] = rand::rng().random();
    let head = format!(
        "HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: humset-link\r\nX-Humset-Link: {}\r\n\r\n",
        hex::encode(mac)
    );
    stream.write_all(head.as_bytes()).await.ok()?;
    let (up, down) = keys(&token, &phone, &mac);
    Some(Upgrade { stream, id, up, down })
}

pub(crate) async fn serve(sh: &Arc<Shared>, u: Upgrade) {
    run(sh, u.stream, u.id, u.down, u.up, true).await;
}

// ----- the phone's side -----

enum Try {
    /// Not paired, or the Mac no longer knows this phone: no use trying until something changes.
    Hopeless,
    Failed,
    Closed,
}

async fn connect(sh: &Arc<Shared>) -> Try {
    let get = |k: &str| sh.store.get(k).ok().flatten();
    let (Some(token), Some(host)) = (get("sync.token"), get("sync.host")) else { return Try::Hopeless };
    let port: u16 = get("sync.port").and_then(|p| p.parse().ok()).unwrap_or(crate::sync::PORT);
    let phone: [u8; 32] = rand::rng().random();
    let shake = async {
        let mut s = TcpStream::connect((host.as_str(), port)).await.ok()?;
        let ask = format!(
            "GET /link HTTP/1.1\r\nHost: humset\r\nConnection: Upgrade\r\nUpgrade: humset-link\r\nX-Humset-Link: {}.{}\r\n\r\n",
            link_id(&token),
            hex::encode(phone)
        );
        s.write_all(ask.as_bytes()).await.ok()?;
        // Byte by byte, so nothing of the sealed part after the header is swallowed.
        let mut head = Vec::new();
        while !head.ends_with(b"\r\n\r\n") {
            if head.len() > 4096 {
                return None;
            }
            head.push(s.read_u8().await.ok()?);
        }
        Some((s, String::from_utf8_lossy(&head).to_string()))
    };
    let Ok(Some((stream, head))) = tokio::time::timeout(HANDSHAKE, shake).await else { return Try::Failed };
    if head.starts_with("HTTP/1.1 401") {
        return Try::Hopeless;
    }
    let mac = head
        .starts_with("HTTP/1.1 101")
        .then(|| head.lines().find_map(|l| l.strip_prefix("X-Humset-Link: ")))
        .flatten()
        .and_then(|h| number(h.trim()));
    let Some(mac) = mac else { return Try::Failed };
    let (up, down) = keys(&token, &phone, &mac);
    if run(sh, stream, "mac".into(), up, down, false).await {
        Try::Closed
    } else {
        Try::Failed
    }
}

/// Phone: stay connected to the Mac for as long as the app wants that.
pub(crate) fn keep(sh: &Arc<Shared>) {
    if sh.link.started.swap(true, Ordering::SeqCst) {
        return;
    }
    let sh2 = sh.clone();
    sh.rt.spawn(async move {
        let sh = sh2;
        let mut wait = 1u64;
        loop {
            if !sh.link.wanted.load(Ordering::SeqCst) {
                sh.link.wake.notified().await;
                continue;
            }
            match connect(&sh).await {
                Try::Hopeless => {
                    sh.link.wake.notified().await;
                    wait = 1;
                    continue;
                }
                Try::Closed => wait = 1,
                // Away from home this can go on for hours, so try less and less, but never
                // rarely while music plays.
                Try::Failed => wait = (wait * 2).min(if sh.playing.load(Ordering::Relaxed) { 15 } else { 180 }),
            }
            tokio::select! {
                _ = tokio::time::sleep(Duration::from_secs(wait)) => {}
                _ = sh.link.wake.notified() => wait = 1,
            }
        }
    });
}

#[uniffi::export]
impl Core {
    pub fn set_link_listener(&self, listener: Option<Arc<dyn LinkListener>>) {
        self.sh.link.set_listener(listener);
    }

    /// Tell the other device what this one plays: on every change, and after a jump within
    /// the song. Between those the other side counts the seconds itself.
    pub fn link_publish(&self, state: LinkState) {
        self.sh.link.publish(state);
    }

    /// Returns false when that device isn't connected.
    pub fn link_command(&self, to: String, command: LinkCommand) -> bool {
        self.sh.link.command(&to, command)
    }

    /// Ask the other device to hand its music to this one.
    pub fn link_ask(&self, from: String) -> bool {
        self.sh.link.ask(&from)
    }

    /// Hand this device's music over. Keep playing until `taken` comes back.
    pub fn link_hand_over(&self, to: String, position_secs: f64, running: bool) -> Result<()> {
        if self.sh.hand_over(&to, position_secs, running) {
            Ok(())
        } else {
            Err(CoreError::Sync { detail: "The other device isn't connected any more.".into() })
        }
    }

    /// Phone: keep a live connection to the paired Mac, or stop.
    pub fn link_keep(&self, on: bool) {
        self.sh.link.want(on);
        if on {
            keep(&self.sh);
        }
    }

    /// Phone: try again now, for example because the network came back.
    pub fn link_poke(&self) {
        self.sh.link.poke();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::QueueAction;

    #[derive(Default)]
    struct Log(Mutex<Vec<String>>, Mutex<Vec<LinkPeer>>);
    impl LinkListener for Log {
        fn peers(&self, p: Vec<LinkPeer>) {
            *self.1.lock().unwrap() = p;
        }
        fn command(&self, c: LinkCommand) {
            self.0.lock().unwrap().push(format!("{c:?}"));
        }
        fn give(&self, _: String) {
            self.0.lock().unwrap().push("give".into());
        }
        fn take(&self, _: String, at: f64, running: bool) {
            self.0.lock().unwrap().push(format!("take {at} {running}"));
        }
        fn taken(&self, _: String) {
            self.0.lock().unwrap().push("taken".into());
        }
        fn refused(&self, _: String, r: String) {
            self.0.lock().unwrap().push(format!("refused {r}"));
        }
    }
    impl Log {
        fn has(&self, s: &str) -> bool {
            self.0.lock().unwrap().iter().any(|x| x == s)
        }
        fn status(&self) -> Option<LinkStatus> {
            self.1.lock().unwrap().first().and_then(|p| p.state.as_ref().map(|s| s.status))
        }
    }

    async fn until(what: &str, f: impl Fn() -> bool) {
        for _ in 0..300 {
            if f() {
                return;
            }
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
        panic!("never happened: {what}");
    }

    fn track(id: &str) -> Track {
        Track { id: id.into(), title: id.into(), artists: vec![], album: None, duration_secs: Some(100), thumbnail: None, explicit: false, unavailable: false, catalog_audio: None }
    }

    fn state(id: &str, status: LinkStatus, at: f64) -> LinkState {
        LinkState { track: Some(track(id)), status, message: None, position_secs: at, duration_secs: 100.0, volume: 0.5 }
    }

    struct Pair {
        mac: Arc<Shared>,
        phone: Arc<Shared>,
        on_mac: Arc<Log>,
        on_phone: Arc<Log>,
    }

    async fn pair() -> Pair {
        let (mac, phone) = (Shared::for_tests("Mac"), Shared::for_tests("Phone"));
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(crate::sync::serve(mac.clone(), listener));
        let (code, _) = mac.new_pairing_code();
        crate::sync::pair(&phone, "127.0.0.1", port, &code).await.unwrap();
        let (on_mac, on_phone) = (Arc::new(Log::default()), Arc::new(Log::default()));
        mac.link.set_listener(Some(on_mac.clone()));
        phone.link.set_listener(Some(on_phone.clone()));
        phone.link.want(true);
        // `keep` spawns on the core's runtime; tests drive it on this one.
        let p = phone.clone();
        tokio::spawn(async move {
            loop {
                if let Try::Hopeless = connect(&p).await {
                    break;
                }
                tokio::time::sleep(Duration::from_millis(50)).await;
            }
        });
        let (m, p) = (on_mac.clone(), on_phone.clone());
        until("connected", || !m.1.lock().unwrap().is_empty() && !p.1.lock().unwrap().is_empty()).await;
        Pair { mac, phone, on_mac, on_phone }
    }

    fn block(f: impl std::future::Future<Output = ()>) {
        tokio::runtime::Builder::new_multi_thread().enable_all().build().unwrap().block_on(f);
    }

    #[test]
    fn states_and_commands_go_both_ways() {
        block(async {
            let t = pair().await;
            assert_eq!(t.on_mac.1.lock().unwrap()[0].name, "Phone");
            t.phone.link.publish(state("a", LinkStatus::Playing, 3.0));
            until("mac sees the phone play", || t.on_mac.status() == Some(LinkStatus::Playing)).await;
            let id = t.mac.link.peers()[0].id.clone();
            assert!(t.mac.link.command(&id, LinkCommand::Seek { secs: 12.0 }));
            until("phone told to seek", || t.on_phone.has("Seek { secs: 12.0 }")).await;
            t.mac.link.publish(state("b", LinkStatus::Paused, 0.0));
            until("phone sees the mac", || t.on_phone.status() == Some(LinkStatus::Paused)).await;
            assert!(t.phone.link.command("mac", LinkCommand::Play));
            until("mac told to play", || t.on_mac.has("Play")).await;
        });
    }

    #[test]
    fn music_moves_and_stops_only_once_the_other_side_plays() {
        block(async {
            let t = pair().await;
            t.phone.queue.lock().unwrap().apply(QueueAction::Replace { tracks: vec![track("x"), track("y")], start: 1 });
            // The Mac is busy with another song, and its old state must not count as a start.
            t.mac.playing.store(true, Ordering::Relaxed);
            let id = t.mac.link.peers()[0].id.clone();
            t.mac.link.ask(&id);
            until("phone asked", || t.on_phone.has("give")).await;
            assert!(t.phone.hand_over("mac", 42.0, true));
            until("mac takes it", || t.on_mac.has("take 42 true")).await;
            let snap = t.mac.queue.lock().unwrap().snapshot();
            assert_eq!((snap.entries.len(), snap.current), (2, Some(1)));
            t.mac.link.publish(state("old", LinkStatus::Playing, 9.0));
            t.mac.link.publish(state("y", LinkStatus::Loading, 42.0));
            tokio::time::sleep(Duration::from_millis(150)).await;
            assert!(!t.on_phone.has("taken"), "the phone must keep playing until the Mac does");
            t.mac.link.publish(state("y", LinkStatus::Playing, 42.0));
            until("phone told to stop", || t.on_phone.has("taken")).await;
        });
    }

    #[test]
    fn a_song_that_wont_play_there_stays_here() {
        block(async {
            let t = pair().await;
            t.phone.queue.lock().unwrap().apply(QueueAction::Replace { tracks: vec![track("x")], start: 0 });
            t.phone.hand_over("mac", 1.0, true);
            until("mac takes it", || t.on_mac.has("take 1 true")).await;
            let mut s = state("x", LinkStatus::Failed, 1.0);
            s.message = Some("No.".into());
            t.mac.link.publish(s);
            until("phone told", || t.on_phone.has("refused No.")).await;
            assert!(!t.on_phone.has("taken"));
            // Nothing queued: nothing to hand over.
            t.phone.queue.lock().unwrap().apply(QueueAction::Clear);
            t.phone.hand_over("mac", 0.0, false);
            until("phone told again", || t.on_phone.has("refused There was nothing to play.")).await;
        });
    }

    #[test]
    fn strangers_and_the_unpaired_stay_out() {
        block(async {
            let t = pair().await;
            let port: u16 = t.phone.store.get("sync.port").unwrap().unwrap().parse().unwrap();
            let stranger = Shared::for_tests("Stranger");
            for (k, v) in [("sync.token", "0000"), ("sync.host", "127.0.0.1"), ("sync.port", &port.to_string())] {
                stranger.store.set(k, Some(v)).unwrap();
            }
            assert!(matches!(connect(&stranger).await, Try::Hopeless));
            // Knowing the id (it can be overheard) isn't enough without the token.
            let token = t.phone.store.get("sync.token").unwrap().unwrap();
            let mut s = TcpStream::connect(("127.0.0.1", port)).await.unwrap();
            let ask = format!("GET /link HTTP/1.1\r\nX-Humset-Link: {}.{}\r\n\r\n", link_id(&token), "00".repeat(32));
            s.write_all(ask.as_bytes()).await.unwrap();
            tokio::time::sleep(Duration::from_millis(200)).await; // past the handshake
            s.write_all(&[0, 0, 0, 40]).await.unwrap();
            s.write_all(&[7u8; 40]).await.unwrap();
            let mut sink = Vec::new();
            let _ = tokio::time::timeout(Duration::from_secs(3), s.read_to_end(&mut sink)).await.expect("closed");
            assert_eq!(t.mac.link.peers().len(), 1);

            t.mac.store.clear_peers().unwrap();
            t.mac.link.drop_all();
            until("phone dropped", || t.phone.link.peers().is_empty()).await;
            assert!(matches!(connect(&t.phone).await, Try::Hopeless));
        });
    }

    #[test]
    fn nothing_readable_on_the_wire() {
        let (mut up, _) = keys("token", &[1; 32], &[2; 32]);
        let (mut same, mut other) = keys("token", &[1; 32], &[2; 32]);
        let f = up.seal(&Msg::Hello { name: "Secret phone".into() }).unwrap();
        assert!(!String::from_utf8_lossy(&f).contains("Secret"));
        assert!(other.open(f[4..].to_vec()).is_none());
        assert!(same.open(f[4..].to_vec()).is_some());
        assert!(same.open(f[4..].to_vec()).is_none(), "a repeated message is refused");
    }
}
