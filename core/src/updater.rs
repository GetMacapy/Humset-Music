//! Keeps yt-dlp and Deno current in Application Support/Humset Music/helpers.
//!
//! Each download is checked against the checksum its project publishes. The
//! previous yt-dlp is kept as yt-dlp.prev to fall back to.

use std::path::Path;
use std::time::Duration;

use sha2::{Digest, Sha256};

use crate::error::{CoreError, Result};
use crate::model::HelperStatus;
use crate::stream::Streams;

const YTDLP_BASE: &str = "https://github.com/yt-dlp/yt-dlp/releases/latest/download";
const DENO_BASE: &str = "https://github.com/denoland/deno/releases/latest/download";
const DENO_ZIP: &str = "deno-aarch64-apple-darwin.zip";

fn helper_err(e: impl std::fmt::Display) -> CoreError {
    CoreError::Helper { detail: e.to_string() }
}

async fn get(http: &reqwest::Client, url: &str) -> Result<Vec<u8>> {
    let r = http.get(url).timeout(Duration::from_secs(600)).send().await?;
    if !r.status().is_success() {
        return Err(CoreError::Http { status: r.status().as_u16() });
    }
    Ok(r.bytes().await?.to_vec())
}

fn sha256(b: &[u8]) -> String {
    hex::encode(Sha256::digest(b))
}

fn file_sha(p: &Path) -> Option<String> {
    std::fs::read(p).ok().map(|b| sha256(&b))
}

/// Install anything missing and update yt-dlp when a new release is out.
pub async fn update(http: &reqwest::Client, streams: &Streams) -> Result<HelperStatus> {
    let dir = streams.helpers_dir().to_path_buf();
    std::fs::create_dir_all(&dir).map_err(helper_err)?;
    let mut notes = vec![];
    let mut updated = false;

    // yt-dlp
    let sums = String::from_utf8_lossy(&get(http, &format!("{YTDLP_BASE}/SHA2-256SUMS")).await?).to_string();
    let want = sums
        .lines()
        .find_map(|l| {
            let mut it = l.split_whitespace();
            let (h, name) = (it.next()?, it.next()?);
            (name == "yt-dlp").then(|| h.to_lowercase())
        })
        .ok_or_else(|| helper_err("yt-dlp's checksum list has no entry for the zipapp"))?;
    let target = dir.join("yt-dlp");
    if file_sha(&target).as_deref() != Some(want.as_str()) {
        let bytes = get(http, &format!("{YTDLP_BASE}/yt-dlp")).await?;
        if sha256(&bytes) != want {
            return Err(helper_err("downloaded yt-dlp does not match its published checksum"));
        }
        let new = dir.join("yt-dlp.new");
        std::fs::write(&new, &bytes).map_err(helper_err)?;
        set_exec(&new)?;
        let backup = dir.join("yt-dlp.rollback");
        let had_previous = target.exists();
        if had_previous {
            std::fs::copy(&target, &backup).map_err(helper_err)?;
        }
        // Publish a complete archive in one operation. Active lookups can keep using the old one.
        std::fs::rename(&new, &target).map_err(helper_err)?;
        streams.restart().await;
        match streams.warm_up().await {
            Ok(v) => {
                if had_previous {
                    std::fs::rename(&backup, dir.join("yt-dlp.prev")).map_err(helper_err)?;
                }
                notes.push(format!("yt-dlp updated to {v}"));
                updated = true;
            }
            Err(e) => {
                if !had_previous {
                    std::fs::remove_file(&target).map_err(helper_err)?;
                    streams.restart().await;
                    return Err(e);
                }
                std::fs::rename(&backup, &target).map_err(helper_err)?;
                streams.restart().await;
                streams.warm_up().await?;
                notes.push(format!("new yt-dlp failed to start ({e}); kept the previous version"));
            }
        }
    } else {
        notes.push("yt-dlp is current".into());
    }

    // Deno, the JavaScript runtime yt-dlp uses for YouTube's challenges (Mac only).
    let deno = dir.join("deno");
    if cfg!(target_os = "macos") && !deno.exists() {
        let sum_line = String::from_utf8_lossy(&get(http, &format!("{DENO_BASE}/{DENO_ZIP}.sha256sum")).await?).to_string();
        let want = sum_line.split_whitespace().next().unwrap_or("").to_lowercase();
        let zip = get(http, &format!("{DENO_BASE}/{DENO_ZIP}")).await?;
        if want.is_empty() || sha256(&zip) != want {
            return Err(helper_err("downloaded Deno does not match its published checksum"));
        }
        let zp = dir.join("deno.zip");
        std::fs::write(&zp, &zip).map_err(helper_err)?;
        let ok = tokio::process::Command::new("/usr/bin/ditto")
            .args(["-x", "-k"])
            .arg(&zp)
            .arg(&dir)
            .status()
            .await
            .map_err(helper_err)?
            .success();
        let _ = std::fs::remove_file(&zp);
        if !ok {
            return Err(helper_err("couldn't unpack Deno"));
        }
        set_exec(&deno)?;
        streams.restart().await;
        notes.push("installed Deno".into());
        updated = true;
    }

    let mut s = status(streams).await;
    if s.ytdlp_version.is_none() {
        return Err(helper_err(s.message));
    }
    s.updated = updated;
    s.message = notes.join("; ");
    Ok(s)
}

/// Put yt-dlp.prev back, for when a new release breaks lookups.
pub fn rollback(dir: &Path) -> Result<()> {
    let prev = dir.join("yt-dlp.prev");
    if !prev.exists() {
        return Err(helper_err("no previous yt-dlp to go back to"));
    }
    std::fs::rename(&prev, dir.join("yt-dlp")).map_err(helper_err)
}

pub async fn status(streams: &Streams) -> HelperStatus {
    let dir = streams.helpers_dir();
    let warm = streams.warm_up().await;
    HelperStatus {
        ytdlp_version: warm.as_ref().ok().cloned(),
        deno_present: dir.join("deno").exists(),
        python: streams.python(),
        updated: false,
        message: match warm {
            Ok(_) => "ready".into(),
            Err(e) => e.to_string(),
        },
    }
}

fn set_exec(p: &Path) -> Result<()> {
    use std::os::unix::fs::PermissionsExt;
    std::fs::set_permissions(p, std::fs::Permissions::from_mode(0o755)).map_err(helper_err)
}
