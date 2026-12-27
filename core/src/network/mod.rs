//! Shared HTTP policy. Session cookies only travel to the two first-party hosts.
use crate::*;
use reqwest::{header, Client, RequestBuilder, Response};
use serde_json::Value;
use std::{
    collections::BTreeMap,
    sync::{Arc, Mutex},
    time::Duration,
};
use url::Url;

pub(crate) mod cache;
pub mod stream;

#[cfg(all(debug_assertions, feature = "test-transport"))]
#[path = "../../../tests/fixtures/transport.rs"]
pub(crate) mod fixtures;

pub const API: &str = "https://api.bilibili.com";
pub const PASSPORT: &str = "https://passport.bilibili.com";
pub const REFERER: &str = "https://www.bilibili.com/";
pub(crate) const USER_AGENT: &str = concat!(
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 ",
    "(KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"
);
pub type Pairs<'a> = &'a [(&'a str, &'a str)];

#[derive(Clone)]
pub struct Api {
    #[cfg(all(debug_assertions, feature = "test-transport"))]
    pub(crate) fixture_root: Option<Arc<std::path::PathBuf>>,
    pub(crate) client: Client,
    pub(crate) cache: cache::Cache,
    cookies: Arc<Mutex<BTreeMap<String, String>>>,
    pub(crate) key: Arc<tokio::sync::Mutex<Option<(std::time::Instant, String)>>>,
}

fn session_key(key: &str) -> bool {
    matches!(
        key,
        "SESSDATA"
            | "bili_jct"
            | "DedeUserID"
            | "DedeUserID__ckMd5"
            | "sid"
            | "buvid3"
            | "buvid4"
            | "b_nut"
            | "bili_ticket"
            | "bili_ticket_expires"
    )
}

impl Api {
    pub fn new(cookies: &str) -> Result<Self> {
        let client = Client::builder()
            .user_agent(USER_AGENT)
            .redirect(reqwest::redirect::Policy::none())
            .connect_timeout(Duration::from_secs(10))
            .read_timeout(Duration::from_secs(25))
            .build()?;
        let api = Self {
            #[cfg(all(debug_assertions, feature = "test-transport"))]
            fixture_root: None,
            client,
            cookies: Default::default(),
            key: Default::default(),
            cache: Default::default(),
        };
        for pair in cookies.split(';') {
            api.absorb(pair);
        }
        Ok(api)
    }
    pub(crate) fn for_app(cookies: &str, _root: &std::path::Path) -> Result<Self> {
        #[cfg(all(debug_assertions, feature = "test-transport"))]
        if _root.join("offline.test").is_file() {
            let mut api = Self::new("DedeUserID=91; bili_jct=example; buvid3=unit")?;
            api.fixture_root = Some(Arc::new(_root.to_path_buf()));
            return Ok(api);
        }
        Self::new(cookies)
    }
    pub(crate) fn guest(&self) -> Self {
        let api = self.isolated();
        api.cookies.lock().unwrap().clear();
        api
    }
    /// An independent cookie jar ensures cancelled login jobs cannot mutate the live session.
    pub fn isolated(&self) -> Self {
        Self {
            #[cfg(all(debug_assertions, feature = "test-transport"))]
            fixture_root: self.fixture_root.clone(),
            client: self.client.clone(),
            cookies: Arc::new(Mutex::new(self.cookies.lock().unwrap().clone())),
            key: Default::default(),
            cache: Default::default(),
        }
    }
    pub fn absorb(&self, set: &str) {
        let Some((key, value)) = set.split(';').next().unwrap_or("").trim().split_once('=') else {
            return;
        };
        if !session_key(key) || !value.bytes().all(|b| b.is_ascii_graphic()) {
            return;
        }
        let mut jar = self.cookies.lock().unwrap();
        if value.is_empty() || set.to_ascii_lowercase().contains("max-age=0") {
            jar.remove(key);
        } else {
            jar.insert(key.to_string(), value.to_string());
        }
    }
    pub fn cookie(&self, key: &str) -> Option<String> {
        self.cookies.lock().unwrap().get(key).cloned()
    }
    pub fn session(&self) -> String {
        self.cookies
            .lock()
            .unwrap()
            .iter()
            .map(|(k, v)| format!("{k}={v}"))
            .collect::<Vec<_>>()
            .join("; ")
    }
    fn first_party(&self, builder: RequestBuilder) -> RequestBuilder {
        let mut r = builder
            .header(header::REFERER, REFERER)
            .header(header::ORIGIN, "https://www.bilibili.com")
            .timeout(Duration::from_secs(20));
        let cookies = self.session();
        if !cookies.is_empty() {
            r = r.header(header::COOKIE, cookies);
        }
        r
    }
    async fn execute(
        &self,
        request: RequestBuilder,
        first_party: bool,
        retry: bool,
    ) -> Result<Response> {
        for attempt in 0..=2 {
            let req = request.try_clone().ok_or(Error::Invalid("请求无效"))?;
            #[cfg(all(debug_assertions, feature = "test-transport"))]
            let response = if let Some(root) = &self.fixture_root {
                Ok(fixtures::respond(req.build()?, root).await?)
            } else {
                req.send().await
            };
            #[cfg(not(all(debug_assertions, feature = "test-transport")))]
            let response = req.send().await;
            match response {
                Ok(r) if retry && attempt < 2 && matches!(r.status().as_u16(), 502..=504) => {}
                Err(_) if retry && attempt < 2 => {}
                Err(_) => return Err(Error::Network),
                Ok(r) => {
                    if first_party {
                        for value in r.headers().get_all(header::SET_COOKIE) {
                            if let Ok(v) = value.to_str() {
                                self.absorb(v);
                            }
                        }
                    }
                    match r.status().as_u16() {
                        200..=299 => return Ok(r),
                        401 => return Err(Error::Session),
                        403 => return Err(Error::Access),
                        412 => return Err(Error::Verification),
                        429 => return Err(Error::RateLimited),
                        n => return Err(Error::Remote(n.into())),
                    }
                }
            }
            tokio::time::sleep(Duration::from_millis(250 << attempt)).await;
        }
        Err(Error::Network)
    }
    pub async fn bootstrap(&self) {
        if self.cookie("buvid3").is_none() {
            let _ = self
                .execute(
                    self.first_party(self.client.get(REFERER))
                        .timeout(Duration::from_secs(5)),
                    true,
                    false,
                )
                .await;
        }
    }
    pub async fn raw(&self, path: &str, params: Pairs<'_>) -> Result<Value> {
        let req = self.first_party(self.client.get(format!("{API}{path}")).query(params));
        json(self.execute(req, true, true).await?).await
    }
    pub async fn get(&self, path: &str, params: Pairs<'_>) -> Result<Value> {
        let fetch = async { data(self.raw(path, params).await?) };
        match cache::lifetime(path) {
            Some(seconds) => self.cache.read(path, params, seconds, fetch).await,
            None => fetch.await,
        }
    }
    pub async fn passport(&self, path: &str, params: Pairs<'_>, post: bool) -> Result<Value> {
        let url = format!("{PASSPORT}/x/passport-login/{path}");
        let req = if post {
            self.client.post(url).form(params)
        } else {
            self.client.get(url).query(params)
        };
        data(json(self.execute(self.first_party(req), true, !post).await?).await?)
    }
    pub async fn favorite(&self, aid: &str, folder: &str) -> Result<()> {
        let csrf = self.cookie("bili_jct").ok_or(Error::Session)?;
        let req = self
            .client
            .post(format!("{API}/x/v3/fav/resource/deal"))
            .form(&[
                ("rid", aid),
                ("type", "2"),
                ("add_media_ids", folder),
                ("del_media_ids", ""),
                ("csrf", &csrf),
            ]);
        data(json(self.execute(self.first_party(req), true, false).await?).await?)?;
        self.cache.clear();
        Ok(())
    }
    pub async fn external_json(&self, url: &str, params: Pairs<'_>) -> Result<Value> {
        let mut req = self
            .client
            .get(url)
            .query(params)
            .timeout(Duration::from_secs(12));
        if url.starts_with("https://www.oiapi.net/") { /* never attach Bilibili cookies */
        } else if media_url(url).is_some() {
            req = req.header(header::REFERER, REFERER);
        } else {
            return Err(Error::Access);
        }
        let fetch = async { json(self.execute(req, false, true).await?).await };
        if media_url(url).is_some() {
            self.cache.read(url, params, 120, fetch).await
        } else {
            fetch.await
        }
    }
    pub(crate) async fn video_page(&self, bvid: &str, page: usize) -> Result<String> {
        if !bvid.starts_with("BV")
            || bvid.len() > 32
            || !bvid.bytes().all(|c| c.is_ascii_alphanumeric())
        {
            return Err(Error::Invalid("视频标识无效"));
        }
        let path = format!("{REFERER}video/{bvid}/?p={page}");
        let fetch = async {
            let req = self
                .first_party(self.client.get(&path))
                .timeout(Duration::from_secs(8));
            let mut response = self.execute(req, true, false).await?;
            let mut bytes = vec![];
            while let Some(chunk) = response.chunk().await? {
                if bytes.len() + chunk.len() > 3 * 1024 * 1024 {
                    return Err(Error::Response);
                }
                bytes.extend_from_slice(&chunk);
            }
            Ok(Value::from(
                String::from_utf8(bytes).map_err(|_| Error::Response)?,
            ))
        };
        Ok(self
            .cache
            .read(&path, &[], 600, fetch)
            .await?
            .as_str()
            .unwrap_or_default()
            .to_string())
    }
    pub(crate) async fn latest_release(&self) -> Result<ReleaseInfo> {
        let local = ReleaseInfo::local();
        let slug = local
            .project
            .strip_prefix("https://github.com/")
            .ok_or(Error::Response)?;
        let req = self
            .client
            .get(format!(
                "https://api.github.com/repos/{slug}/releases/latest"
            ))
            .header(header::ACCEPT, "application/vnd.github+json")
            .timeout(Duration::from_secs(12));
        let response = match self.execute(req, false, true).await {
            Err(Error::Remote(404)) => return Err(Error::Invalid("项目尚未发布正式版本")),
            value => value?,
        };
        ReleaseInfo::from_release(&json(response).await?)
    }
    pub async fn audio(&self, url: &str) -> Result<Response> {
        let url = media_url(url).ok_or(Error::Access)?;
        self.execute(
            self.client.get(url).header(header::REFERER, REFERER),
            false,
            true,
        )
        .await
    }
}

async fn json(mut response: Response) -> Result<Value> {
    let mut bytes = vec![];
    while let Some(chunk) = response.chunk().await? {
        if bytes.len() + chunk.len() > 16 * 1024 * 1024 {
            return Err(Error::Response);
        }
        bytes.extend_from_slice(&chunk);
    }
    serde_json::from_slice(&bytes).map_err(|_| Error::Response)
}
pub fn data(mut json: Value) -> Result<Value> {
    match json
        .get("code")
        .and_then(Value::as_i64)
        .ok_or(Error::Response)?
    {
        0 => Ok(json["data"].take()),
        -101 | -111 => Err(Error::Session),
        -352 | -412 | -105 => Err(Error::Verification),
        -403 => Err(Error::Access),
        -509 | -799 => Err(Error::RateLimited),
        code => Err(Error::Remote(code)),
    }
}
pub fn media_url(src: &str) -> Option<String> {
    let url = if src.starts_with("//") {
        format!("https:{src}")
    } else {
        src.strip_prefix("http://")
            .map(|s| format!("https://{s}"))
            .unwrap_or_else(|| src.to_owned())
    };
    let parsed = Url::parse(&url).ok()?;
    let host = parsed.host_str()?;
    (parsed.scheme() == "https"
        && parsed.username().is_empty()
        && parsed.password().is_none()
        && parsed.port().is_none()
        && [
            ".bilivideo.com",
            ".bilivideo.cn",
            ".hdslb.com",
            ".bilibili.com",
            ".akamaized.net",
        ]
        .iter()
        .any(|s| host.ends_with(s)))
    .then_some(url)
}
