//! Display-ready values handed to Swift. Every type here crosses the UniFFI boundary.

use serde::{Deserialize, Serialize};

pub type RequestId = u64;

#[derive(Debug, Clone, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Record)]
pub struct ArtistRef {
    pub id: Option<String>,
    pub name: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Record)]
pub struct AlbumRef {
    pub id: Option<String>,
    pub name: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Record)]
pub struct Track {
    /// YouTube video id.
    pub id: String,
    pub title: String,
    pub artists: Vec<ArtistRef>,
    pub album: Option<AlbumRef>,
    pub duration_secs: Option<u32>,
    pub thumbnail: Option<String>,
    pub explicit: bool,
    /// Set when YouTube marks the row as not playable.
    pub unavailable: bool,
    /// Whether YouTube identifies this ID as a catalog track rather than a video upload.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub catalog_audio: Option<bool>,
}

impl Track {
    pub fn artist_line(&self) -> String {
        self.artists.iter().map(|a| a.name.as_str()).collect::<Vec<_>>().join(", ")
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct Summary {
    /// Browse id: MPRE… for albums, UC… for artists, VL… for playlists.
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub thumbnail: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum Item {
    Song { track: Track },
    Album { album: Summary },
    Artist { artist: Summary },
    Playlist { playlist: Summary },
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum ShelfStyle {
    /// Rows, like a track list.
    List,
    /// Cards in a horizontal row.
    Carousel,
    /// One highlighted result.
    Top,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct Shelf {
    pub title: String,
    pub style: ShelfStyle,
    pub items: Vec<Item>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum SearchFilter {
    All,
    Songs,
    Albums,
    Artists,
    Playlists,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct SearchPage {
    pub query: String,
    pub filter: SearchFilter,
    pub shelves: Vec<Shelf>,
    /// Rows that could not be read and were left out.
    pub skipped: u32,
    pub from_cache: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum PageId {
    Home,
    Album { id: String },
    Artist { id: String },
    Playlist { id: String },
    LikedSongs,
    LibraryPlaylists,
    LibraryAlbums,
    History,
    /// A mood or genre from Search's browse tiles.
    Category { params: String, title: String },
}

impl PageId {
    pub fn cache_key(&self) -> String {
        match self {
            PageId::Home => "home".into(),
            PageId::Album { id } => format!("album:{id}"),
            PageId::Artist { id } => format!("artist:{id}"),
            PageId::Playlist { id } => format!("playlist:{id}"),
            PageId::LikedSongs => "liked".into(),
            PageId::LibraryPlaylists => "lib-playlists".into(),
            PageId::LibraryAlbums => "lib-albums".into(),
            PageId::History => "history".into(),
            PageId::Category { params, .. } => format!("category:{params}"),
        }
    }

    /// How long a stored copy counts as fresh, in seconds.
    pub fn fresh_for(&self) -> i64 {
        match self {
            PageId::Home => 30 * 60,
            PageId::Album { .. } | PageId::Artist { .. } => 24 * 3600,
            PageId::Playlist { .. }
            | PageId::LikedSongs
            | PageId::LibraryPlaylists
            | PageId::LibraryAlbums => 5 * 60,
            PageId::History => 0,
            PageId::Category { .. } => 6 * 3600,
        }
    }

    pub fn needs_session(&self) -> bool {
        matches!(self, PageId::LikedSongs | PageId::LibraryPlaylists | PageId::LibraryAlbums)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum CachePolicy {
    /// Stored copy only, however old. Fails with NotCached when there is none.
    CacheOnly,
    /// Stored copy when fresh, otherwise the network (falling back to the stored copy).
    PreferCache,
    /// Always the network (falling back to the stored copy).
    Network,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct Page {
    pub id: PageId,
    pub title: String,
    pub subtitle: String,
    pub description: Option<String>,
    pub thumbnail: Option<String>,
    /// The main track list (album, playlist, liked songs, history).
    pub tracks: Vec<Track>,
    pub shelves: Vec<Shelf>,
    pub skipped: u32,
    /// Unix seconds when this copy was fetched.
    pub fetched_at: i64,
    pub from_cache: bool,
    /// Older than its freshness window.
    pub stale: bool,
    /// The network was tried and failed, so this is the stored copy.
    pub offline: bool,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct AudioStream {
    pub track_id: String,
    pub url: String,
    pub mime: String,
    pub bitrate_kbps: Option<u32>,
    pub duration_secs: Option<f64>,
    /// Unix seconds after which the link should not be used.
    pub expires_at: i64,
    /// Time the lookup took, 0 when reused from memory.
    pub lookup_ms: u64,
    pub http_headers: Vec<Header>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Header {
    pub name: String,
    pub value: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct LyricLine {
    pub start_ms: u64,
    pub text: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct Lyrics {
    pub synced: bool,
    /// Timed lines when synced; otherwise one line per lyric line with start 0.
    pub lines: Vec<LyricLine>,
    pub source: String,
}

/// One available set of lyrics for a song, to choose between.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct LyricsVersion {
    pub source: String,
    /// The title and artist the lyrics were filed under.
    pub title: String,
    pub artist: String,
    pub synced: bool,
    /// The writing system most of the text uses, e.g. "Gurmukhi" or "Latin".
    pub script: String,
    /// The first couple of lines, to recognise it by.
    pub preview: String,
    pub duration_secs: Option<u32>,
    pub lyrics: Lyrics,
}

/// A mood or genre tile; open it as `PageId::Category`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct Mood {
    pub title: String,
    /// 0xAARRGGBB, as YouTube Music colours the tile.
    pub color: u32,
    pub params: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct MoodGroup {
    pub title: String,
    pub moods: Vec<Mood>,
}

/// What to offer while the person is still typing.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Suggestions {
    pub query: String,
    /// Completed search phrases.
    pub completions: Vec<String>,
    /// Songs, artists and albums that match already.
    pub items: Vec<Item>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record, serde::Serialize, serde::Deserialize)]
pub struct Session {
    /// The Cookie header for music.youtube.com, as the browser sent it.
    pub cookie: String,
    pub auth_user: u32,
}

/// Who is signed in, as YouTube shows it in the account menu.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Account {
    pub name: String,
    pub handle: Option<String>,
    pub photo: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum RepeatMode {
    Off,
    All,
    One,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct QueueEntry {
    /// Unique within the queue, so the same song can appear twice.
    pub uid: u64,
    pub track: Track,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct QueueSnapshot {
    /// In play order.
    pub entries: Vec<QueueEntry>,
    pub current: Option<u32>,
    /// What plays after the current entry, with repeat taken into account.
    pub next: Option<QueueEntry>,
    pub shuffle: bool,
    pub repeat: RepeatMode,
    pub version: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum QueueAction {
    /// Replace everything and start at `start`.
    Replace { tracks: Vec<Track>, start: u32 },
    PlayNext { tracks: Vec<Track> },
    Append { tracks: Vec<Track> },
    Remove { uid: u64 },
    Move { from: u32, to: u32 },
    Jump { uid: u64 },
    /// The user pressed next.
    Next,
    Previous,
    /// The current track finished by itself (repeat one keeps it).
    TrackEnded,
    SetShuffle { on: bool },
    SetRepeat { mode: RepeatMode },
    Clear,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct HelperStatus {
    pub ytdlp_version: Option<String>,
    pub deno_present: bool,
    pub python: Option<String>,
    pub updated: bool,
    pub message: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CoreConfig {
    /// Application Support folder for the app.
    pub data_dir: String,
    pub cache_dir: String,
    /// Shown to the other device when syncing, e.g. "Sam's MacBook Pro".
    pub device_name: String,
}

/// Where sync stands, for the settings screen and for noticing changes from the other device.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SyncStatus {
    /// Goes up whenever the other device changed something here.
    pub generation: u64,
    /// Goes up when the other device's queue and position were taken over.
    pub handoff_generation: u64,
    pub last_sync_at: Option<i64>,
    pub last_peer: Option<String>,
    pub last_error: Option<String>,
    /// Phone side: paired with a Mac.
    pub paired: bool,
    /// Phone side: the Mac's name.
    pub peer_name: Option<String>,
    /// Mac side: the port it listens on, when listening.
    pub server_port: Option<u16>,
    /// Phone: signed in with the account the Mac shares.
    pub account_from_mac: bool,
    /// Mac: sharing its sign-in with paired phones is on.
    pub sharing_account: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PairedDevice {
    pub name: String,
    pub paired_at: i64,
    pub last_seen: Option<i64>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PairingCode {
    pub code: String,
    pub expires_at: i64,
}

/// Where playback was left, by this device or the other one.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Handoff {
    pub position_secs: f64,
    pub updated_ms: i64,
    pub device: String,
}
