//! Tolerant parsers for InnerTube responses.
//!
//! Rather than following one fixed path through the JSON, the walker looks for the
//! renderers it knows wherever they are. A row that can't be read is skipped and
//! counted; a page fails only when nothing on it can be read.

use serde_json::Value;

use crate::error::{CoreError, Result};
use crate::model::*;

#[derive(Default)]
pub struct Stats {
    pub skipped: u32,
}

enum Parsed {
    Item(Item),
    /// Readable but not something this app shows (podcasts, profiles).
    Ignore,
    Bad,
}

// ---------- small helpers ----------

pub fn text(v: &Value) -> String {
    if let Some(s) = v.get("simpleText").and_then(Value::as_str) {
        return s.to_string();
    }
    v.get("runs")
        .and_then(Value::as_array)
        .map(|r| r.iter().filter_map(|x| x.get("text").and_then(Value::as_str)).collect::<String>())
        .unwrap_or_default()
}

fn runs(v: &Value) -> &[Value] {
    v.get("runs").and_then(Value::as_array).map(Vec::as_slice).unwrap_or(&[])
}

fn str_at<'a>(v: &'a Value, path: &[&str]) -> Option<&'a str> {
    let mut cur = v;
    for p in path {
        cur = cur.get(*p)?;
    }
    cur.as_str()
}

/// The largest thumbnail found under `v`.
fn thumbnail(v: &Value) -> Option<String> {
    fn find(v: &Value, depth: u8) -> Option<&Vec<Value>> {
        if depth > 6 {
            return None;
        }
        match v {
            Value::Object(m) => {
                if let Some(Value::Array(t)) = m.get("thumbnails") {
                    if !t.is_empty() {
                        return Some(t);
                    }
                }
                m.values().find_map(|x| find(x, depth + 1))
            }
            Value::Array(a) => a.iter().find_map(|x| find(x, depth + 1)),
            _ => None,
        }
    }
    find(v, 0)?.last()?.get("url")?.as_str().map(|u| {
        if u.starts_with("//") { format!("https:{u}") } else { u.to_string() }
    })
}

fn browse_endpoint(v: &Value) -> Option<(&str, &str)> {
    let be = v.get("browseEndpoint")?;
    let id = be.get("browseId")?.as_str()?;
    let pt = str_at(
        be,
        &["browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig", "pageType"],
    )
    .unwrap_or("");
    Some((id, pt))
}

fn watch_endpoint(v: &Value) -> Option<(&str, &str)> {
    let we = v.get("watchEndpoint")?;
    let id = we.get("videoId")?.as_str()?;
    let ty = str_at(we, &["watchEndpointMusicSupportedConfigs", "watchEndpointMusicConfig", "musicVideoType"])
        .unwrap_or("");
    Some((id, ty))
}

fn catalog_audio(video_type: &str) -> Option<bool> {
    match video_type {
        "MUSIC_VIDEO_TYPE_ATV" => Some(true),
        "MUSIC_VIDEO_TYPE_OMV" | "MUSIC_VIDEO_TYPE_UGC" | "MUSIC_VIDEO_TYPE_SHOULDER" => Some(false),
        _ => None,
    }
}

pub fn parse_duration(s: &str) -> Option<u32> {
    let s = s.trim();
    if s.is_empty() || !s.contains(':') {
        return None;
    }
    let mut total = 0u32;
    for part in s.split(':') {
        if part.is_empty() || part.len() > 2 || !part.bytes().all(|b| b.is_ascii_digit()) {
            return None;
        }
        total = total.checked_mul(60)?.checked_add(part.parse().ok()?)?;
    }
    Some(total)
}

const LABELS: &[&str] = &[
    "Song", "Video", "Album", "Single", "EP", "Playlist", "Artist", "Episode", "Podcast", "Profile",
];

/// Runs split into the segments YouTube separates with " • ".
fn segments(rs: &[Value]) -> Vec<Vec<&Value>> {
    let mut out = vec![vec![]];
    for r in rs {
        let t = r.get("text").and_then(Value::as_str).unwrap_or("");
        if t.trim() == "•" {
            out.push(vec![]);
        } else {
            out.last_mut().unwrap().push(r);
        }
    }
    out.retain(|s| !s.is_empty());
    out
}

fn seg_text(seg: &[&Value]) -> String {
    seg.iter().filter_map(|r| r.get("text").and_then(Value::as_str)).collect()
}

fn is_count(s: &str) -> bool {
    let l = s.to_ascii_lowercase();
    ["views", "plays", "likes", "subscribers", "monthly audience", "songs", "song", "listeners"]
        .iter()
        .any(|w| l.ends_with(w))
}

fn is_year(s: &str) -> bool {
    s.len() == 4 && s.bytes().all(|b| b.is_ascii_digit())
}

/// Artist, album and duration from a track's byline.
fn byline(rs: &[Value]) -> (Vec<ArtistRef>, Option<AlbumRef>, Option<u32>) {
    let mut artists = vec![];
    let mut album = None;
    let mut duration = None;
    let mut segs = segments(rs);
    if let Some(first) = segs.first() {
        if first.len() == 1 && LABELS.contains(&seg_text(first).trim()) {
            segs.remove(0);
        }
    }
    for seg in segs {
        let t = seg_text(&seg);
        let t = t.trim();
        if let Some(d) = parse_duration(t) {
            duration = Some(d);
            continue;
        }
        let mut handled = false;
        for r in &seg {
            if let Some((id, pt)) = r.get("navigationEndpoint").and_then(browse_endpoint) {
                let name = r.get("text").and_then(Value::as_str).unwrap_or("").to_string();
                if id.starts_with("MPRE") || pt == "MUSIC_PAGE_TYPE_ALBUM" {
                    album = Some(AlbumRef { id: Some(id.into()), name });
                    handled = true;
                } else if id.starts_with("UC") || pt.contains("ARTIST") || pt.contains("USER_CHANNEL") {
                    artists.push(ArtistRef { id: Some(id.into()), name });
                    handled = true;
                }
            }
        }
        if handled || is_count(t) || is_year(t) || t.is_empty() {
            continue;
        }
        if artists.is_empty() && album.is_none() {
            // Uploader names without links, e.g. on videos.
            for name in t.split(", ").flat_map(|p| p.split(" & ")) {
                if !name.trim().is_empty() {
                    artists.push(ArtistRef { id: None, name: name.trim().into() });
                }
            }
        }
    }
    (artists, album, duration)
}

fn explicit(r: &Value) -> bool {
    r.get("badges")
        .and_then(Value::as_array)
        .map(|b| {
            b.iter().any(|x| {
                str_at(x, &["musicInlineBadgeRenderer", "icon", "iconType"]) == Some("MUSIC_EXPLICIT_BADGE")
            })
        })
        .unwrap_or(false)
}

fn collection(id: &str, title: String, subtitle: String, thumb: Option<String>) -> Summary {
    Summary { id: id.into(), title, subtitle, thumbnail: thumb }
}

fn browse_item(id: &str, pt: &str, title: String, subtitle: String, thumb: Option<String>) -> Parsed {
    let c = collection(id, title, subtitle, thumb);
    match pt {
        "MUSIC_PAGE_TYPE_ALBUM" | "MUSIC_PAGE_TYPE_AUDIOBOOK" => Parsed::Item(Item::Album { album: c }),
        "MUSIC_PAGE_TYPE_ARTIST" | "MUSIC_PAGE_TYPE_LIBRARY_ARTIST" => Parsed::Item(Item::Artist { artist: c }),
        "MUSIC_PAGE_TYPE_PLAYLIST" => Parsed::Item(Item::Playlist { playlist: c }),
        "" if id.starts_with("MPRE") => Parsed::Item(Item::Album { album: c }),
        "" if id.starts_with("VL") => Parsed::Item(Item::Playlist { playlist: c }),
        "" if id.starts_with("UC") => Parsed::Item(Item::Artist { artist: c }),
        _ => Parsed::Ignore,
    }
}

fn strip_label(s: String) -> String {
    for l in LABELS {
        if let Some(rest) = s.strip_prefix(&format!("{l} • ")) {
            return rest.to_string();
        }
    }
    s
}

// ---------- rows ----------

fn list_item(r: &Value) -> Parsed {
    let cols: Vec<&Value> = r
        .get("flexColumns")
        .and_then(Value::as_array)
        .map(|c| {
            c.iter()
                .filter_map(|x| x.get("musicResponsiveListItemFlexColumnRenderer").and_then(|f| f.get("text")))
                .collect()
        })
        .unwrap_or_default();
    let Some(first) = cols.first() else { return Parsed::Bad };
    let title = text(first);
    if title.is_empty() {
        return Parsed::Bad;
    }
    let thumb = r.get("thumbnail").and_then(thumbnail);
    let title_nav = runs(first).first().and_then(|x| x.get("navigationEndpoint"));
    let overlay = r.pointer("/overlay/musicItemThumbnailOverlayRenderer/content/musicPlayButtonRenderer/playNavigationEndpoint");

    let watch = r
        .get("playlistItemData")
        .and_then(|p| p.get("videoId"))
        .and_then(Value::as_str)
        .map(|id| (id, ""))
        .or_else(|| overlay.and_then(watch_endpoint))
        .or_else(|| title_nav.and_then(watch_endpoint));

    if let Some((vid, _)) = watch {
        let video_type = [overlay, title_nav, r.get("navigationEndpoint")].into_iter().flatten()
            .filter_map(watch_endpoint).find(|(id, ty)| *id == vid && !ty.is_empty())
            .map(|(_, ty)| ty).unwrap_or("");
        if video_type.contains("PODCAST") {
            return Parsed::Ignore;
        }
        let mut sub_runs: Vec<Value> = vec![];
        for (i, c) in cols.iter().enumerate().skip(1) {
            if i > 1 {
                sub_runs.push(serde_json::json!({"text": " • "}));
            }
            sub_runs.extend(runs(c).iter().cloned());
        }
        let first_label = sub_runs.first().and_then(|x| x.get("text")).and_then(Value::as_str).unwrap_or("");
        if first_label == "Episode" || first_label == "Podcast" {
            return Parsed::Ignore;
        }
        let (artists, album, mut duration) = byline(&sub_runs);
        if duration.is_none() {
            duration = r
                .get("fixedColumns")
                .and_then(Value::as_array)
                .and_then(|c| c.first())
                .and_then(|c| c.pointer("/musicResponsiveListItemFixedColumnRenderer/text"))
                .and_then(|t| parse_duration(&text(t)));
        }
        let unavailable = r.get("musicItemRendererDisplayPolicy").and_then(Value::as_str)
            == Some("MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT");
        return Parsed::Item(Item::Song {
            track: Track {
                id: vid.into(),
                title,
                artists,
                album,
                duration_secs: duration,
                thumbnail: thumb,
                explicit: explicit(r),
                unavailable,
                catalog_audio: catalog_audio(video_type),
            },
        });
    }

    let nav = r.get("navigationEndpoint").or(title_nav);
    if let Some((id, pt)) = nav.and_then(browse_endpoint) {
        let subtitle = cols.get(1).map(|c| text(c)).unwrap_or_default();
        return browse_item(id, pt, title, strip_label(subtitle), thumb);
    }
    Parsed::Bad
}

fn two_row_item(r: &Value) -> Parsed {
    let Some(t) = r.get("title") else { return Parsed::Bad };
    let title = text(t);
    if title.is_empty() {
        return Parsed::Bad;
    }
    let sub = r.get("subtitle").map(runs).unwrap_or(&[]);
    let subtitle = r.get("subtitle").map(text).unwrap_or_default();
    let thumb = r.get("thumbnailRenderer").and_then(thumbnail);
    let nav = r.get("navigationEndpoint");
    if let Some((vid, ty)) = nav.and_then(watch_endpoint) {
        if ty.contains("PODCAST") {
            return Parsed::Ignore;
        }
        let (artists, album, duration) = byline(sub);
        return Parsed::Item(Item::Song {
            track: Track {
                id: vid.into(),
                title,
                artists,
                album,
                duration_secs: duration,
                thumbnail: thumb,
                explicit: explicit(r),
                unavailable: false,
                catalog_audio: catalog_audio(ty),
            },
        });
    }
    if let Some((id, pt)) = nav.and_then(browse_endpoint) {
        return browse_item(id, pt, title, strip_label(subtitle), thumb);
    }
    Parsed::Bad
}

/// A row in the "Up next" panel.
pub fn panel_item(p: &Value) -> Option<Track> {
    let id = p.get("videoId")?.as_str()?;
    let title = text(p.get("title")?);
    let by = p.get("longBylineText").or_else(|| p.get("shortBylineText"));
    let (artists, album, _) = by.map(|b| byline(runs(b))).unwrap_or_default();
    let duration = p.get("lengthText").and_then(|t| parse_duration(&text(t)));
    Some(Track {
        id: id.into(),
        title,
        artists,
        album,
        duration_secs: duration,
        thumbnail: p.get("thumbnail").and_then(thumbnail),
        explicit: explicit(p),
        unavailable: false,
        catalog_audio: p.get("navigationEndpoint").and_then(watch_endpoint)
            .filter(|(video_id, _)| *video_id == id).and_then(|(_, ty)| catalog_audio(ty)),
    })
}

fn row(v: &Value) -> Parsed {
    if let Some(r) = v.get("musicResponsiveListItemRenderer") {
        list_item(r)
    } else if let Some(r) = v.get("musicTwoRowItemRenderer") {
        two_row_item(r)
    } else if let Some(p) = v.get("playlistPanelVideoRenderer") {
        panel_item(p).map(|t| Parsed::Item(Item::Song { track: t })).unwrap_or(Parsed::Bad)
    } else if v.get("continuationItemRenderer").is_some()
        || v.get("musicShelfDividerRenderer").is_some()
        || v.get("messageRenderer").is_some()
    {
        Parsed::Ignore
    } else {
        Parsed::Bad
    }
}

fn rows(list: Option<&Value>, stats: &mut Stats) -> Vec<Item> {
    let mut out = vec![];
    for v in list.and_then(Value::as_array).map(Vec::as_slice).unwrap_or(&[]) {
        match row(v) {
            Parsed::Item(i) => out.push(i),
            Parsed::Ignore => {}
            Parsed::Bad => stats.skipped += 1,
        }
    }
    out
}

// ---------- sections ----------

fn shelf_title(s: &Value) -> String {
    if let Some(t) = s.get("title") {
        return text(t);
    }
    if let Some(h) = s.get("header") {
        for k in ["musicCarouselShelfBasicHeaderRenderer", "gridHeaderRenderer", "musicSideAlignedItemRenderer"] {
            if let Some(t) = h.get(k).and_then(|x| x.get("title")) {
                return text(t);
            }
        }
    }
    String::new()
}

fn push_loose(out: &mut Vec<Shelf>, item: Item) {
    match out.last_mut() {
        Some(s) if s.title.is_empty() && s.style == ShelfStyle::List => s.items.push(item),
        _ => out.push(Shelf { title: String::new(), style: ShelfStyle::List, items: vec![item] }),
    }
}

/// Every shelf, carousel, grid and loose row under `v`, in order.
pub fn sections(v: &Value, out: &mut Vec<Shelf>, stats: &mut Stats) {
    match v {
        Value::Object(m) => {
            for (k, x) in m {
                match k.as_str() {
                    "musicShelfRenderer" | "musicPlaylistShelfRenderer" | "musicShelfContinuation"
                    | "musicPlaylistShelfContinuation" => {
                        let items = rows(x.get("contents"), stats);
                        let title = shelf_title(x);
                        if title.is_empty() {
                            items.into_iter().for_each(|i| push_loose(out, i));
                        } else if !items.is_empty() {
                            out.push(Shelf { title, style: ShelfStyle::List, items });
                        }
                    }
                    "musicCarouselShelfRenderer" => {
                        let items = rows(x.get("contents"), stats);
                        if !items.is_empty() {
                            out.push(Shelf { title: shelf_title(x), style: ShelfStyle::Carousel, items });
                        }
                    }
                    "gridRenderer" => {
                        let items = rows(x.get("items"), stats);
                        if !items.is_empty() {
                            out.push(Shelf { title: shelf_title(x), style: ShelfStyle::Carousel, items });
                        }
                    }
                    "musicCardShelfRenderer" => {
                        let mut items = vec![];
                        let title = x.get("title").map(text).unwrap_or_default();
                        let nav = runs(x.get("title").unwrap_or(&Value::Null))
                            .first()
                            .and_then(|r| r.get("navigationEndpoint"));
                        let thumb = x.get("thumbnail").and_then(thumbnail);
                        let sub_runs = x.get("subtitle").map(runs).unwrap_or(&[]);
                        let main = if let Some((vid, ty)) = nav.and_then(watch_endpoint) {
                            let (artists, album, duration) = byline(sub_runs);
                            Parsed::Item(Item::Song {
                                track: Track {
                                    id: vid.into(),
                                    title,
                                    artists,
                                    album,
                                    duration_secs: duration,
                                    thumbnail: thumb,
                                    explicit: false,
                                    unavailable: false,
                                    catalog_audio: catalog_audio(ty),
                                },
                            })
                        } else if let Some((id, pt)) = nav.and_then(browse_endpoint) {
                            let sub = x.get("subtitle").map(text).unwrap_or_default();
                            browse_item(id, pt, title, strip_label(sub), thumb)
                        } else {
                            Parsed::Bad
                        };
                        let main_artist = match &main {
                            Parsed::Item(Item::Artist { artist }) => {
                                Some(ArtistRef { id: Some(artist.id.clone()), name: artist.title.clone() })
                            }
                            _ => None,
                        };
                        match main {
                            Parsed::Item(i) => items.push(i),
                            Parsed::Ignore => {}
                            Parsed::Bad => stats.skipped += 1,
                        }
                        for mut i in rows(x.get("contents"), stats) {
                            if let (Item::Song { track }, Some(a)) = (&mut i, &main_artist) {
                                if track.artists.is_empty() {
                                    track.artists.push(a.clone());
                                }
                            }
                            items.push(i);
                        }
                        if !items.is_empty() {
                            out.push(Shelf { title: "Top result".into(), style: ShelfStyle::Top, items });
                        }
                    }
                    "musicResponsiveListItemRenderer" | "musicTwoRowItemRenderer" | "playlistPanelVideoRenderer" => {
                        let wrapped = serde_json::json!({ k.clone(): x });
                        match row(&wrapped) {
                            Parsed::Item(i) => push_loose(out, i),
                            Parsed::Ignore => {}
                            Parsed::Bad => stats.skipped += 1,
                        }
                    }
                    // Headers are read separately; menus and buttons hold nothing to list.
                    "header" | "menu" | "menuRenderer" | "buttons" | "musicResponsiveHeaderRenderer"
                    | "musicImmersiveHeaderRenderer" | "musicVisualHeaderRenderer"
                    | "musicDetailHeaderRenderer" | "frameworkUpdates" | "responseContext" => {}
                    _ => sections(x, out, stats),
                }
            }
        }
        Value::Array(a) => a.iter().for_each(|x| sections(x, out, stats)),
        _ => {}
    }
}

/// The first value stored under `key` anywhere in `v`.
pub fn find<'a>(v: &'a Value, key: &str) -> Option<&'a Value> {
    match v {
        Value::Object(m) => m.get(key).or_else(|| m.values().find_map(|x| find(x, key))),
        Value::Array(a) => a.iter().find_map(|x| find(x, key)),
        _ => None,
    }
}

pub fn continuation(v: &Value) -> Option<String> {
    if let Some(t) = find(v, "continuationCommand").and_then(|c| c.get("token")).and_then(Value::as_str) {
        return Some(t.into());
    }
    find(v, "nextContinuationData")
        .and_then(|c| c.get("continuation"))
        .and_then(Value::as_str)
        .map(Into::into)
}

// ---------- pages ----------

pub fn search(query: &str, filter: SearchFilter, v: &Value) -> Result<SearchPage> {
    let mut stats = Stats::default();
    let mut secs = vec![];
    sections(v, &mut secs, &mut stats);
    if secs.is_empty() && stats.skipped > 0 {
        return Err(CoreError::Parse { detail: format!("no readable search results ({} rows skipped)", stats.skipped) });
    }
    let mut top = vec![];
    let (mut songs, mut albums, mut artists, mut playlists) = (vec![], vec![], vec![], vec![]);
    for s in secs {
        if s.style == ShelfStyle::Top && filter == SearchFilter::All {
            top.push(s);
            continue;
        }
        for i in s.items {
            match i {
                Item::Song { .. } => songs.push(i),
                Item::Album { .. } => albums.push(i),
                Item::Artist { .. } => artists.push(i),
                Item::Playlist { .. } => playlists.push(i),
            }
        }
    }
    let mut out = top;
    for (title, items, f) in [
        ("Songs", songs, SearchFilter::Songs),
        ("Albums", albums, SearchFilter::Albums),
        ("Artists", artists, SearchFilter::Artists),
        ("Playlists", playlists, SearchFilter::Playlists),
    ] {
        if items.is_empty() || (filter != SearchFilter::All && filter != f) {
            continue;
        }
        let style = if f == SearchFilter::Songs || filter != SearchFilter::All {
            ShelfStyle::List
        } else {
            ShelfStyle::Carousel
        };
        out.push(Shelf { title: title.into(), style, items });
    }
    Ok(SearchPage { query: query.into(), filter, shelves: out, skipped: stats.skipped, from_cache: false })
}

struct Header {
    title: String,
    subtitle: String,
    description: Option<String>,
    thumbnail: Option<String>,
    artists: Vec<ArtistRef>,
}

fn header(v: &Value) -> Option<Header> {
    let keys = [
        "musicResponsiveHeaderRenderer",
        "musicImmersiveHeaderRenderer",
        "musicVisualHeaderRenderer",
        "musicDetailHeaderRenderer",
        // Mood and genre pages carry only a title.
        "musicHeaderRenderer",
    ];
    let h = keys.iter().find_map(|k| find(v, k))?;
    let title = h.get("title").map(text).unwrap_or_default();
    let strap = h.get("straplineTextOne");
    let artists: Vec<ArtistRef> = strap
        .map(runs)
        .unwrap_or(&[])
        .iter()
        .filter_map(|r| {
            let (id, _) = r.get("navigationEndpoint").and_then(browse_endpoint)?;
            Some(ArtistRef { id: Some(id.into()), name: r.get("text")?.as_str()?.into() })
        })
        .collect();
    let mut sub = vec![];
    for k in ["subtitle", "straplineTextOne", "secondSubtitle", "monthlyListenerCount"] {
        if let Some(t) = h.get(k).map(text).filter(|t| !t.is_empty()) {
            sub.push(t);
        }
    }
    let description = h
        .get("description")
        .map(|d| d.pointer("/musicDescriptionShelfRenderer/description").map(text).unwrap_or_else(|| text(d)))
        .filter(|d| !d.is_empty());
    Some(Header {
        title,
        subtitle: sub.join(" • "),
        description,
        thumbnail: h.get("thumbnail").and_then(thumbnail),
        artists,
    })
}

pub fn page(id: &PageId, v: &Value, now: i64) -> Result<Page> {
    let mut stats = Stats::default();
    let mut secs = vec![];
    sections(v, &mut secs, &mut stats);
    let head = header(v);
    if head.is_none() && secs.is_empty() {
        return Err(CoreError::Parse { detail: format!("nothing readable on the page ({} rows skipped)", stats.skipped) });
    }
    let head = head.unwrap_or(Header {
        title: String::new(),
        subtitle: String::new(),
        description: None,
        thumbnail: None,
        artists: vec![],
    });
    let mut tracks = vec![];
    let track_page = matches!(id, PageId::Album { .. } | PageId::Playlist { .. } | PageId::LikedSongs);
    if track_page {
        // Every song from list shelves is the track list; carousels stay as sections.
        let mut rest = vec![];
        for s in secs {
            if s.style == ShelfStyle::List {
                for i in s.items {
                    if let Item::Song { track } = i {
                        tracks.push(track);
                    }
                }
            } else {
                rest.push(s);
            }
        }
        secs = rest;
    } else if let PageId::Artist { .. } = id {
        if let Some(s) = secs.iter().find(|s| s.style == ShelfStyle::List) {
            tracks = s
                .items
                .iter()
                .filter_map(|i| if let Item::Song { track } = i { Some(track.clone()) } else { None })
                .collect();
        }
    }
    if let PageId::Album { id: album_id } = id {
        for t in &mut tracks {
            if t.album.is_none() {
                t.album = Some(AlbumRef { id: Some(album_id.clone()), name: head.title.clone() });
            }
            if t.artists.is_empty() {
                t.artists = head.artists.clone();
            }
            if t.thumbnail.is_none() {
                t.thumbnail = head.thumbnail.clone();
            }
        }
    }
    Ok(Page {
        id: id.clone(),
        title: head.title,
        subtitle: head.subtitle,
        description: head.description,
        thumbnail: head.thumbnail,
        tracks,
        shelves: secs,
        skipped: stats.skipped,
        fetched_at: now,
        from_cache: false,
        stale: false,
        offline: false,
    })
}

/// The mood and genre tiles of Search's browse page, grouped as YouTube Music groups them.
pub fn moods(v: &Value) -> Vec<MoodGroup> {
    let mut groups = vec![];
    collect_all(v, "gridRenderer", &mut |g| {
        let title = shelf_title(g);
        let moods: Vec<Mood> = g
            .get("items")
            .and_then(Value::as_array)
            .map(Vec::as_slice)
            .unwrap_or(&[])
            .iter()
            .filter_map(|i| {
                let b = i.get("musicNavigationButtonRenderer")?;
                let be = b.pointer("/clickCommand/browseEndpoint")?;
                Some(Mood {
                    title: b.get("buttonText").map(text)?,
                    color: b.pointer("/solid/leftStripeColor").and_then(Value::as_u64).unwrap_or(0xFF8C8C8C) as u32,
                    params: be.get("params")?.as_str()?.into(),
                })
            })
            .collect();
        if !moods.is_empty() {
            groups.push(MoodGroup { title, moods });
        }
    });
    groups
}

/// Completions and quick matches for a half-typed search.
pub fn suggestions(query: &str, v: &Value) -> Suggestions {
    let mut completions = vec![];
    collect_all(v, "searchSuggestionRenderer", &mut |r| {
        if let Some(t) = r.get("suggestion").map(text).filter(|t| !t.is_empty()) {
            completions.push(t);
        }
    });
    let mut items = vec![];
    collect_all(v, "musicResponsiveListItemRenderer", &mut |r| {
        if let Parsed::Item(i) = list_item(r) {
            items.push(i);
        }
    });
    Suggestions { query: query.into(), completions, items }
}

/// Call `f` on every value stored under `key`, outermost first, without looking inside matches.
fn collect_all(v: &Value, key: &str, f: &mut dyn FnMut(&Value)) {
    match v {
        Value::Object(m) => {
            for (k, x) in m {
                if k == key {
                    f(x)
                } else {
                    collect_all(x, key, f)
                }
            }
        }
        Value::Array(a) => a.iter().for_each(|x| collect_all(x, key, f)),
        _ => {}
    }
}

/// Extra tracks from a playlist continuation response.
pub fn continuation_tracks(v: &Value, stats: &mut Stats) -> Vec<Track> {
    let mut secs = vec![];
    sections(v, &mut secs, stats);
    secs.into_iter()
        .flat_map(|s| s.items)
        .filter_map(|i| if let Item::Song { track } = i { Some(track) } else { None })
        .collect()
}

/// Tracks of a radio or watch queue from the `next` endpoint.
pub fn watch_queue(v: &Value) -> Vec<Track> {
    let mut out = vec![];
    fn walk(v: &Value, out: &mut Vec<Track>) {
        match v {
            Value::Object(m) => {
                if let Some(p) = m.get("playlistPanelVideoRenderer") {
                    if let Some(t) = panel_item(p) {
                        out.push(t);
                    }
                    return;
                }
                m.values().for_each(|x| walk(x, out));
            }
            Value::Array(a) => a.iter().for_each(|x| walk(x, out)),
            _ => {}
        }
    }
    walk(v, &mut out);
    let mut seen = std::collections::HashSet::new();
    out.retain(|t| seen.insert(t.id.clone()));
    out
}

pub fn lyrics_browse_id(next: &Value) -> Option<String> {
    fn walk(v: &Value) -> Option<String> {
        match v {
            Value::Object(m) => {
                if let Some(id) = m.get("browseId").and_then(Value::as_str) {
                    if id.starts_with("MPLY") {
                        return Some(id.into());
                    }
                }
                m.values().find_map(walk)
            }
            Value::Array(a) => a.iter().find_map(walk),
            _ => None,
        }
    }
    walk(next)
}

/// Who the account menu belongs to.
pub fn account(v: &Value) -> Option<Account> {
    let h = find(v, "activeAccountHeaderRenderer")?;
    let name = text(&h["accountName"]);
    if name.is_empty() {
        return None;
    }
    let photo = h["accountPhoto"]["thumbnails"].as_array().and_then(|a| a.last()).and_then(|t| t["url"].as_str()).map(String::from);
    let handle = Some(text(&h["channelHandle"])).filter(|s| !s.is_empty());
    Some(Account { name, handle, photo })
}

pub fn plain_lyrics(v: &Value) -> Option<Lyrics> {
    let shelf = find(v, "musicDescriptionShelfRenderer")?;
    let body = text(shelf.get("description")?);
    if body.trim().is_empty() {
        return None;
    }
    let source = shelf.get("footer").map(text).unwrap_or_default();
    Some(Lyrics {
        synced: false,
        lines: body.lines().map(|l| LyricLine { start_ms: 0, text: l.to_string() }).collect(),
        source: if source.is_empty() { "YouTube Music".into() } else { source },
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;

    fn fixture(name: &str) -> Value {
        let p = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("fixtures").join(name);
        serde_json::from_slice(&std::fs::read(p).unwrap()).unwrap()
    }

    fn songs(s: &SearchPage) -> Vec<&Track> {
        s.shelves
            .iter()
            .flat_map(|s| &s.items)
            .filter_map(|i| if let Item::Song { track } = i { Some(track) } else { None })
            .collect()
    }

    #[test]
    fn account_menu_names_the_person() {
        let v = serde_json::json!({ "actions": [{ "openPopupAction": { "popup": { "multiPageMenuRenderer": { "header": {
            "activeAccountHeaderRenderer": {
                "accountName": { "runs": [{ "text": "Sam" }] },
                "channelHandle": { "runs": [{ "text": "@sam" }] },
                "accountPhoto": { "thumbnails": [{ "url": "small" }, { "url": "large" }] }
            }
        } } } } }] });
        let a = account(&v).unwrap();
        assert_eq!((a.name.as_str(), a.handle.as_deref(), a.photo.as_deref()), ("Sam", Some("@sam"), Some("large")));
        assert_eq!(account(&serde_json::json!({})), None);
    }

    #[test]
    fn durations() {
        assert_eq!(parse_duration("3:45"), Some(225));
        assert_eq!(parse_duration("1:02:03"), Some(3723));
        assert_eq!(parse_duration("2013"), None);
        assert_eq!(parse_duration("a:b"), None);
    }

    #[test]
    fn search_all_groups_by_kind() {
        let p = search("daft punk", SearchFilter::All, &fixture("search_all.json")).unwrap();
        let titles: Vec<_> = p.shelves.iter().map(|s| s.title.as_str()).collect();
        assert_eq!(titles[0], "Top result");
        assert!(titles.contains(&"Songs") && titles.contains(&"Albums") && titles.contains(&"Playlists"));
        let s = songs(&p);
        assert!(s.len() >= 5);
        // Rows under the top artist card inherit the artist.
        assert!(s.iter().all(|t| !t.artists.is_empty()), "{s:#?}");
        assert_eq!(p.skipped, 0);
    }

    #[test]
    fn search_songs_has_artists_albums_durations() {
        let p = search("daft punk", SearchFilter::Songs, &fixture("search_songs.json")).unwrap();
        assert_eq!(p.shelves.len(), 1);
        let s = songs(&p);
        assert!(s.len() >= 15);
        let lucky = s.iter().find(|t| t.id == "4D7u5KF7SP8").unwrap();
        assert_eq!(lucky.artists.len(), 3);
        assert_eq!(lucky.artists[0].name, "Daft Punk");
        assert_eq!(lucky.album.as_ref().unwrap().id.as_deref(), Some("MPREb_K8qWMWVqXGi"));
        assert_eq!(lucky.duration_secs, Some(370));
        assert!(lucky.thumbnail.is_some());
    }

    #[test]
    fn search_filtered_kinds() {
        for (f, file) in [
            (SearchFilter::Albums, "search_albums.json"),
            (SearchFilter::Artists, "search_artists.json"),
            (SearchFilter::Playlists, "search_playlists.json"),
        ] {
            let p = search("daft punk", f, &fixture(file)).unwrap();
            assert_eq!(p.shelves.len(), 1, "{f:?}");
            assert!(p.shelves[0].items.len() >= 5, "{f:?}");
            for i in &p.shelves[0].items {
                let ok = matches!(
                    (f, i),
                    (SearchFilter::Albums, Item::Album { .. })
                        | (SearchFilter::Artists, Item::Artist { .. })
                        | (SearchFilter::Playlists, Item::Playlist { .. })
                );
                assert!(ok, "{f:?} {i:?}");
            }
        }
    }

    #[test]
    fn album_page() {
        let id = PageId::Album { id: "MPREb_K8qWMWVqXGi".into() };
        let p = page(&id, &fixture("album.json"), 0).unwrap();
        assert_eq!(p.title, "Random Access Memories");
        assert_eq!(p.tracks.len(), 13);
        assert!(p.subtitle.contains("Daft Punk"));
        assert!(p.thumbnail.is_some());
        let t = &p.tracks[0];
        assert_eq!(t.title, "Give Life Back to Music");
        assert_eq!(t.duration_secs, Some(276));
        assert_eq!(t.album.as_ref().unwrap().name, "Random Access Memories");
        assert!(t.thumbnail.is_some());
    }

    #[test]
    fn playlist_page() {
        let id = PageId::Playlist { id: "VLPLdXJrX9OsbOVq2TKvUc3xGUp2Rm8nTUVh".into() };
        let p = page(&id, &fixture("playlist.json"), 0).unwrap();
        assert!(!p.title.is_empty());
        assert_eq!(p.tracks.len(), 23);
        assert!(p.tracks.iter().all(|t| t.duration_secs.is_some()));
    }

    #[test]
    fn artist_page() {
        let id = PageId::Artist { id: "UCRr1xG_2WIDs18a6cIiCxeA".into() };
        let p = page(&id, &fixture("artist.json"), 0).unwrap();
        assert_eq!(p.title, "Daft Punk");
        assert!(!p.tracks.is_empty());
        let titles: Vec<_> = p.shelves.iter().map(|s| s.title.as_str()).collect();
        assert!(titles.contains(&"Albums"), "{titles:?}");
    }

    #[test]
    fn home_page() {
        let p = page(&PageId::Home, &fixture("home.json"), 0).unwrap();
        assert!(!p.shelves.is_empty());
        assert!(p.shelves.iter().all(|s| !s.items.is_empty()));
    }

    #[test]
    fn radio_and_lyrics() {
        let n = fixture("next_radio.json");
        let q = watch_queue(&n);
        assert!(q.len() >= 20);
        assert_eq!(q[0].id, "5NV6Rdv1a3I");
        assert_eq!(q[0].artists[0].name, "Daft Punk");
        assert_eq!(lyrics_browse_id(&n).as_deref(), Some("MPLYt_dYXkoPsE0o6"));
        let l = plain_lyrics(&fixture("lyrics.json")).unwrap();
        assert!(!l.synced);
        assert!(l.lines.len() > 10);
        assert!(l.source.contains("Musixmatch"));
    }

    #[test]
    fn moods_and_suggestions() {
        let g = moods(&fixture("moods.json"));
        let titles: Vec<_> = g.iter().map(|g| g.title.as_str()).collect();
        assert_eq!(titles, ["Moods & moments", "Genres"]);
        assert!(g[1].moods.len() > 20);
        let chill = &g[0].moods[0];
        assert_eq!((chill.title.as_str(), chill.color), ("Chill", 0xFFA4C5FF));
        assert!(!chill.params.is_empty());

        let cat = PageId::Category { params: chill.params.clone(), title: "Chill".into() };
        let p = page(&cat, &fixture("mood_category.json"), 0).unwrap();
        assert_eq!(p.title, "Chill");
        assert!(p.shelves.len() > 5);

        let s = suggestions("sidhu", &fixture("suggestions.json"));
        assert!(s.completions.len() >= 3, "{:?}", s.completions);
        assert!(s.completions[0].starts_with("sidhu"));
        assert!(!s.items.is_empty());
    }

    #[test]
    fn garbage_rows_are_counted_not_fatal() {
        let v = serde_json::json!({"contents": {"musicShelfRenderer": {"title": {"runs": [{"text": "Songs"}]}, "contents": [
            {"musicResponsiveListItemRenderer": {"flexColumns": []}},
            {"weirdNewRenderer": {}},
            {"musicResponsiveListItemRenderer": {
                "playlistItemData": {"videoId": "abc"},
                "flexColumns": [
                    {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Ok"}]}}},
                    {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Someone"}, {"text": " • "}, {"text": "2:00"}]}}}
                ]}}
        ]}}});
        let p = search("x", SearchFilter::Songs, &v).unwrap();
        assert_eq!(p.skipped, 2);
        let s = songs(&p);
        assert_eq!(s.len(), 1);
        assert_eq!(s[0].artists[0].name, "Someone");
        assert_eq!(s[0].duration_secs, Some(120));
        assert!(page(&PageId::Home, &serde_json::json!({"a": 1}), 0).is_err());
    }
}
