//! tools/probe: run one request against the real service and print the parsed result.
//!
//!   probe search <query> [all|songs|albums|artists|playlists]
//!   probe page <home|album|artist|playlist> [id]
//!   probe radio <videoId>
//!   probe lyrics <videoId>
//!   probe stream <videoId>
//!   probe measure [n]        milestone 0: lookup times over n songs
//!   probe live               the daily live check: a few requests and one lookup
//!   probe helpers [update]

use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Instant;

use humset_core::model::*;
use humset_core::Core;

static REQ: AtomicU64 = AtomicU64::new(1);
fn req() -> u64 {
    REQ.fetch_add(1, Ordering::Relaxed)
}

fn data_dir() -> String {
    let home = std::env::var("HOME").unwrap();
    std::env::var("HUMSET_DATA").unwrap_or(format!("{home}/Library/Application Support/Humset Music"))
}

fn line(t: &Track) -> String {
    let d = t.duration_secs.map(|d| format!("{}:{:02}", d / 60, d % 60)).unwrap_or_default();
    let album = t.album.as_ref().map(|a| format!(" — {}", a.name)).unwrap_or_default();
    format!("{:<11} {:>6}  {} · {}{}", t.id, d, t.title, t.artist_line(), album)
}

fn print_sections(secs: &[Shelf]) {
    for s in secs {
        println!("\n## {} ({:?}, {})", if s.title.is_empty() { "(untitled)" } else { &s.title }, s.style, s.items.len());
        for i in s.items.iter().take(8) {
            match i {
                Item::Song { track } => println!("  ♪ {}", line(track)),
                Item::Album { album } => println!("  ◉ {}  {} · {}", album.id, album.title, album.subtitle),
                Item::Artist { artist } => println!("  ☺ {}  {} · {}", artist.id, artist.title, artist.subtitle),
                Item::Playlist { playlist } => println!("  ≡ {}  {} · {}", playlist.id, playlist.title, playlist.subtitle),
            }
        }
    }
}

fn percentile(v: &mut [u64], p: f64) -> u64 {
    if v.is_empty() {
        return 0;
    }
    v.sort();
    v[((v.len() as f64 - 1.0) * p).round() as usize]
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let cmd = args.first().map(String::as_str).unwrap_or("help");
    let core = Core::new(
        CoreConfig { data_dir: data_dir(), cache_dir: std::env::temp_dir().display().to_string(), device_name: "probe".into() },
        None,
    )
        .expect("core");
    let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();
    let code = rt.block_on(async {
        match cmd {
            "search" => {
                let q = args.get(1).cloned().unwrap_or("daft punk".into());
                let f = match args.get(2).map(String::as_str) {
                    Some("songs") => SearchFilter::Songs,
                    Some("albums") => SearchFilter::Albums,
                    Some("artists") => SearchFilter::Artists,
                    Some("playlists") => SearchFilter::Playlists,
                    _ => SearchFilter::All,
                };
                let t = Instant::now();
                match core.search(req(), q, f).await {
                    Ok(p) => {
                        println!("{} ms, skipped {}, cached {}", t.elapsed().as_millis(), p.skipped, p.from_cache);
                        print_sections(&p.shelves);
                        0
                    }
                    Err(e) => {
                        eprintln!("error: {e}");
                        1
                    }
                }
            }
            "page" => {
                let id = args.get(2).cloned().unwrap_or_default();
                let pid = match args.get(1).map(String::as_str) {
                    Some("album") => PageId::Album { id },
                    Some("artist") => PageId::Artist { id },
                    Some("playlist") => PageId::Playlist { id },
                    Some("history") => PageId::History,
                    _ => PageId::Home,
                };
                let t = Instant::now();
                match core.page(req(), pid, CachePolicy::Network).await {
                    Ok(p) => {
                        println!("{} ms · {} · {} · skipped {}", t.elapsed().as_millis(), p.title, p.subtitle, p.skipped);
                        for tr in p.tracks.iter().take(30) {
                            println!("  {}", line(tr));
                        }
                        if p.tracks.len() > 30 {
                            println!("  … {} tracks", p.tracks.len());
                        }
                        print_sections(&p.shelves);
                        0
                    }
                    Err(e) => {
                        eprintln!("error: {e}");
                        1
                    }
                }
            }
            "radio" => match core.radio(req(), args.get(1).cloned().unwrap_or_default()).await {
                Ok(ts) => {
                    ts.iter().for_each(|t| println!("{}", line(t)));
                    0
                }
                Err(e) => {
                    eprintln!("error: {e}");
                    1
                }
            },
            "versions" => match core.lyrics_versions(req(), args.get(1).cloned().unwrap_or_default(), args.get(2).cloned()).await {
                Ok(vs) => {
                    for v in vs {
                        println!("{:<16} synced {:<5} {:<14} {} — {} | {}", v.source, v.synced, v.script, v.title, v.artist, v.preview);
                    }
                    0
                }
                Err(e) => {
                    println!("failed: {e}");
                    1
                }
            },
            "moods" => match core.moods(req()).await {
                Ok(g) => {
                    for g in g {
                        println!("{}: {}", g.title, g.moods.iter().map(|m| m.title.as_str()).collect::<Vec<_>>().join(", "));
                    }
                    0
                }
                Err(e) => {
                    println!("failed: {e}");
                    1
                }
            },
            "suggest" => match core.suggest(req(), args.get(1).cloned().unwrap_or_default()).await {
                Ok(s) => {
                    println!("{:?} + {} items", s.completions, s.items.len());
                    0
                }
                Err(e) => {
                    println!("failed: {e}");
                    1
                }
            },
            "lyrics" => match core.lyrics(req(), args.get(1).cloned().unwrap_or_default()).await {
                Ok(Some(l)) => {
                    println!("source {} · synced {}", l.source, l.synced);
                    for x in l.lines.iter().take(15) {
                        println!("  [{:>6}] {}", x.start_ms, x.text);
                    }
                    0
                }
                Ok(None) => {
                    println!("no lyrics");
                    0
                }
                Err(e) => {
                    eprintln!("error: {e}");
                    1
                }
            },
            "stream" => {
                let id = args.get(1).cloned().unwrap_or("dQw4w9WgXcQ".into());
                let t = Instant::now();
                let warm = core.helper_status().await;
                println!("helper {:?} via {:?} in {} ms", warm.ytdlp_version, warm.python, t.elapsed().as_millis());
                for refresh in [false, false, true] {
                    let t = Instant::now();
                    match core.stream(req(), id.clone(), refresh).await {
                        Ok(s) => println!(
                            "{} ms (lookup {} ms) {} {:?} kbps, expires in {} min",
                            t.elapsed().as_millis(),
                            s.lookup_ms,
                            s.mime,
                            s.bitrate_kbps,
                            (s.expires_at - humset_core::util::now()) / 60
                        ),
                        Err(e) => {
                            eprintln!("error: {e}");
                            return 1;
                        }
                    }
                }
                0
            }
            "measure" => {
                let n: usize = args.get(1).and_then(|x| x.parse().ok()).unwrap_or(50);
                let mut ids = vec![];
                for q in ["daft punk", "radiohead", "taylor swift", "kendrick lamar", "beatles", "arijit singh", "bad bunny", "miles davis"] {
                    if let Ok(p) = core.search(req(), q.into(), SearchFilter::Songs).await {
                        for s in p.shelves {
                            for i in s.items {
                                if let Item::Song { track } = i {
                                    if !ids.contains(&track.id) {
                                        ids.push(track.id);
                                    }
                                }
                            }
                        }
                    }
                    if ids.len() >= n {
                        break;
                    }
                }
                ids.truncate(n);
                let t = Instant::now();
                let st = core.helper_status().await;
                println!("helper start {} ms ({:?})", t.elapsed().as_millis(), st.ytdlp_version);
                let mut times = vec![];
                let mut fails = 0;
                for (k, id) in ids.iter().enumerate() {
                    let t = Instant::now();
                    match core.stream(req(), id.clone(), true).await {
                        Ok(_) => times.push(t.elapsed().as_millis() as u64),
                        Err(e) => {
                            fails += 1;
                            eprintln!("  {id}: {e}");
                        }
                    }
                    if (k + 1) % 10 == 0 {
                        eprintln!("  {}/{}", k + 1, ids.len());
                    }
                }
                let mut v = times.clone();
                println!(
                    "new-song lookups: n={} failed={} median={} ms p90={} ms max={} ms",
                    times.len(),
                    fails,
                    percentile(&mut v, 0.5),
                    percentile(&mut v, 0.9),
                    v.last().copied().unwrap_or(0)
                );
                let t = Instant::now();
                let _ = core.stream(req(), ids[0].clone(), false).await;
                println!("reused link: {} µs", t.elapsed().as_micros());
                0
            }
            "live" => {
                let mut broken = vec![];
                let checks: Vec<(&str, PageId)> = vec![
                    ("home", PageId::Home),
                    ("album", PageId::Album { id: "MPREb_K8qWMWVqXGi".into() }),
                    ("artist", PageId::Artist { id: "UCRr1xG_2WIDs18a6cIiCxeA".into() }),
                    ("playlist", PageId::Playlist { id: "VLPLdXJrX9OsbOVq2TKvUc3xGUp2Rm8nTUVh".into() }),
                ];
                match core.search(req(), "daft punk".into(), SearchFilter::Songs).await {
                    Ok(p) if !p.shelves.is_empty() && p.skipped == 0 => println!("ok    search"),
                    Ok(p) => broken.push(format!("search: {} sections, {} skipped", p.shelves.len(), p.skipped)),
                    Err(e) => broken.push(format!("search: {e}")),
                }
                for (name, id) in checks {
                    match core.page(req(), id, CachePolicy::Network).await {
                        Ok(p) if p.offline => broken.push(format!("{name}: offline")),
                        Ok(p) if p.skipped > 0 => broken.push(format!("{name}: {} rows skipped", p.skipped)),
                        Ok(_) => println!("ok    {name}"),
                        Err(e) => broken.push(format!("{name}: {e}")),
                    }
                }
                match core.radio(req(), "5NV6Rdv1a3I".into()).await {
                    Ok(t) if t.len() > 10 => println!("ok    radio"),
                    Ok(t) => broken.push(format!("radio: only {} songs", t.len())),
                    Err(e) => broken.push(format!("radio: {e}")),
                }
                match core.stream(req(), "5NV6Rdv1a3I".into(), true).await {
                    Ok(s) => println!("ok    stream ({} ms)", s.lookup_ms),
                    Err(e) => broken.push(format!("stream: {e}")),
                }
                for b in &broken {
                    println!("BROKE {b}");
                }
                if broken.is_empty() { 0 } else { 2 }
            }
            "helpers" => {
                let s = if args.get(1).map(String::as_str) == Some("update") {
                    match core.update_helpers().await {
                        Ok(s) => s,
                        Err(e) => {
                            eprintln!("error: {e}");
                            return 1;
                        }
                    }
                } else {
                    core.helper_status().await
                };
                println!("{s:#?}");
                0
            }
            _ => {
                eprintln!("{}", include_str!("probe.rs").lines().skip(2).take(9).map(|l| l.trim_start_matches("//!")).collect::<Vec<_>>().join("\n"));
                1
            }
        }
    });
    std::process::exit(code);
}
