use super::Payload;
use crate::*;
use reqwest::{
    header::{HeaderMap, HeaderValue, ETAG, IF_MATCH, IF_NONE_MATCH},
    Client, Method, StatusCode,
};
use std::time::Duration;
use url::Url;

// If-Match accepts a wildcard or a list, but a GET must supply exactly one
// strong entity tag. Replaying "*" would authorize overwriting any revision.
fn strong_etag(headers: &HeaderMap) -> Option<HeaderValue> {
    let mut tags = headers.get_all(ETAG).iter();
    let tag = tags.next()?;
    if tags.next().is_some() {
        return None;
    }
    let opaque = tag.as_bytes().strip_prefix(b"\"")?.strip_suffix(b"\"")?;
    opaque
        .iter()
        .all(|&b| matches!(b, 0x21 | 0x23..=0x7e | 0x80..=0xff))
        .then(|| tag.clone())
}

#[derive(Clone)]
pub struct WebDav {
    client: Client,
    root: Url,
    user: String,
    password: String,
}
impl WebDav {
    pub fn new(url: &str, user: &str, password: &str) -> Result<Self> {
        // Validate the authority before stripping trailing slashes. Otherwise
        // "https://" becomes "https:" and is treated as a bare host name.
        let url = url.trim();
        let authority = url
            .split_once("://")
            .map_or(url, |(_, rest)| rest)
            .split('/')
            .next()
            .unwrap_or_default();
        if authority.is_empty()
            || authority.ends_with(':')
            || url.contains('\\')
            || url.chars().any(char::is_control)
        {
            return Err(Error::Invalid("WebDAV 地址无效"));
        }
        let mut base = url.trim_end_matches('/').to_string();
        if !base.contains("://") {
            base = format!("https://{base}");
        }
        let root =
            Url::parse(&format!("{base}/")).map_err(|_| Error::Invalid("WebDAV 地址无效"))?;
        if !(root.scheme() == "https"
            || (root.scheme() == "http"
                && matches!(root.host_str(), Some("localhost" | "127.0.0.1" | "[::1]"))))
            || root.host_str().is_none()
            || !root.username().is_empty()
            || root.password().is_some()
            || root.fragment().is_some()
            || root.query().is_some()
            || user.trim().is_empty()
            || user.contains(':')
            || user.chars().any(char::is_control)
            || password.is_empty()
        {
            return Err(Error::Invalid("请提供 HTTPS 目录地址和独立的 WebDAV 凭据"));
        }
        let client = Client::builder()
            .redirect(reqwest::redirect::Policy::none())
            .timeout(Duration::from_secs(30))
            .build()?;
        Ok(Self {
            client,
            root,
            user: user.to_string(),
            password: password.to_string(),
        })
    }
    fn request(&self, method: Method, path: &str) -> reqwest::RequestBuilder {
        self.client
            .request(method, self.root.join(path).expect("constant DAV path"))
            .basic_auth(&self.user, Some(&self.password))
    }
    async fn send(&self, req: reqwest::RequestBuilder) -> Result<reqwest::Response> {
        #[cfg(all(debug_assertions, feature = "test-transport"))]
        if self.root.host_str() == Some("sync.bilimusic.invalid") {
            return crate::network::fixtures::dav(req.build()?);
        }
        Ok(req.send().await?)
    }
    async fn get(&self) -> Result<Option<(Payload, Option<HeaderValue>)>> {
        let mut r = self
            .send(self.request(Method::GET, "bilimusic/sync.json"))
            .await?;
        if r.status() == StatusCode::NOT_FOUND {
            return Ok(None);
        }
        check(r.status())?;
        if r.status() != StatusCode::OK {
            return Err(Error::Invalid("未能读取完整的同步文件"));
        }
        let etag = strong_etag(r.headers());
        let mut body = Vec::new();
        while let Some(chunk) = r.chunk().await? {
            if body.len() + chunk.len() > 64 * 1024 * 1024 {
                return Err(Error::Invalid("同步文件过大"));
            }
            body.extend_from_slice(&chunk);
        }
        Ok(Some((Payload::parse(&body)?, etag)))
    }
    /// Never replace malformed remote content during a merge. Commit locally
    /// only after the server accepts this exact version.
    pub async fn run(&self, mode: SyncMode, local: Payload) -> Result<Option<Payload>> {
        if mode == SyncMode::Test {
            let r = self
                .send(
                    self.request(Method::from_bytes(b"PROPFIND").unwrap(), "")
                        .header("Depth", "0"),
                )
                .await?;
            check(r.status())?;
            return Ok(None);
        }
        if mode == SyncMode::Download {
            let mut p = self
                .get()
                .await?
                .ok_or(Error::Invalid("云端没有同步文件"))?
                .0;
            p.device_id.clone_from(&local.device_id);
            return Ok(Some(p));
        }
        local.validate()?;
        for _ in 0..3 {
            let mut put = self.request(Method::PUT, "bilimusic/sync.json");
            let merged = if mode == SyncMode::Upload {
                local.clone()
            } else if let Some((remote, etag)) = self.get().await? {
                let tag = etag.ok_or(Error::Invalid("服务器未提供强 ETag，无法安全合并"))?;
                put = put.header(IF_MATCH, tag);
                local.merge(&remote)?
            } else {
                put = put.header(IF_NONE_MATCH, "*");
                local.clone()
            };
            let mk = self
                .send(self.request(Method::from_bytes(b"MKCOL").unwrap(), "bilimusic/"))
                .await?;
            if mk.status() != StatusCode::METHOD_NOT_ALLOWED {
                check(mk.status())?;
            }
            let r = self.send(put.json(&merged)).await?;
            if r.status() == StatusCode::PRECONDITION_FAILED && mode == SyncMode::Merge {
                continue;
            }
            check(r.status())?;
            return Ok(Some(merged));
        }
        Err(Error::Conflict)
    }
}
fn check(status: StatusCode) -> Result<()> {
    match status.as_u16() {
        200..=299 => Ok(()),
        401 | 403 => Err(Error::Access),
        409 | 412 => Err(Error::Conflict),
        code => Err(Error::Remote(code.into())),
    }
}
