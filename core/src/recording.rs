//! Match a music video to the separately released recording using catalog metadata.

use crate::model::{Item, SearchPage, Track};
use std::cmp::Reverse;

fn normalized(text: &str) -> String {
    text.to_lowercase()
        .replace('&', " and ")
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

fn title(track: &Track) -> String {
    let mut rest = track.title.as_str();
    if let Some((prefix, song)) = rest.split_once(" - ") {
        if track
            .artists
            .first()
            .is_some_and(|artist| normalized(prefix) == normalized(&artist.name))
        {
            rest = song;
        }
    }
    let mut title = String::new();
    while let Some(open) = rest.find(['(', '[']) {
        let close = if rest.as_bytes()[open] == b'(' {
            ')'
        } else {
            ']'
        };
        let Some(end) = rest[open + 1..].find(close).map(|i| i + open + 1) else {
            break;
        };
        title.push_str(&rest[..open]);
        let label = normalized(&rest[open + 1..end]);
        if !matches!(
            label.as_str(),
            "official music video"
                | "official video"
                | "music video"
                | "official audio"
                | "official lyric video"
                | "lyric video"
                | "lyrics"
                | "official visualizer"
        ) {
            title.push_str(&rest[open..=end]);
        }
        rest = &rest[end + 1..];
    }
    title.push_str(rest);
    normalized(&title)
}

fn album_match(source: &Track, candidate: &Track) -> u8 {
    match (&source.album, &candidate.album) {
        (Some(a), Some(b)) if a.id.is_some() && a.id == b.id => 2,
        (Some(a), Some(b)) if normalized(&a.name) == normalized(&b.name) => 1,
        _ => 0,
    }
}

pub fn query(source: &Track) -> Option<String> {
    let artist = source.artists.first()?;
    let title = title(source);
    if artist.name.trim().is_empty() || title.is_empty() {
        return None;
    }
    Some(format!("{} {title}", artist.name))
}

pub fn preferred<'a>(source: &Track, page: &'a SearchPage) -> Option<&'a Track> {
    let artist = source.artists.first()?;
    let source_title = title(source);
    let candidates = page
        .shelves
        .iter()
        .flat_map(|s| &s.items)
        .filter_map(|item| match item {
            Item::Song { track } if track.catalog_audio == Some(true) && !track.unavailable => {
                Some(track)
            }
            _ => None,
        });
    candidates
        .filter(|candidate| {
            let Some(other) = candidate.artists.first() else {
                return false;
            };
            let same_artist = match (&artist.id, &other.id) {
                (Some(a), Some(b)) => a == b,
                _ => normalized(&artist.name) == normalized(&other.name),
            };
            same_artist && title(candidate) == source_title
        })
        .min_by_key(|candidate| {
            (
                candidate.id != source.id,
                Reverse(album_match(source, candidate)),
                candidate.explicit != source.explicit,
            )
        })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{model::SearchFilter, parse};

    fn catalog() -> SearchPage {
        let fixture = serde_json::from_str(include_str!("../fixtures/search_songs.json")).unwrap();
        parse::search("Daft Punk", SearchFilter::Songs, &fixture).unwrap()
    }

    fn video() -> Track {
        let fixture = serde_json::from_str(include_str!("../fixtures/next_radio.json")).unwrap();
        parse::watch_queue(&fixture)
            .into_iter()
            .find(|track| track.id == "5NV6Rdv1a3I")
            .unwrap()
    }

    #[test]
    fn a_video_prefers_the_matching_catalog_recording() {
        let source = video();
        let page = catalog();
        let audio = preferred(&source, &page).unwrap();
        assert_eq!(source.catalog_audio, Some(false));
        assert_eq!(audio.catalog_audio, Some(true));
        assert_eq!(audio.id, "4D7u5KF7SP8");
        assert_ne!(source.duration_secs, audio.duration_secs);
        assert_eq!(preferred(audio, &page).unwrap().id, audio.id);
    }

    #[test]
    fn never_substitutes_a_different_edit_or_performer() {
        let mut source = video();
        let page = catalog();
        let original_title = source.title.clone();
        source.title.push_str(" (Live)");
        assert!(preferred(&source, &page).is_none());
        source.title = original_title;
        source.artists[0].id = Some("UC_unrelated_artist".into());
        assert!(preferred(&source, &page).is_none());
    }
}
