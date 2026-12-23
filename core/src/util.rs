use std::collections::HashMap;
use std::hash::Hash;
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

use futures::future::{BoxFuture, FutureExt, Shared};

pub fn now() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs() as i64).unwrap_or(0)
}

pub fn now_ms() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

/// If two callers ask for the same thing at once, they share one future (fetching rule 2).
pub struct SingleFlight<K, V: Clone> {
    inflight: std::sync::Arc<Mutex<HashMap<K, Shared<BoxFuture<'static, V>>>>>,
}

impl<K: Eq + Hash + Clone + Send + 'static, V: Clone + Send + Sync + 'static> SingleFlight<K, V> {
    pub fn new() -> Self {
        Self { inflight: Default::default() }
    }

    pub async fn run<F>(&self, key: K, make: impl FnOnce() -> F) -> V
    where
        F: std::future::Future<Output = V> + Send + 'static,
    {
        let fut = {
            let mut map = self.inflight.lock().unwrap();
            if let Some(f) = map.get(&key) {
                f.clone()
            } else {
                let map2 = self.inflight.clone();
                let k2 = key.clone();
                let inner = make();
                let f = async move {
                    let v = inner.await;
                    map2.lock().unwrap().remove(&k2);
                    v
                }
                .boxed()
                .shared();
                map.insert(key, f.clone());
                f
            }
        };
        fut.await
    }
}
