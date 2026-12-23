//! Queue order, shuffle and repeat. Plain logic, no I/O.

use rand::seq::SliceRandom;
use serde::{Deserialize, Serialize};

use crate::model::{QueueAction, QueueEntry, QueueSnapshot, RepeatMode, Track};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Queue {
    /// Play order.
    entries: Vec<QueueEntry>,
    current: Option<usize>,
    /// Order before shuffling, as uids; present only while shuffle is on.
    unshuffled: Option<Vec<u64>>,
    repeat: RepeatMode,
    next_uid: u64,
    #[serde(default)]
    version: u64,
}

impl Default for Queue {
    fn default() -> Self {
        Self { entries: vec![], current: None, unshuffled: None, repeat: RepeatMode::Off, next_uid: 1, version: 0 }
    }
}

impl Queue {
    fn wrap(&mut self, tracks: Vec<Track>) -> Vec<QueueEntry> {
        tracks
            .into_iter()
            .map(|track| {
                let uid = self.next_uid;
                self.next_uid += 1;
                QueueEntry { uid, track }
            })
            .collect()
    }

    fn index_of(&self, uid: u64) -> Option<usize> {
        self.entries.iter().position(|e| e.uid == uid)
    }

    fn current_uid(&self) -> Option<u64> {
        self.current.map(|i| self.entries[i].uid)
    }

    pub fn apply(&mut self, action: QueueAction) -> QueueSnapshot {
        self.apply_with(action, &mut rand::rng())
    }

    pub fn apply_with<R: rand::Rng>(&mut self, action: QueueAction, rng: &mut R) -> QueueSnapshot {
        match action {
            QueueAction::Replace { tracks, start } => {
                let shuffle = self.unshuffled.is_some();
                self.entries = self.wrap(tracks);
                self.unshuffled = None;
                self.current = if self.entries.is_empty() {
                    None
                } else {
                    Some((start as usize).min(self.entries.len() - 1))
                };
                if shuffle {
                    self.shuffle_on(rng);
                }
            }
            QueueAction::PlayNext { tracks } => {
                let new = self.wrap(tracks);
                let at = self.current.map(|c| c + 1).unwrap_or(0);
                if let Some(order) = &mut self.unshuffled {
                    let cu = self.current.map(|i| self.entries[i].uid);
                    let pos = cu.and_then(|u| order.iter().position(|x| *x == u)).map(|p| p + 1).unwrap_or(0);
                    for (k, e) in new.iter().enumerate() {
                        order.insert(pos + k, e.uid);
                    }
                }
                let n = new.len();
                self.entries.splice(at..at, new);
                if self.current.is_none() && n > 0 {
                    self.current = Some(0);
                }
            }
            QueueAction::Append { tracks } => {
                let new = self.wrap(tracks);
                if let Some(order) = &mut self.unshuffled {
                    order.extend(new.iter().map(|e| e.uid));
                }
                let empty = self.entries.is_empty();
                self.entries.extend(new);
                if empty && !self.entries.is_empty() {
                    self.current = Some(0);
                }
            }
            QueueAction::Remove { uid } => {
                if let Some(i) = self.index_of(uid) {
                    self.entries.remove(i);
                    if let Some(order) = &mut self.unshuffled {
                        order.retain(|x| *x != uid);
                    }
                    self.current = match self.current {
                        _ if self.entries.is_empty() => None,
                        Some(c) if i < c => Some(c - 1),
                        // Removing the current entry moves to the one after it.
                        Some(c) if i == c => Some(c.min(self.entries.len() - 1)),
                        other => other,
                    };
                }
            }
            QueueAction::Move { from, to } => {
                let (from, to) = (from as usize, to as usize);
                if from < self.entries.len() && to < self.entries.len() && from != to {
                    let cu = self.current_uid();
                    let e = self.entries.remove(from);
                    self.entries.insert(to, e);
                    self.current = cu.and_then(|u| self.index_of(u));
                }
            }
            QueueAction::Jump { uid } => {
                if let Some(i) = self.index_of(uid) {
                    self.current = Some(i);
                }
            }
            QueueAction::Next => self.advance(false),
            QueueAction::TrackEnded => self.advance(true),
            QueueAction::Previous => {
                if let Some(c) = self.current {
                    if c > 0 {
                        self.current = Some(c - 1);
                    } else if self.repeat == RepeatMode::All && !self.entries.is_empty() {
                        self.current = Some(self.entries.len() - 1);
                    }
                }
            }
            QueueAction::SetShuffle { on } => {
                if on && self.unshuffled.is_none() {
                    self.shuffle_on(rng);
                } else if !on {
                    if let Some(order) = self.unshuffled.take() {
                        let cu = self.current_uid();
                        let mut by_uid: std::collections::HashMap<u64, QueueEntry> =
                            self.entries.drain(..).map(|e| (e.uid, e)).collect();
                        self.entries = order.into_iter().filter_map(|u| by_uid.remove(&u)).collect();
                        // Anything missing from the saved order keeps its place at the end.
                        let mut rest: Vec<_> = by_uid.into_values().collect();
                        rest.sort_by_key(|e| e.uid);
                        self.entries.extend(rest);
                        self.current = cu.and_then(|u| self.index_of(u));
                    }
                }
            }
            QueueAction::SetRepeat { mode } => self.repeat = mode,
            QueueAction::Clear => {
                self.entries.clear();
                self.current = None;
                self.unshuffled = self.unshuffled.as_ref().map(|_| vec![]);
            }
        }
        self.version += 1;
        self.snapshot()
    }

    /// Shuffle everything after the current entry; the current one stays put.
    fn shuffle_on<R: rand::Rng>(&mut self, rng: &mut R) {
        self.unshuffled = Some(self.entries.iter().map(|e| e.uid).collect());
        let cu = self.current_uid();
        if let Some(c) = self.current {
            let cur = self.entries.remove(c);
            self.entries.shuffle(rng);
            self.entries.insert(0, cur);
            self.current = Some(0);
        } else {
            self.entries.shuffle(rng);
        }
        debug_assert_eq!(cu, self.current_uid());
    }

    fn next_index(&self, natural_end: bool) -> Option<usize> {
        let c = self.current?;
        if natural_end && self.repeat == RepeatMode::One {
            return Some(c);
        }
        if c + 1 < self.entries.len() {
            Some(c + 1)
        } else if self.repeat != RepeatMode::Off {
            Some(0)
        } else {
            None
        }
    }

    fn advance(&mut self, natural_end: bool) {
        match self.next_index(natural_end) {
            Some(i) => self.current = Some(i),
            // Past the end: stay on the last track so the player shows it as finished.
            None => {}
        }
    }

    /// True when the current entry is the last one and nothing follows.
    pub fn at_end(&self) -> bool {
        self.next_index(true).is_none()
    }

    pub fn upcoming(&self, n: usize) -> Vec<QueueEntry> {
        let mut out = vec![];
        let Some(mut c) = self.current else { return out };
        for _ in 0..n {
            let next = if c + 1 < self.entries.len() {
                c + 1
            } else if self.repeat != RepeatMode::Off && !self.entries.is_empty() {
                0
            } else {
                break;
            };
            if Some(next) == self.current && !out.is_empty() {
                break;
            }
            out.push(self.entries[next].clone());
            c = next;
        }
        out
    }

    pub fn snapshot(&self) -> QueueSnapshot {
        QueueSnapshot {
            entries: self.entries.clone(),
            current: self.current.map(|c| c as u32),
            next: self.next_index(true).map(|i| self.entries[i].clone()),
            shuffle: self.unshuffled.is_some(),
            repeat: self.repeat,
            version: self.version,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use rand::{rngs::StdRng, Rng, SeedableRng};
    use std::collections::HashSet;

    fn t(i: u32) -> Track {
        Track {
            id: format!("v{i}"),
            title: format!("T{i}"),
            artists: vec![],
            album: None,
            duration_secs: Some(100),
            thumbnail: None,
            explicit: false,
            unavailable: false,
            catalog_audio: None,
        }
    }

    fn ids(q: &QueueSnapshot) -> Vec<String> {
        q.entries.iter().map(|e| e.track.id.clone()).collect()
    }

    #[test]
    fn basic_flow() {
        let mut q = Queue::default();
        let s = q.apply(QueueAction::Replace { tracks: (0..3).map(t).collect(), start: 1 });
        assert_eq!(s.current, Some(1));
        assert_eq!(s.next.unwrap().track.id, "v2");
        let s = q.apply(QueueAction::PlayNext { tracks: vec![t(9)] });
        assert_eq!(ids(&s), ["v0", "v1", "v9", "v2"]);
        let s = q.apply(QueueAction::TrackEnded);
        assert_eq!(s.current, Some(2));
        q.apply(QueueAction::Next);
        let s = q.apply(QueueAction::Next);
        assert_eq!(s.current, Some(3), "stays on the last track at the end");
        assert!(s.next.is_none());
        let s = q.apply(QueueAction::SetRepeat { mode: RepeatMode::All });
        assert_eq!(s.next.unwrap().track.id, "v0");
        let s = q.apply(QueueAction::SetRepeat { mode: RepeatMode::One });
        assert_eq!(s.next.unwrap().track.id, "v2");
        let s = q.apply(QueueAction::TrackEnded);
        assert_eq!(s.current, Some(3));
        let s = q.apply(QueueAction::Next);
        assert_eq!(s.current, Some(0), "next skips even with repeat one");
    }

    #[test]
    fn shuffle_keeps_current_and_restores_order() {
        let mut rng = StdRng::seed_from_u64(7);
        let mut q = Queue::default();
        q.apply_with(QueueAction::Replace { tracks: (0..20).map(t).collect(), start: 5 }, &mut rng);
        let s = q.apply_with(QueueAction::SetShuffle { on: true }, &mut rng);
        assert_eq!(s.entries[s.current.unwrap() as usize].track.id, "v5");
        assert_ne!(ids(&s), (0..20).map(|i| format!("v{i}")).collect::<Vec<_>>());
        q.apply_with(QueueAction::Next, &mut rng);
        let s = q.apply_with(QueueAction::SetShuffle { on: false }, &mut rng);
        assert_eq!(ids(&s), (0..20).map(|i| format!("v{i}")).collect::<Vec<_>>());
    }

    /// Random sequences of actions never lose, duplicate or reorder a track unexpectedly.
    #[test]
    fn random_actions_keep_invariants() {
        for seed in 0..300 {
            let mut rng = StdRng::seed_from_u64(seed);
            let mut q = Queue::default();
            let mut model: Vec<u64> = vec![]; // expected multiset of uids
            let mut next_track = 0;
            for _ in 0..120 {
                let before = q.snapshot();
                let n = before.entries.len();
                let pick = |rng: &mut StdRng| before.entries[rng.random_range(0..n)].uid;
                let mut fresh = |k: usize| {
                    let v: Vec<Track> = (0..k).map(|i| t(next_track + i as u32)).collect();
                    next_track += k as u32;
                    v
                };
                let action = match rng.random_range(0..12) {
                    0 => QueueAction::Replace { tracks: fresh(rng.random_range(0..6)), start: rng.random_range(0..6) },
                    1 => QueueAction::PlayNext { tracks: fresh(rng.random_range(1..3)) },
                    2 => QueueAction::Append { tracks: fresh(rng.random_range(1..4)) },
                    3 if n > 0 => QueueAction::Remove { uid: pick(&mut rng) },
                    4 if n > 1 => QueueAction::Move { from: rng.random_range(0..n as u32), to: rng.random_range(0..n as u32) },
                    5 if n > 0 => QueueAction::Jump { uid: pick(&mut rng) },
                    6 => QueueAction::Next,
                    7 => QueueAction::Previous,
                    8 => QueueAction::TrackEnded,
                    9 => QueueAction::SetShuffle { on: rng.random_bool(0.5) },
                    10 => QueueAction::SetRepeat {
                        mode: [RepeatMode::Off, RepeatMode::All, RepeatMode::One][rng.random_range(0..3)],
                    },
                    11 if rng.random_bool(0.1) => QueueAction::Clear,
                    _ => QueueAction::Next,
                };
                let after = q.apply_with(action.clone(), &mut rng);
                let uids: Vec<u64> = after.entries.iter().map(|e| e.uid).collect();
                let added: Vec<u64> =
                    uids.iter().copied().filter(|u| !before.entries.iter().any(|e| e.uid == *u)).collect();
                match &action {
                    QueueAction::Replace { tracks, .. } => {
                        assert_eq!(added.len(), tracks.len());
                        model = uids.clone();
                    }
                    QueueAction::PlayNext { tracks } | QueueAction::Append { tracks } => {
                        assert_eq!(added.len(), tracks.len(), "seed {seed}");
                        model.extend(added.iter());
                    }
                    QueueAction::Remove { uid } => model.retain(|u| u != uid),
                    QueueAction::Clear => model.clear(),
                    _ => assert!(added.is_empty()),
                }
                // Never lost or duplicated.
                let set: HashSet<_> = uids.iter().collect();
                assert_eq!(set.len(), uids.len(), "duplicate uid, seed {seed}, {action:?}");
                let mut a = uids.clone();
                let mut b = model.clone();
                a.sort();
                b.sort();
                assert_eq!(a, b, "lost or extra entry, seed {seed}, {action:?}");
                // Current is valid.
                match after.current {
                    Some(c) => assert!((c as usize) < uids.len()),
                    None => assert!(uids.is_empty() || matches!(action, QueueAction::Replace { .. })),
                }
                // Only moves and shuffles reorder the entries that were already there.
                let survivors: Vec<u64> = before.entries.iter().map(|e| e.uid).filter(|u| uids.contains(u)).collect();
                let kept: Vec<u64> = uids.iter().copied().filter(|u| survivors.contains(u)).collect();
                if !matches!(action, QueueAction::Move { .. } | QueueAction::SetShuffle { .. }) {
                    assert_eq!(survivors, kept, "unexpected reorder, seed {seed}, {action:?}");
                }
                // The current track survives everything but removing it, replacing or clearing.
                let cur_before = before.current.map(|c| before.entries[c as usize].uid);
                if let (Some(u), QueueAction::SetShuffle { .. } | QueueAction::Move { .. } | QueueAction::Append { .. } | QueueAction::PlayNext { .. } | QueueAction::SetRepeat { .. }) = (cur_before, &action) {
                    assert_eq!(after.current.map(|c| after.entries[c as usize].uid), Some(u), "seed {seed} {action:?}");
                }
            }
        }
    }
}
