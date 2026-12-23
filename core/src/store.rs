//! One SQLite file, written only by Rust. WAL mode, numbered migrations.

use std::path::Path;
use std::sync::Mutex;

use rusqlite::{params, Connection, OptionalExtension};

use crate::error::Result;
use crate::model::{Lyrics, Page, Track};
use crate::queue::Queue;

const PAGES_CAP_BYTES: i64 = 100 * 1024 * 1024;

const MIGRATIONS: &[&str] = &[
    // 1
    r#"
    CREATE TABLE tracks (
        id TEXT PRIMARY KEY, title TEXT NOT NULL, artist TEXT NOT NULL, album TEXT,
        json TEXT NOT NULL, seen_at INTEGER NOT NULL
    );
    CREATE INDEX tracks_title ON tracks(title COLLATE NOCASE);
    CREATE TABLE albums (id TEXT PRIMARY KEY, title TEXT NOT NULL, subtitle TEXT, thumbnail TEXT, seen_at INTEGER NOT NULL);
    CREATE TABLE artists (id TEXT PRIMARY KEY, name TEXT NOT NULL, thumbnail TEXT, seen_at INTEGER NOT NULL);
    CREATE TABLE playlists (id TEXT PRIMARY KEY, title TEXT NOT NULL, subtitle TEXT, thumbnail TEXT, seen_at INTEGER NOT NULL);
    CREATE TABLE playlist_items (
        playlist_id TEXT NOT NULL, position INTEGER NOT NULL, track_id TEXT NOT NULL, set_video_id TEXT,
        PRIMARY KEY (playlist_id, position)
    );
    CREATE TABLE queue (id INTEGER PRIMARY KEY CHECK (id = 1), json TEXT NOT NULL, updated_at INTEGER NOT NULL);
    CREATE TABLE plays (id INTEGER PRIMARY KEY AUTOINCREMENT, track_id TEXT NOT NULL, played_at INTEGER NOT NULL);
    CREATE INDEX plays_time ON plays(played_at);
    CREATE TABLE pages (key TEXT PRIMARY KEY, json TEXT NOT NULL, bytes INTEGER NOT NULL, fetched_at INTEGER NOT NULL);
    CREATE TABLE lyrics (track_id TEXT PRIMARY KEY, json TEXT, fetched_at INTEGER NOT NULL);
    "#,
    // 2
    r#"CREATE TABLE liked (track_id TEXT PRIMARY KEY, liked INTEGER NOT NULL, changed_at INTEGER NOT NULL);"#,
    // 3: lyrics the person chose themselves are kept and never refreshed.
    r#"ALTER TABLE lyrics ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0;"#,
    // 4: what syncs between devices.
    r#"
    DELETE FROM plays WHERE id NOT IN (SELECT MIN(id) FROM plays GROUP BY track_id, played_at);
    CREATE UNIQUE INDEX plays_once ON plays(track_id, played_at);
    CREATE TABLE searches (query TEXT PRIMARY KEY COLLATE NOCASE, used_at INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0);
    CREATE TABLE lyric_picks (track_id TEXT PRIMARY KEY, json TEXT, changed_at INTEGER NOT NULL);
    CREATE TABLE handoff (id INTEGER PRIMARY KEY CHECK (id = 1), queue TEXT NOT NULL, position REAL NOT NULL,
                          updated_ms INTEGER NOT NULL, device TEXT NOT NULL);
    CREATE TABLE kv (key TEXT PRIMARY KEY, value TEXT NOT NULL);
    CREATE TABLE peers (token TEXT PRIMARY KEY, name TEXT NOT NULL, paired_at INTEGER NOT NULL, last_seen INTEGER);
    "#,
];

pub struct Store {
    conn: Mutex<Connection>,
}

impl Store {
    pub fn open(path: &Path) -> Result<Self> {
        let conn = Connection::open(path)?;
        Self::init(conn)
    }

    pub fn memory() -> Result<Self> {
        Self::init(Connection::open_in_memory()?)
    }

    fn init(conn: Connection) -> Result<Self> {
        conn.pragma_update(None, "journal_mode", "WAL")?;
        conn.pragma_update(None, "synchronous", "NORMAL")?;
        conn.busy_timeout(std::time::Duration::from_secs(2))?;
        let version: i64 = conn.pragma_query_value(None, "user_version", |r| r.get(0))?;
        for (i, m) in MIGRATIONS.iter().enumerate().skip(version as usize) {
            conn.execute_batch(&format!("BEGIN; {m}; PRAGMA user_version = {}; COMMIT;", i + 1))?;
        }
        Ok(Self { conn: Mutex::new(conn) })
    }

    fn c(&self) -> std::sync::MutexGuard<'_, Connection> {
        self.conn.lock().unwrap_or_else(|e| e.into_inner())
    }

    // ----- pages -----

    pub fn get_page(&self, key: &str) -> Result<Option<(String, i64)>> {
        Ok(self
            .c()
            .query_row("SELECT json, fetched_at FROM pages WHERE key = ?", [key], |r| Ok((r.get(0)?, r.get(1)?)))
            .optional()?)
    }

    pub fn put_page(&self, key: &str, json: &str, fetched_at: i64) -> Result<()> {
        let c = self.c();
        c.execute(
            "INSERT OR REPLACE INTO pages (key, json, bytes, fetched_at) VALUES (?, ?, ?, ?)",
            params![key, json, json.len() as i64, fetched_at],
        )?;
        // Keep the cache under its cap, oldest first.
        let total: i64 = c.query_row("SELECT COALESCE(SUM(bytes), 0) FROM pages", [], |r| r.get(0))?;
        if total > PAGES_CAP_BYTES {
            let mut excess = total - PAGES_CAP_BYTES;
            let mut stmt = c.prepare("SELECT key, bytes FROM pages ORDER BY fetched_at ASC")?;
            let rows: Vec<(String, i64)> =
                stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?)))?.collect::<Result<_, _>>()?;
            for (k, b) in rows {
                if excess <= 0 {
                    break;
                }
                if k != key {
                    c.execute("DELETE FROM pages WHERE key = ?", [k])?;
                    excess -= b;
                }
            }
        }
        Ok(())
    }

    pub fn drop_page(&self, key: &str) -> Result<()> {
        self.c().execute("DELETE FROM pages WHERE key = ?", [key])?;
        Ok(())
    }

    // ----- entities -----

    pub fn remember_tracks(&self, tracks: &[Track], now: i64) -> Result<()> {
        let mut c = self.c();
        let tx = c.transaction()?;
        {
            let mut st = tx.prepare_cached(
                "INSERT INTO tracks (id, title, artist, album, json, seen_at) VALUES (?, ?, ?, ?, ?, ?)
                 ON CONFLICT(id) DO UPDATE SET title=excluded.title, artist=excluded.artist,
                   album=COALESCE(excluded.album, tracks.album),
                   json=CASE WHEN excluded.album IS NULL AND tracks.album IS NOT NULL THEN tracks.json ELSE excluded.json END,
                   seen_at=excluded.seen_at",
            )?;
            for t in tracks {
                let json = serde_json::to_string(t).unwrap_or_default();
                st.execute(params![t.id, t.title, t.artist_line(), t.album.as_ref().map(|a| &a.name), json, now])?;
            }
        }
        tx.commit()?;
        Ok(())
    }

    pub fn remember_page(&self, p: &Page, now: i64) -> Result<()> {
        self.remember_tracks(&p.tracks, now)?;
        let mut all = vec![];
        let c = self.c();
        for s in &p.shelves {
            for i in &s.items {
                match i {
                    crate::model::Item::Song { track } => all.push(track.clone()),
                    crate::model::Item::Album { album: a } => {
                        c.execute(
                            "INSERT OR REPLACE INTO albums (id, title, subtitle, thumbnail, seen_at) VALUES (?,?,?,?,?)",
                            params![a.id, a.title, a.subtitle, a.thumbnail, now],
                        )?;
                    }
                    crate::model::Item::Artist { artist: a } => {
                        c.execute(
                            "INSERT OR REPLACE INTO artists (id, name, thumbnail, seen_at) VALUES (?,?,?,?)",
                            params![a.id, a.title, a.thumbnail, now],
                        )?;
                    }
                    crate::model::Item::Playlist { playlist: a } => {
                        c.execute(
                            "INSERT OR REPLACE INTO playlists (id, title, subtitle, thumbnail, seen_at) VALUES (?,?,?,?,?)",
                            params![a.id, a.title, a.subtitle, a.thumbnail, now],
                        )?;
                    }
                }
            }
        }
        if let crate::model::PageId::Playlist { id } | crate::model::PageId::Album { id } = &p.id {
            c.execute("DELETE FROM playlist_items WHERE playlist_id = ?", [id])?;
            let mut st = c.prepare_cached(
                "INSERT INTO playlist_items (playlist_id, position, track_id) VALUES (?, ?, ?)",
            )?;
            for (i, t) in p.tracks.iter().enumerate() {
                st.execute(params![id, i as i64, t.id])?;
            }
        }
        drop(c);
        self.remember_tracks(&all, now)
    }

    pub fn track(&self, id: &str) -> Result<Option<Track>> {
        let json: Option<String> =
            self.c().query_row("SELECT json FROM tracks WHERE id = ?", [id], |r| r.get(0)).optional()?;
        Ok(json.and_then(|j| serde_json::from_str(&j).ok()))
    }

    /// Everything seen so far whose title or artist matches, for offline search.
    pub fn search_tracks(&self, q: &str, limit: u32) -> Result<Vec<Track>> {
        let c = self.c();
        let mut st = c.prepare(
            "SELECT json FROM tracks WHERE title LIKE ?1 OR artist LIKE ?1 ORDER BY seen_at DESC LIMIT ?2",
        )?;
        let pat = format!("%{}%", q.replace('%', "").replace('_', ""));
        let rows = st.query_map(params![pat, limit], |r| r.get::<_, String>(0))?;
        Ok(rows.filter_map(|j| j.ok().and_then(|j| serde_json::from_str(&j).ok())).collect())
    }

    // ----- queue -----

    pub fn load_queue(&self) -> Result<Option<Queue>> {
        let json: Option<String> =
            self.c().query_row("SELECT json FROM queue WHERE id = 1", [], |r| r.get(0)).optional()?;
        Ok(json.and_then(|j| serde_json::from_str(&j).ok()))
    }

    pub fn save_queue(&self, q: &Queue, now: i64) -> Result<()> {
        let json = serde_json::to_string(q).unwrap_or_default();
        self.c().execute(
            "INSERT OR REPLACE INTO queue (id, json, updated_at) VALUES (1, ?, ?)",
            params![json, now],
        )?;
        Ok(())
    }

    // ----- history -----

    pub fn record_play(&self, track: &Track, now: i64) -> Result<()> {
        self.remember_tracks(std::slice::from_ref(track), now)?;
        self.c().execute("INSERT OR IGNORE INTO plays (track_id, played_at) VALUES (?, ?)", params![track.id, now])?;
        Ok(())
    }

    /// The newest plays with their songs, for syncing.
    pub fn recent_plays(&self, limit: u32) -> Result<Vec<(Track, i64)>> {
        let c = self.c();
        let mut st = c.prepare(
            "SELECT t.json, p.played_at FROM plays p JOIN tracks t ON t.id = p.track_id ORDER BY p.played_at DESC LIMIT ?",
        )?;
        let rows = st.query_map([limit], |r| Ok((r.get::<_, String>(0)?, r.get::<_, i64>(1)?)))?;
        Ok(rows
            .filter_map(|r| r.ok())
            .filter_map(|(j, at)| serde_json::from_str(&j).ok().map(|t| (t, at)))
            .collect())
    }

    /// Add plays from another device. Returns how many were new.
    pub fn add_plays(&self, plays: &[(Track, i64)], now: i64) -> Result<usize> {
        let tracks: Vec<Track> = plays.iter().map(|(t, _)| t.clone()).collect();
        self.remember_tracks(&tracks, now)?;
        let mut c = self.c();
        let tx = c.transaction()?;
        let mut n = 0;
        for (t, at) in plays {
            n += tx.execute("INSERT OR IGNORE INTO plays (track_id, played_at) VALUES (?, ?)", params![t.id, at])?;
        }
        tx.commit()?;
        Ok(n)
    }

    // ----- recent searches -----

    pub fn recent_searches(&self, limit: u32) -> Result<Vec<String>> {
        let c = self.c();
        let mut st = c.prepare("SELECT query FROM searches WHERE deleted = 0 ORDER BY used_at DESC LIMIT ?")?;
        let rows = st.query_map([limit], |r| r.get::<_, String>(0))?;
        Ok(rows.filter_map(|r| r.ok()).collect())
    }

    /// Every search row, removed ones included, so removals sync too.
    pub fn search_rows(&self) -> Result<Vec<(String, i64, bool)>> {
        let c = self.c();
        let mut st = c.prepare("SELECT query, used_at, deleted FROM searches ORDER BY used_at DESC LIMIT 200")?;
        let rows = st.query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))?;
        Ok(rows.filter_map(|r| r.ok()).collect())
    }

    /// Set a search's state if `at` is newer than what's stored. Returns whether it changed.
    pub fn put_search(&self, q: &str, at: i64, deleted: bool) -> Result<bool> {
        let n = self.c().execute(
            "INSERT INTO searches (query, used_at, deleted) VALUES (?1, ?2, ?3)
             ON CONFLICT(query) DO UPDATE SET used_at = ?2, deleted = ?3, query = ?1 WHERE ?2 > searches.used_at",
            params![q, at, deleted],
        )?;
        Ok(n > 0)
    }

    pub fn clear_searches(&self, at: i64) -> Result<()> {
        self.c().execute("UPDATE searches SET deleted = 1, used_at = MAX(used_at + 1, ?) WHERE deleted = 0", [at])?;
        Ok(())
    }

    // ----- lyric picks -----

    pub fn pick_rows(&self) -> Result<Vec<(String, Option<Lyrics>, i64)>> {
        let c = self.c();
        let mut st = c.prepare("SELECT track_id, json, changed_at FROM lyric_picks")?;
        let rows = st.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, Option<String>>(1)?, r.get::<_, i64>(2)?)))?;
        Ok(rows
            .filter_map(|r| r.ok())
            .map(|(id, j, at)| (id, j.and_then(|j| serde_json::from_str(&j).ok()), at))
            .collect())
    }

    /// Record a lyrics choice (None = back to automatic) and apply it, if newer. Returns whether it changed.
    pub fn put_pick(&self, id: &str, l: Option<&Lyrics>, at: i64) -> Result<bool> {
        let json = l.map(|l| serde_json::to_string(l).unwrap_or_default());
        let n = self.c().execute(
            "INSERT INTO lyric_picks (track_id, json, changed_at) VALUES (?1, ?2, ?3)
             ON CONFLICT(track_id) DO UPDATE SET json = ?2, changed_at = ?3 WHERE ?3 > lyric_picks.changed_at",
            params![id, json, at],
        )?;
        if n == 0 {
            return Ok(false);
        }
        match l {
            Some(l) => self.put_lyrics(id, Some(l), at, true)?,
            None => self.drop_lyrics(id)?,
        }
        Ok(true)
    }

    // ----- handoff -----

    /// (queue json, position, updated ms, device)
    pub fn handoff(&self) -> Result<Option<(String, f64, i64, String)>> {
        Ok(self
            .c()
            .query_row("SELECT queue, position, updated_ms, device FROM handoff WHERE id = 1", [], |r| {
                Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?))
            })
            .optional()?)
    }

    pub fn put_handoff(&self, queue: &str, position: f64, updated_ms: i64, device: &str) -> Result<()> {
        self.c().execute(
            "INSERT OR REPLACE INTO handoff (id, queue, position, updated_ms, device) VALUES (1, ?, ?, ?, ?)",
            params![queue, position, updated_ms, device],
        )?;
        Ok(())
    }

    // ----- settings and paired devices -----

    pub fn get(&self, key: &str) -> Result<Option<String>> {
        Ok(self.c().query_row("SELECT value FROM kv WHERE key = ?", [key], |r| r.get(0)).optional()?)
    }

    pub fn set(&self, key: &str, value: Option<&str>) -> Result<()> {
        match value {
            Some(v) => self.c().execute("INSERT OR REPLACE INTO kv (key, value) VALUES (?, ?)", params![key, v])?,
            None => self.c().execute("DELETE FROM kv WHERE key = ?", [key])?,
        };
        Ok(())
    }

    pub fn add_peer(&self, token: &str, name: &str, now: i64) -> Result<()> {
        self.c().execute(
            "INSERT OR REPLACE INTO peers (token, name, paired_at, last_seen) VALUES (?, ?, ?, ?)",
            params![token, name, now, now],
        )?;
        Ok(())
    }

    /// The paired device's name, and marks it seen.
    pub fn peer(&self, token: &str, now: i64) -> Result<Option<String>> {
        let name: Option<String> =
            self.c().query_row("SELECT name FROM peers WHERE token = ?", [token], |r| r.get(0)).optional()?;
        if name.is_some() {
            self.c().execute("UPDATE peers SET last_seen = ? WHERE token = ?", params![now, token])?;
        }
        Ok(name)
    }

    pub fn peers(&self) -> Result<Vec<(String, i64, Option<i64>)>> {
        let c = self.c();
        let mut st = c.prepare("SELECT name, paired_at, last_seen FROM peers ORDER BY paired_at")?;
        let rows = st.query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))?;
        Ok(rows.filter_map(|r| r.ok()).collect())
    }

    /// Every paired device's token.
    pub fn peer_tokens(&self) -> Result<Vec<String>> {
        let c = self.c();
        let mut st = c.prepare("SELECT token FROM peers")?;
        let rows = st.query_map([], |r| r.get(0))?;
        Ok(rows.filter_map(|r| r.ok()).collect())
    }

    pub fn clear_peers(&self) -> Result<()> {
        self.c().execute("DELETE FROM peers", [])?;
        Ok(())
    }

    /// Most recent plays first, one row per track.
    pub fn history(&self, limit: u32) -> Result<Vec<Track>> {
        let c = self.c();
        let mut st = c.prepare(
            "SELECT t.json FROM plays p JOIN tracks t ON t.id = p.track_id
             GROUP BY p.track_id ORDER BY MAX(p.played_at) DESC, MAX(p.id) DESC LIMIT ?",
        )?;
        let rows = st.query_map([limit], |r| r.get::<_, String>(0))?;
        Ok(rows.filter_map(|j| j.ok().and_then(|j| serde_json::from_str(&j).ok())).collect())
    }

    // ----- likes -----

    pub fn set_liked(&self, id: &str, liked: bool, now: i64) -> Result<()> {
        self.c().execute(
            "INSERT OR REPLACE INTO liked (track_id, liked, changed_at) VALUES (?, ?, ?)",
            params![id, liked, now],
        )?;
        Ok(())
    }

    pub fn liked_ids(&self) -> Result<Vec<String>> {
        let c = self.c();
        let mut st = c.prepare("SELECT track_id FROM liked WHERE liked = 1")?;
        let rows = st.query_map([], |r| r.get::<_, String>(0))?;
        Ok(rows.filter_map(Result::ok).collect())
    }

    pub fn replace_liked(&self, ids: &[String], now: i64) -> Result<()> {
        let mut c = self.c();
        let tx = c.transaction()?;
        tx.execute("DELETE FROM liked", [])?;
        for id in ids {
            tx.execute("INSERT OR REPLACE INTO liked (track_id, liked, changed_at) VALUES (?, 1, ?)", params![id, now])?;
        }
        tx.commit()?;
        Ok(())
    }

    // ----- lyrics -----

    /// Outer None: never fetched. Inner None: fetched, and the song has none.
    /// The flag says the person picked these lyrics.
    pub fn lyrics(&self, id: &str) -> Result<Option<(Option<Lyrics>, i64, bool)>> {
        let row: Option<(Option<String>, i64, bool)> = self
            .c()
            .query_row("SELECT json, fetched_at, pinned FROM lyrics WHERE track_id = ?", [id], |r| {
                Ok((r.get(0)?, r.get(1)?, r.get(2)?))
            })
            .optional()?;
        Ok(row.map(|(j, at, pinned)| (j.and_then(|j| serde_json::from_str(&j).ok()), at, pinned)))
    }

    pub fn put_lyrics(&self, id: &str, l: Option<&Lyrics>, now: i64, pinned: bool) -> Result<()> {
        let json = l.map(|l| serde_json::to_string(l).unwrap_or_default());
        self.c().execute(
            "INSERT OR REPLACE INTO lyrics (track_id, json, fetched_at, pinned) VALUES (?, ?, ?, ?)",
            params![id, json, now, pinned],
        )?;
        Ok(())
    }

    pub fn drop_lyrics(&self, id: &str) -> Result<()> {
        self.c().execute("DELETE FROM lyrics WHERE track_id = ?", [id])?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::QueueAction;

    fn t(i: u32) -> Track {
        Track {
            id: format!("v{i}"),
            title: format!("Song {i}"),
            artists: vec![crate::model::ArtistRef { id: None, name: "Band".into() }],
            album: None,
            duration_secs: None,
            thumbnail: None,
            explicit: false,
            unavailable: false,
            catalog_audio: None,
        }
    }

    #[test]
    fn queue_round_trip_and_history() {
        let s = Store::memory().unwrap();
        let mut q = Queue::default();
        q.apply(QueueAction::Replace { tracks: vec![t(1), t(2)], start: 1 });
        s.save_queue(&q, 1).unwrap();
        let back = s.load_queue().unwrap().unwrap();
        assert_eq!(back.snapshot().entries, q.snapshot().entries);
        assert_eq!(back.snapshot().current, Some(1));

        s.record_play(&t(1), 10).unwrap();
        s.record_play(&t(2), 11).unwrap();
        s.record_play(&t(1), 12).unwrap();
        let h = s.history(10).unwrap();
        assert_eq!(h.iter().map(|t| t.id.as_str()).collect::<Vec<_>>(), ["v1", "v2"]);
        assert_eq!(s.search_tracks("song 2", 10).unwrap().len(), 1);
        assert_eq!(s.search_tracks("band", 10).unwrap().len(), 2);
    }

    #[test]
    fn migrations_are_idempotent() {
        let dir = std::env::temp_dir().join(format!("humset-test-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let p = dir.join("db.sqlite");
        let _ = std::fs::remove_file(&p);
        Store::open(&p).unwrap().put_page("k", "{}", 1).unwrap();
        let s = Store::open(&p).unwrap();
        assert_eq!(s.get_page("k").unwrap().unwrap().1, 1);
        std::fs::remove_dir_all(dir).ok();
    }
}
