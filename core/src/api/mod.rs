use crate::{
    network::{Api, Pairs},
    *,
};
use md5::{Digest, Md5};
use serde_json::Value;
use std::time::{Duration, Instant};

pub fn text(v: &Value) -> String {
    match v {
        Value::String(s) => s.clone(),
        Value::Number(n) => n.to_string(),
        _ => String::new(),
    }
}
pub fn first(v: &Value, keys: &[&str]) -> String {
    keys.iter()
        .map(|k| text(&v[*k]))
        .find(|s| !s.is_empty())
        .unwrap_or_default()
}
pub fn nonempty(s: String) -> Option<String> {
    (!s.is_empty()).then_some(s)
}
pub fn required(v: &Value) -> Result<String> {
    nonempty(text(v)).ok_or(Error::Response)
}
pub fn count(v: &Value) -> i64 {
    let s = text(v).replace(',', "");
    let (n, scale) = if let Some(t) = s.strip_suffix('万') {
        (t, 10000.)
    } else if let Some(t) = s.strip_suffix('亿') {
        (t, 100000000.)
    } else {
        (s.as_str(), 1.)
    };
    (n.parse::<f64>().unwrap_or(0.) * scale).round() as i64
}
pub fn duration(v: &Value) -> f64 {
    let n = text(v)
        .split(':')
        .try_fold(0., |acc, part| {
            part.parse::<f64>().ok().map(|x| acc * 60. + x)
        })
        .unwrap_or_default();
    if n.is_finite() {
        n.max(0.)
    } else {
        0.
    }
}

fn encode(value: &str) -> String {
    let mut s = String::new();
    for b in value.bytes() {
        match b {
            b'!' | b'\'' | b'(' | b')' | b'*' => {}
            b'a'..=b'z' | b'A'..=b'Z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                s.push(b as char)
            }
            _ => {
                use std::fmt::Write;
                write!(s, "%{b:02X}").unwrap();
            }
        }
    }
    s
}
/// Bilibili WBI request format, retained for compatibility with the previous clients.
pub fn signed_query(params: Pairs<'_>, key: &str, ts: i64) -> Result<String> {
    const INDEX: [usize; 32] = [
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35, 27, 43, 5, 49, 33, 9, 42, 19,
        29, 28, 14, 39, 12, 38, 41, 13,
    ];
    if key.len() != 64 || !key.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(Error::Response);
    }
    let mix: String = INDEX
        .map(|i| key.as_bytes()[i] as char)
        .into_iter()
        .collect();
    let stamp = ts.to_string();
    let mut args = params.to_vec();
    args.push(("wts", &stamp));
    args.sort_by_key(|pair| pair.0);
    let q = args
        .into_iter()
        .map(|(k, v)| format!("{}={}", encode(k), encode(v)))
        .collect::<Vec<_>>()
        .join("&");
    let hash = Md5::digest(format!("{q}{mix}"));
    Ok(format!("{q}&w_rid={hash:x}"))
}
impl Api {
    async fn wbi_key(&self) -> Result<String> {
        let mut cached = self.key.lock().await;
        if let Some((when, key)) = cached.as_ref() {
            if when.elapsed() < Duration::from_secs(6 * 3600) {
                return Ok(key.clone());
            }
        }
        self.bootstrap().await;
        let nav = self.raw("/x/web-interface/nav", &[]).await?;
        let mut key = String::new();
        for field in ["img_url", "sub_url"] {
            let url = required(&nav["data"]["wbi_img"][field])?;
            let part = url
                .rsplit('/')
                .next()
                .and_then(|p| p.split('.').next())
                .ok_or(Error::Response)?;
            if part.len() != 32 {
                return Err(Error::Response);
            }
            key.push_str(part);
        }
        *cached = Some((Instant::now(), key.clone()));
        Ok(key)
    }
    pub async fn signed(&self, path: &str, params: Pairs<'_>) -> Result<Value> {
        let fetch = self.signed_uncached(path, params);
        match network::cache::lifetime(path) {
            Some(seconds) => self.cache.read(path, params, seconds, fetch).await,
            None => fetch.await,
        }
    }
    async fn signed_uncached(&self, path: &str, params: Pairs<'_>) -> Result<Value> {
        for attempt in 0..2 {
            let query = signed_query(
                params,
                &self.wbi_key().await?,
                chrono::Utc::now().timestamp(),
            )?;
            let result = self.get(&format!("{path}?{query}"), &[]).await;
            if attempt == 0
                && matches!(result, Err(Error::Remote(-403 | -400)) | Err(Error::Access))
            {
                *self.key.lock().await = None;
            } else {
                return result;
            }
        }
        Err(Error::Response)
    }
}
