//! Lyrics: YouTube Music's own (plain) and LRCLIB (often time-synced).

use std::time::Duration;

use serde::Deserialize;

use crate::api::Api;
use crate::error::Result;
use crate::model::{LyricLine, Lyrics, LyricsVersion, Track};
use crate::parse;

#[derive(Deserialize)]
struct LrcLib {
    #[serde(rename = "syncedLyrics")]
    synced: Option<String>,
    #[serde(rename = "plainLyrics")]
    plain: Option<String>,
    #[serde(default)]
    instrumental: bool,
}

pub async fn fetch(api: &Api, track: &Track) -> Result<Option<Lyrics>> {
    let (yt, lrc) = tokio::join!(youtube(api, &track.id), lrclib(api, track));
    if let (Err(e), Err(_)) = (&yt, &lrc) {
        // Don't cache "no lyrics" when we simply couldn't ask.
        return Err(e.clone());
    }
    let yt = yt.ok().flatten();
    let lrc = lrc.ok().flatten();
    // Synced wins; otherwise YouTube Music's text; otherwise LRCLIB's plain text.
    if let Some(l) = lrc.as_ref().filter(|l| l.synced) {
        return Ok(Some(l.clone()));
    }
    Ok(yt.or(lrc))
}

async fn youtube(api: &Api, video_id: &str) -> Result<Option<Lyrics>> {
    let next = api.next(video_id, None).await?;
    let Some(id) = parse::lyrics_browse_id(&next) else { return Ok(None) };
    let v = api.browse(&id, false).await?;
    Ok(parse::plain_lyrics(&v))
}

async fn lrclib(api: &Api, t: &Track) -> Result<Option<Lyrics>> {
    let title = clean_title(&t.title);
    let artist = t.artists.first().map(|a| a.name.clone()).unwrap_or_default();
    if artist.is_empty() {
        return Ok(None);
    }
    let mut q = vec![("track_name", title.clone()), ("artist_name", artist.clone())];
    if let Some(a) = &t.album {
        q.push(("album_name", a.name.clone()));
    }
    if let Some(d) = t.duration_secs {
        q.push(("duration", d.to_string()));
    }
    let http = &api.http();
    let get = |url: &'static str, q: Vec<(&'static str, String)>| async move {
        http.get(url)
            .query(&q)
            .header("Lrclib-Client", "Humset (personal Mac player)")
            .timeout(Duration::from_secs(8))
            .send()
            .await
    };
    let resp = get("https://lrclib.net/api/get", q).await?;
    let hit: Option<LrcLib> = if resp.status().is_success() {
        resp.json().await.ok()
    } else {
        // No exact match: search and take the first result with synced lyrics, close in length.
        let resp = get("https://lrclib.net/api/search", vec![("track_name", title), ("artist_name", artist)]).await?;
        let list: Vec<serde_json::Value> = if resp.status().is_success() { resp.json().await.unwrap_or_default() } else { vec![] };
        list.into_iter()
            .filter(|v| match (t.duration_secs, v.get("duration").and_then(|d| d.as_f64())) {
                (Some(want), Some(got)) => (got - want as f64).abs() <= 3.0,
                _ => true,
            })
            .find(|v| v.get("syncedLyrics").map(|s| s.is_string()).unwrap_or(false))
            .and_then(|v| serde_json::from_value(v).ok())
    };
    let Some(hit) = hit else { return Ok(None) };
    if hit.instrumental {
        return Ok(Some(Lyrics {
            synced: false,
            lines: vec![LyricLine { start_ms: 0, text: "♪ Instrumental ♪".into() }],
            source: "LRCLIB".into(),
        }));
    }
    if let Some(lines) = hit.synced.as_deref().map(parse_lrc).filter(|l| !l.is_empty()) {
        return Ok(Some(Lyrics { synced: true, lines, source: "LRCLIB".into() }));
    }
    Ok(hit.plain.filter(|p| !p.trim().is_empty()).map(|p| Lyrics {
        synced: false,
        lines: p.lines().map(|l| LyricLine { start_ms: 0, text: l.into() }).collect(),
        source: "LRCLIB".into(),
    }))
}

/// Every set of lyrics on offer for a song: YouTube Music's own and each LRCLIB upload,
/// which often includes the same song typed in another script (romanized, Shahmukhi, …).
/// With `query`, LRCLIB is searched for that text instead.
pub async fn versions(api: &Api, track: &Track, query: Option<String>) -> Result<Vec<LyricsVersion>> {
    let title = clean_title(&track.title);
    let artist = track.artists.first().map(|a| a.name.clone()).unwrap_or_default();
    let http = &api.http();
    let search = |q: Vec<(&'static str, String)>| async move {
        let resp = http
            .get("https://lrclib.net/api/search")
            .query(&q)
            .header("Lrclib-Client", "Humset (personal Mac player)")
            .timeout(Duration::from_secs(8))
            .send()
            .await?;
        let list: Vec<serde_json::Value> = if resp.status().is_success() { resp.json().await.unwrap_or_default() } else { vec![] };
        Ok::<_, crate::error::CoreError>(list)
    };
    let custom = query.as_deref().map(str::trim).filter(|q| !q.is_empty()).map(String::from);
    let (yt, a, b) = match &custom {
        Some(q) => {
            let (a, b) = tokio::join!(search(vec![("q", q.clone())]), async { Ok(vec![]) });
            (Ok(None), a, b)
        }
        None => {
            tokio::join!(
                youtube(api, &track.id),
                search(vec![("track_name", title.clone()), ("artist_name", artist.clone())]),
                search(vec![("q", title.clone())]),
            )
        }
    };
    if let (Err(e), Err(_)) = (&yt, &a) {
        return Err(e.clone());
    }
    let mut out = vec![];
    if let Ok(Some(l)) = yt {
        out.push(version("YouTube Music".into(), track.title.clone(), artist.clone(), track.duration_secs, l));
    }
    // Words of the song's artist names, to tell this song from others with the same title.
    let artist_words: Vec<String> = track
        .artists
        .iter()
        .flat_map(|a| a.name.split(|c: char| !c.is_alphanumeric()).map(str::to_lowercase).collect::<Vec<_>>())
        .filter(|w| w.chars().count() >= 3)
        .collect();
    let mut seen = std::collections::HashSet::new();
    let mut lrc: Vec<LyricsVersion> = vec![];
    for v in a.unwrap_or_default().into_iter().chain(b.unwrap_or_default()) {
        let id = v.get("id").and_then(|i| i.as_i64()).unwrap_or(-1);
        if !seen.insert(id) {
            continue;
        }
        let got = v.get("duration").and_then(|d| d.as_f64()).map(|d| d.round() as u32);
        // Without a custom search, another artist or a big length difference means a different song.
        if custom.is_none() {
            let by = v.get("artistName").and_then(|x| x.as_str()).unwrap_or_default().to_lowercase();
            if !artist_words.is_empty() && !artist_words.iter().any(|w| by.contains(w.as_str())) {
                continue;
            }
            if let (Some(want), Some(got)) = (track.duration_secs, got) {
                if want.abs_diff(got) > 20 {
                    continue;
                }
            }
        }
        let Ok(hit) = serde_json::from_value::<LrcLib>(v.clone()) else { continue };
        let Some(l) = to_lyrics(hit) else { continue };
        let s = |k: &str| v.get(k).and_then(|x| x.as_str()).unwrap_or_default().to_string();
        lrc.push(version(format!("LRCLIB #{id}"), s("trackName"), s("artistName"), got, l));
    }
    // Synced first, then closest in length.
    lrc.sort_by_key(|v| (!v.synced, v.duration_secs.zip(track.duration_secs).map(|(a, b)| a.abs_diff(b)).unwrap_or(99)));
    // Several uploads are often the same text; keep one of each.
    let mut texts = std::collections::HashSet::new();
    for v in lrc {
        let key: String = v.lyrics.lines.iter().take(6).map(|l| l.text.to_lowercase()).collect();
        if texts.insert((v.synced, key)) {
            out.push(v);
        }
    }
    out.truncate(24);
    Ok(out)
}

fn version(source: String, title: String, artist: String, duration: Option<u32>, lyrics: Lyrics) -> LyricsVersion {
    let all: String = lyrics.lines.iter().map(|l| l.text.as_str()).collect::<Vec<_>>().join(" ");
    let preview = lyrics
        .lines
        .iter()
        .map(|l| l.text.trim())
        .filter(|t| !t.is_empty() && !t.starts_with('♪'))
        .take(2)
        .collect::<Vec<_>>()
        .join(" / ");
    LyricsVersion {
        source,
        title,
        artist,
        synced: lyrics.synced,
        script: script(&all).into(),
        preview,
        duration_secs: duration,
        lyrics,
    }
}

fn to_lyrics(hit: LrcLib) -> Option<Lyrics> {
    if hit.instrumental {
        return None;
    }
    if let Some(lines) = hit.synced.as_deref().map(parse_lrc).filter(|l| !l.is_empty()) {
        return Some(Lyrics { synced: true, lines, source: "LRCLIB".into() });
    }
    hit.plain.filter(|p| !p.trim().is_empty()).map(|p| Lyrics {
        synced: false,
        lines: p.lines().map(|l| LyricLine { start_ms: 0, text: l.into() }).collect(),
        source: "LRCLIB".into(),
    })
}

/// Lyrics from a file the person picked: LRC if it has timestamps, otherwise plain text.
pub fn from_text(text: &str, name: &str) -> Option<Lyrics> {
    let timed = parse_lrc(text);
    if timed.len() >= 3 {
        return Some(Lyrics { synced: true, lines: timed, source: name.into() });
    }
    let lines: Vec<LyricLine> = text
        .lines()
        .filter(|l| !(l.starts_with('[') && l.trim_end().ends_with(']')))
        .map(|l| LyricLine { start_ms: 0, text: l.trim_end().into() })
        .collect();
    lines.iter().any(|l| !l.text.trim().is_empty()).then(|| Lyrics { synced: false, lines, source: name.into() })
}

/// The writing system most letters in `s` belong to.
pub fn script(s: &str) -> &'static str {
    let mut counts: std::collections::HashMap<&'static str, usize> = Default::default();
    for c in s.chars().filter(|c| c.is_alphabetic()) {
        let name = match c as u32 {
            0x0041..=0x024F | 0x1E00..=0x1EFF => "Latin",
            0x0370..=0x03FF => "Greek",
            0x0400..=0x04FF => "Cyrillic",
            0x0590..=0x05FF => "Hebrew",
            0x0600..=0x06FF | 0x0750..=0x077F | 0xFB50..=0xFDFF | 0xFE70..=0xFEFF => "Arabic script",
            0x0900..=0x097F => "Devanagari",
            0x0980..=0x09FF => "Bengali",
            0x0A00..=0x0A7F => "Gurmukhi",
            0x0A80..=0x0AFF => "Gujarati",
            0x0B80..=0x0BFF => "Tamil",
            0x0C00..=0x0C7F => "Telugu",
            0x0C80..=0x0CFF => "Kannada",
            0x0D00..=0x0D7F => "Malayalam",
            0x0E00..=0x0E7F => "Thai",
            0x3040..=0x30FF => "Japanese",
            0xAC00..=0xD7AF | 0x1100..=0x11FF => "Korean",
            0x4E00..=0x9FFF => "Chinese characters",
            _ => "Other",
        };
        *counts.entry(name).or_default() += 1;
    }
    counts.into_iter().max_by_key(|(_, n)| *n).map(|(k, _)| k).unwrap_or("Latin")
}

/// "[01:02.34] words" lines into timed lines, sorted.
pub fn parse_lrc(s: &str) -> Vec<LyricLine> {
    let mut out = vec![];
    for line in s.lines() {
        let mut rest = line.trim();
        let mut stamps = vec![];
        while let Some(stripped) = rest.strip_prefix('[') {
            let Some((tag, after)) = stripped.split_once(']') else { break };
            match stamp(tag) {
                Some(ms) => stamps.push(ms),
                None => break,
            }
            rest = after;
        }
        for ms in stamps {
            out.push(LyricLine { start_ms: ms, text: rest.trim().to_string() });
        }
    }
    out.sort_by_key(|l| l.start_ms);
    out
}

fn stamp(tag: &str) -> Option<u64> {
    let (m, s) = tag.split_once(':')?;
    let m: u64 = m.trim().parse().ok()?;
    let s: f64 = s.trim().parse().ok()?;
    Some(m * 60_000 + (s * 1000.0).round() as u64)
}

/// Drop "(feat. …)", "(Official Audio)" and similar, which LRCLIB titles don't carry.
pub fn clean_title(t: &str) -> String {
    let noise = ["feat", "ft.", "official", "audio", "video", "lyric", "remaster", "visualizer", "hq", "hd"];
    let mut out = String::new();
    let mut depth = 0;
    let mut buf = String::new();
    for ch in t.chars() {
        match ch {
            '(' | '[' => {
                if depth == 0 {
                    buf.clear();
                }
                depth += 1;
                buf.push(ch);
            }
            ')' | ']' if depth > 0 => {
                depth -= 1;
                buf.push(ch);
                if depth == 0 {
                    let l = buf.to_lowercase();
                    if !noise.iter().any(|n| l.contains(n)) {
                        out.push_str(&buf);
                    }
                    buf.clear();
                }
            }
            _ if depth > 0 => buf.push(ch),
            _ => out.push(ch),
        }
    }
    out.push_str(&buf);
    let out = out.split_whitespace().collect::<Vec<_>>().join(" ");
    // "Artist - Title" uploads: keep the title part.
    match out.split_once(" - ") {
        Some((_, title)) if !title.is_empty() => title.trim().to_string(),
        _ => out,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lrc() {
        let l = parse_lrc("[ar: X]\n[00:01.50] One\n[00:00.20][00:03.00]Two\nnoise");
        assert_eq!(l.len(), 3);
        assert_eq!((l[0].start_ms, l[0].text.as_str()), (200, "Two"));
        assert_eq!((l[1].start_ms, l[1].text.as_str()), (1500, "One"));
    }

    #[test]
    fn scripts_and_files() {
        assert_eq!(script("ਮੇਰੇ ਨਾਂ ਦੇ ਖਰੀਦ ਕੇ ਤੂ share ਰੱਖਲਾ"), "Gurmukhi");
        assert_eq!(script("Mere naa de khareed ke"), "Latin");
        assert_eq!(script("میرے ناں دے"), "Arabic script");
        let l = from_text("[ti:x]\n[00:01.00]a\n[00:02.00]b\n[00:03.00]c", "song.lrc").unwrap();
        assert!(l.synced);
        let l = from_text("one\n\ntwo", "notes.txt").unwrap();
        assert!(!l.synced);
        assert_eq!(l.lines.len(), 3);
        assert!(from_text("  \n", "x").is_none());
    }

    #[test]
    fn titles() {
        assert_eq!(clean_title("Get Lucky (feat. Pharrell Williams)"), "Get Lucky");
        assert_eq!(clean_title("Daft Punk - One More Time [HQ]"), "One More Time");
        assert_eq!(clean_title("Song (Live)"), "Song (Live)");
    }
}
