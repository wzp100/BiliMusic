//! Only successful, read-only metadata may be cached. Never cache credentials,
//! play URLs, account status, or server errors. A cache belongs to one session.
use crate::Result;
use serde_json::Value;
use std::{
    collections::HashMap,
    future::Future,
    sync::{Arc, Mutex},
    time::Duration,
};
use tokio::{sync::Mutex as AsyncMutex, time::Instant};

const ENTRIES: usize = 64;
const MAX_BYTES: usize = 128 * 1024;

pub(crate) fn lifetime(path: &str) -> Option<u64> {
    match path {
        "/x/web-interface/view" | "/x/copyright-music-publicity/bgm/detail" => Some(600),
        "/x/centralization/interface/music/comprehensive/web/rank"
        | "/x/centralization/interface/new/music" => Some(900),
        "/x/player/wbi/v2" => Some(120),
        "/x/web-interface/history/cursor"
        | "/x/v3/fav/folder/created/list-all"
        | "/x/v3/fav/resource/list" => Some(60),
        _ => None,
    }
}

type Slot = Arc<AsyncMutex<Option<(Instant, Vec<u8>)>>>;

#[derive(Default, Clone)]
pub(crate) struct Cache(Arc<Mutex<HashMap<String, (Instant, Slot)>>>);

impl Cache {
    pub(crate) fn clear(&self) {
        // Outstanding requests can fill their own orphaned slot, but cannot
        // insert themselves back into the cache after a refresh.
        self.0.lock().unwrap().clear();
    }

    pub(crate) async fn read(
        &self,
        path: &str,
        params: super::Pairs<'_>,
        seconds: u64,
        fetch: impl Future<Output = Result<Value>>,
    ) -> Result<Value> {
        let key = serde_json::to_string(&(path, params))?;
        if key.len() > 4096 {
            return fetch.await;
        }
        let slot = {
            let mut map = self.0.lock().unwrap();
            if map.len() >= ENTRIES && !map.contains_key(&key) {
                if let Some(old) = map.iter().min_by_key(|(_, v)| v.0).map(|(k, _)| k.clone()) {
                    map.remove(&old);
                }
            }
            let (when, slot) = map
                .entry(key)
                .or_insert_with(|| (Instant::now(), Slot::default()));
            *when = Instant::now();
            slot.clone()
        };
        // Metadata lookup, automatic lyrics and queue expansion often ask for
        // the same view concurrently. Cancellation releases this lock.
        let mut cell = slot.lock().await;
        if let Some((created, bytes)) = cell.as_ref() {
            if created.elapsed() < Duration::from_secs(seconds) {
                return Ok(serde_json::from_slice(bytes)?);
            }
        }
        let value = fetch.await?;
        if !value.is_null() {
            let bytes = serde_json::to_vec(&value)?;
            if bytes.len() <= MAX_BYTES {
                *cell = Some((Instant::now(), bytes));
            }
        }
        Ok(value)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::Error;
    use std::cell::Cell;

    #[tokio::test]
    async fn coalesces_in_flight_and_does_not_cache_failure_or_expired_data() {
        let calls = Cell::new(0);
        let request = || async {
            tokio::task::yield_now().await;
            calls.set(calls.get() + 1);
            Ok(Value::from(calls.get()))
        };
        let cache = Cache::default();
        assert!(cache
            .read("q", &[], 5, async { Err(Error::Network) })
            .await
            .is_err());
        let (a, b) = tokio::join!(
            cache.read("q", &[], 5, request()),
            cache.read("q", &[], 5, request())
        );
        assert_eq!(a.unwrap(), b.unwrap());
        assert_eq!(calls.get(), 1);
        assert_eq!(cache.read("q", &[], 0, request()).await.unwrap(), 2);
        assert_eq!(
            cache
                .read("q", &[("page", "2")], 5, request())
                .await
                .unwrap(),
            3
        );
        cache.clear();
        assert_eq!(cache.read("q", &[], 5, request()).await.unwrap(), 4);
        for n in 0..=ENTRIES {
            cache.read(&n.to_string(), &[], 1, request()).await.unwrap();
        }
        assert_eq!(cache.0.lock().unwrap().len(), ENTRIES);
    }

    #[tokio::test]
    async fn refresh_during_old_read_cannot_resurrect_stale_data() {
        let cache = Cache::default();
        cache
            .read("q", &[], 5, async {
                cache.clear();
                Ok(Value::from(1))
            })
            .await
            .unwrap();
        assert_eq!(
            cache
                .read("q", &[], 5, async { Ok(Value::from(2)) })
                .await
                .unwrap(),
            2
        );
        assert_eq!(lifetime("/x/player/playurl"), None);
        assert_eq!(lifetime("/x/web-interface/nav"), None);
    }
}
