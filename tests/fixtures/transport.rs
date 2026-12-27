//! Offline *HTTP* fixture, wired only into debug test builds. The real request
//! builder, API decoding, storage, playback state machine and native views run
//! unchanged. Unknown requests fail locally rather than reaching the network.
use super::*;
use serde_json::json;
use std::{path::Path, sync::LazyLock};

static EXAMPLES: LazyLock<Value> =
    LazyLock::new(|| serde_json::from_str(include_str!("service.json")).unwrap());

pub(crate) async fn respond(request: reqwest::Request, root: &Path) -> Result<Response> {
    let url = request.url();
    let params = url.query_pairs().collect::<BTreeMap<_, _>>();
    let arg = |name: &str| params.get(name).map(|v| v.as_ref()).unwrap_or("");
    let host = url.host_str().ok_or(Error::Access)?;
    let path = url.path();
    let data = &*EXAMPLES;
    if path.contains("/wbi/") && (arg("w_rid").len() != 32 || arg("wts").is_empty()) {
        return Err(Error::Response);
    }
    let example = match (host, path) {
        ("www.bilibili.com", "/") => Value::Null,
        ("api.github.com", "/repos/wzp100/BiliMusic/releases/latest") => {
            if request.headers().contains_key(header::COOKIE)
                || request.headers().contains_key(header::AUTHORIZATION)
            {
                return Err(Error::Access);
            }
            return document(&json!({"tag_name":"v2.9.0","draft":false,"prerelease":false}));
        }
        ("api.bilibili.com", "/x/web-interface/nav") => data["nav"].clone(),
        ("api.bilibili.com", "/x/web-interface/ranking/v2") if arg("rid") == "1003" => {
            data["ranking"].clone()
        }
        ("api.bilibili.com", "/x/web-interface/dynamic/region") if arg("rid") == "3" => {
            if root.join("empty.channel").exists() {
                json!({"archives":[]})
            } else {
                data["channel"].clone()
            }
        }
        ("api.bilibili.com", "/x/centralization/interface/music/comprehensive/web/rank") => {
            let mut response = data["hot"].clone();
            let marker = root.join("loaded.hot");
            if marker.exists() {
                response["list"][0]["music_title"] = Value::from("再会热歌新声");
            } else {
                tokio::fs::write(marker, "fetched").await?;
            }
            response
        }
        ("api.bilibili.com", "/x/centralization/interface/new/music") => data["newSongs"].clone(),
        ("api.bilibili.com", "/x/web-interface/wbi/search/type") => {
            let key = match (arg("search_type"), arg("page")) {
                ("video", "1") => "videos",
                ("video", "2") => "more",
                ("bili_user", "1") => "users",
                _ => return Err(Error::Response),
            };
            if key == "videos" && arg("keyword") == "Album" {
                json!({"result":[{"bvid":"BV1Test00000","aid":1000,"cid":1200,"title":"选集现场","author":"测试乐队","duration":180}],"numPages":1})
            } else if key == "videos" && arg("keyword") == "Tags" {
                json!({"result":[{"bvid":"BV1Meta00001","aid":1020,"cid":2000,"title":"歌名待补全","author":"上传者","duration":180}],"numPages":1})
            } else if key == "videos" && arg("keyword") == "Long" {
                let mut page = data[key].clone();
                for i in 10..30 {
                    page["result"].as_array_mut().unwrap().push(json!({
                        "bvid":format!("BV1Song{i:05}"), "title":format!("曲目 {i}"),"author":"松林"
                    }));
                }
                page
            } else {
                data[key].clone()
            }
        }
        ("api.bilibili.com", "/x/space/wbi/arc/search") if arg("mid") == "91" => {
            data["space"].clone()
        }
        ("api.bilibili.com", "/x/polymer/web-dynamic/v1/feed/all") => data["following"].clone(),
        ("api.bilibili.com", "/x/web-interface/view") => {
            let mut v = data["parts"].clone();
            if arg("bvid") != "BV1Test00000" {
                v["bvid"] = Value::from(arg("bvid"));
                v["pages"] = json!([v["pages"][0]]);
            }
            v
        }
        ("api.bilibili.com", "/x/web-interface/index/top/rcmd") => {
            json!({"item":data["ranking"]["list"]})
        }
        ("api.bilibili.com", "/x/v2/reply") if arg("type") == "1" => {
            let mut page = data["comments"].clone();
            match arg("oid") {
                "1000" | "6061" => {
                    page["page"]["count"] = json!(21);
                    match arg("pn") {
                        "1" => {}
                        "2" => {
                            // The start of a new page can overlap the preceding page.
                            let next = json!({
                                "rpid_str":"1242",
                                "member":{"uname":"海边的听众"},
                                "content":{"message":"评论翻页成功"}
                            });
                            page["replies"].as_array_mut().unwrap().push(next);
                        }
                        _ => return Err(Error::Response),
                    }
                }
                "6062" => return std::future::pending().await,
                _ => {}
            }
            page
        }
        ("api.bilibili.com", "/x/web-interface/history/cursor") => data["history"].clone(),
        ("api.bilibili.com", "/x/v3/fav/folder/created/list-all") if arg("up_mid") == "91" => {
            let mut response = data["folders"].clone();
            if root.join("new.folder").exists() {
                response["list"][0]["title"] = Value::from("更新后的收藏夹");
            } else {
                tokio::fs::write(root.join("new.folder"), "fetched").await?;
            }
            response
        }
        ("api.bilibili.com", "/x/v3/fav/resource/list") if arg("media_id") == "71" => {
            match arg("pn") {
                "1" => data["folderTracks"].clone(),
                "2" if !root.join("fail.page2").exists() => data["folderMore"].clone(),
                _ => return Err(Error::Response),
            }
        }
        ("api.bilibili.com", "/x/v3/fav/resource/deal")
            if request.method() == reqwest::Method::POST =>
        {
            let body = request
                .body()
                .and_then(|b| b.as_bytes())
                .ok_or(Error::Response)?;
            let form = url::form_urlencoded::parse(body).collect::<BTreeMap<_, _>>();
            if form.get("add_media_ids").is_none_or(|s| s != "71") || !form.contains_key("csrf") {
                return Err(Error::Response);
            }
            Value::Null
        }
        ("www.bilibili.com", "/video/BV1Meta00001/") => {
            return Ok(http::Response::new(r#"<html><script>{"tag_type":"bgm","music_id":"61","tag_name":"发现《海岸》"}</script></html>"#.to_owned()).into());
        }
        ("api.bilibili.com", "/x/copyright-music-publicity/bgm/detail")
            if arg("music_id") == "61" =>
        {
            json!({"music_title":"海岸","artists_list":[{"name":"低语乐队"}],"album":"落日"})
        }
        ("api.bilibili.com", "/x/player/wbi/v2") if !arg("cid").is_empty() => {
            let mut value = data["player"].clone();
            if arg("cid") == "1202" {
                value["subtitle"]["subtitles"][1]["subtitle_url"] =
                    Value::from("//fixture.hdslb.com/night.json");
            }
            value
        }
        ("api.bilibili.com", "/x/player/playurl") => {
            if arg("cid") == "711" {
                // Keep this request open until CancelDownload aborts it. Slow
                // accessibility drivers must see the same pending operation.
                std::future::pending::<()>().await;
            }
            data["play"].clone()
        }
        ("media.bilivideo.com", "/tone.wav") => {
            let wave = tokio::fs::read(root.join("Downloads/track_a.wav")).await?;
            return http::Response::builder()
                .header(header::CONTENT_TYPE, "audio/wav")
                .header(header::CONTENT_LENGTH, wave.len())
                .body(wave)
                .map(Into::into)
                .map_err(|_| Error::Response);
        }
        ("passport.bilibili.com", "/x/passport-login/web/qrcode/generate") => data["qr"].clone(),
        ("passport.bilibili.com", "/x/passport-login/web/qrcode/poll") => json!({"code":86101}),
        ("passport.bilibili.com", "/x/passport-login/captcha") => data["captcha"].clone(),
        ("passport.bilibili.com", "/x/passport-login/web/key") => json!({
            "key":include_str!("login-public.pem"), "hash":"fixture"
        }),
        (
            "passport.bilibili.com",
            path @ ("/x/passport-login/web/login"
            | "/x/passport-login/web/sms/send"
            | "/x/passport-login/web/login/sms"),
        ) => {
            if request.method() != reqwest::Method::POST {
                return Err(Error::Response);
            }
            let body = request
                .body()
                .and_then(|b| b.as_bytes())
                .ok_or(Error::Response)?;
            let form = url::form_urlencoded::parse(body).collect::<BTreeMap<_, _>>();
            let field = |key: &str| form.get(key).map(|s| s.as_ref()).unwrap_or("");
            if field("source") != "main_web" {
                return Err(Error::Response);
            }
            if !path.ends_with("/login/sms")
                && (field("token") != "fixture"
                    || field("validate") != "local-validation"
                    || field("challenge") != "local"
                    || field("seccode") != "local-validation|jordan")
            {
                return Err(Error::Verification);
            }
            if path.ends_with("/login") {
                use base64::{engine::general_purpose::STANDARD, Engine};
                let bytes = STANDARD
                    .decode(field("password"))
                    .map_err(|_| Error::Response)?;
                if bytes.len() != 256 || field("username") != "listener" || field("keep") != "1" {
                    return Err(Error::Response);
                }
            } else {
                if field("tel") != "00000000000" || field("cid") != "86" {
                    return Err(Error::Response);
                }
                if path.ends_with("/send") {
                    return document(&json!({"code":0,"data":{"captcha_key":"offline-sms"}}));
                }
                if field("code") != "000000" || field("captcha_key") != "offline-sms" {
                    return Err(Error::Verification);
                }
            }
            return http::Response::builder()
                .header(
                    header::SET_COOKIE,
                    "SESSDATA=test-session; Path=/; HttpOnly; Secure",
                )
                .body(r#"{"code":0,"data":{"status":0}}"#)
                .map(Into::into)
                .map_err(|_| Error::Response);
        }
        ("fixture.hdslb.com", "/night.json") => {
            return document(&json!({"body":[{"from":0,"content":"月光照亮夜航"}]}))
        }
        ("fixture.hdslb.com", "/zh.json") => return document(&data["zh"]),
        ("fixture.hdslb.com", "/en.json") => return document(&data["en"]),
        ("www.oiapi.net", "/api/QQMusicLyric") if arg("id") == "41" => {
            return document(&data["qqLyric"])
        }
        ("www.oiapi.net", "/api/QQMusicLyric") if !arg("keyword").is_empty() => {
            return document(&data["qqSearch"])
        }
        _ => return Err(Error::Access),
    };
    document(&json!({"code":0, "data":example}))
}

fn document(value: &Value) -> Result<Response> {
    Ok(http::Response::new(serde_json::to_vec(value)?).into())
}

pub(crate) fn dav(request: reqwest::Request) -> Result<Response> {
    if !request.headers().contains_key(header::AUTHORIZATION) {
        return Err(Error::Access);
    }
    let response = http::Response::builder();
    match request.method().as_str() {
        "GET" => response
            .status(200)
            .header("etag", "\"revision1\"")
            .body(include_str!("sync-v1.json")),
        "PUT" => {
            let data = request
                .body()
                .and_then(|v| v.as_bytes())
                .ok_or(Error::Response)?;
            crate::sync::Payload::parse(data)?;
            response.status(204).body("")
        }
        "MKCOL" => response.status(405).body(""),
        "PROPFIND" => response.status(207).body(""),
        _ => return Err(Error::Access),
    }
    .map(Into::into)
    .map_err(|_| Error::Response)
}
