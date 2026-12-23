use thiserror::Error;

/// Every exported call that can fail returns this. No panics cross the boundary.
#[derive(Debug, Clone, Error, uniffi::Error)]
pub enum CoreError {
    #[error("You're offline")]
    Offline,
    #[error("The request timed out")]
    Timeout,
    #[error("YouTube is limiting requests; try again in {retry_after_secs} s")]
    RateLimited { retry_after_secs: u64 },
    #[error("YouTube answered with HTTP {status}")]
    Http { status: u16 },
    #[error("YouTube's response changed: {detail}")]
    Parse { detail: String },
    #[error("Not found")]
    NotFound,
    #[error("Not in the cache")]
    NotCached,
    #[error("Can't play this track: {reason}")]
    Unavailable { reason: String },
    #[error("Cancelled")]
    Cancelled,
    #[error("Playback helper problem: {detail}")]
    Helper { detail: String },
    #[error("Sign in to see your library")]
    SignedOut,
    #[error("Storage problem: {detail}")]
    Storage { detail: String },
    #[error("{detail}")]
    Internal { detail: String },
    /// Pairing or syncing with the other device failed.
    #[error("{detail}")]
    Sync { detail: String },
}

impl CoreError {
    pub fn internal(m: impl std::fmt::Display) -> Self {
        CoreError::Internal { detail: m.to_string() }
    }

    pub(crate) fn needs_verification(&self) -> bool {
        matches!(self, CoreError::Helper { detail } if detail.to_ascii_lowercase().contains("not a bot"))
    }

    /// Worth one automatic retry for a read.
    pub fn retryable(&self) -> bool {
        matches!(self, CoreError::Timeout | CoreError::Offline)
            || matches!(self, CoreError::Http { status } if *status >= 500)
    }

    /// The network could not be reached at all, so a stored copy is the best answer.
    pub fn is_network(&self) -> bool {
        matches!(
            self,
            CoreError::Timeout | CoreError::Offline | CoreError::RateLimited { .. }
        ) || matches!(self, CoreError::Http { status } if *status >= 500)
    }
}

impl From<rusqlite::Error> for CoreError {
    fn from(e: rusqlite::Error) -> Self {
        CoreError::Storage { detail: e.to_string() }
    }
}

impl From<reqwest::Error> for CoreError {
    fn from(e: reqwest::Error) -> Self {
        if e.is_timeout() {
            CoreError::Timeout
        } else if e.is_connect() {
            CoreError::Offline
        } else if let Some(s) = e.status() {
            CoreError::Http { status: s.as_u16() }
        } else if e.is_decode() {
            CoreError::Parse { detail: e.to_string() }
        } else {
            CoreError::Offline
        }
    }
}

pub type Result<T, E = CoreError> = std::result::Result<T, E>;
