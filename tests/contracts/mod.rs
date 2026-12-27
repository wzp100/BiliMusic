//! Recorded wire shapes, intentionally independent of network availability.
//! The same JSON is also used by the debug transport in native UI tests.
use bilimusic_core::{
    api, discover,
    lyrics::providers::{bilibili, qqmusic},
    network::{data, media_url, Api},
    playback::source,
    search::{parse, Cursor, Page},
    *,
};
use serde_json::{json, Value};
use std::sync::LazyLock;

static SAMPLE: LazyLock<Value> =
    LazyLock::new(|| serde_json::from_str(include_str!("../fixtures/service.json")).unwrap());
fn catalog(feed: Feed, example: &str) -> Catalog {
    parse(feed, "", &SAMPLE[example], Cursor::default())
        .unwrap()
        .catalog
}

#[test]
fn discover_ranking() {
    let list = catalog(Feed::Ranking, "ranking");
    let first = &list.tracks[0];
    assert_eq!(
        (
            first.title.as_str(),
            first.artist.as_str(),
            first.play_count
        ),
        ("夜色排行榜", "测试乐队", 999)
    );
    assert_eq!(first.aid.as_deref(), Some("19"));
}
#[test]
fn discover_channel() {
    let mut sample = SAMPLE["channel"].clone();
    let item = sample["archives"][0].clone();
    sample["archives"] = Value::Array(vec![item; 20]);
    let page = parse(Feed::Channel, "", &sample, Cursor::default()).unwrap();
    assert!(page.catalog.has_more);
    assert_eq!(page.catalog.tracks.len(), 1);
    assert_eq!(page.catalog.tracks[0].title, "频道现场");
}
#[test]
fn discover_hot() {
    let page = catalog(Feed::Hot, "hot");
    let song = &page.tracks[0];
    assert_eq!(song.bvid, "BV1Hot000001");
    assert_eq!(song.duration, 154.);
    assert_eq!(song.play_count, 25000);
}
#[test]
fn discover_new() {
    let page = catalog(Feed::NewSongs, "newSongs");
    assert_eq!(page.tracks[0].title, "六月新单曲");
    assert_eq!(page.tracks[0].artist, "月亮");
}
#[test]
fn discover_categories() {
    let categories = catalog(Feed::Category, "noRequest");
    assert_eq!(
        categories
            .details
            .iter()
            .find(|d| d.title == "经典")
            .unwrap()
            .id,
        "经典老歌"
    );
    let results = parse(
        Feed::Category,
        "经典老歌",
        &SAMPLE["videos"],
        Cursor::default(),
    )
    .unwrap();
    assert!(!results.catalog.tracks.is_empty());
}
#[test]
fn podcasts_following() {
    let mut value = SAMPLE["following"].clone();
    value["items"]
        .as_array_mut()
        .unwrap()
        .push(json!({"type":"article"}));
    value["has_more"] = true.into();
    value["offset"] = "offset-A".into();
    let row = parse(Feed::Following, "", &value, Cursor::default()).unwrap();
    assert_eq!(row.catalog.tracks.len(), 1);
    assert_eq!(row.catalog.tracks[0].artist, "小城");
    assert_eq!(row.catalog.tracks[0].duration, 222.);
    assert!(row.catalog.has_more);
    let tail = parse(Feed::Following, "", &value, row.next).unwrap();
    assert!(!tail.catalog.has_more);
}
#[test]
fn search_video() {
    let page = catalog(Feed::Videos, "videos");
    assert_eq!(page.tracks.len(), 1);
    assert_eq!(page.tracks[0].title, "雨声");
    assert_eq!(page.tracks[0].duration, 182.);
    assert_eq!(page.tracks[0].play_count, 14_000);
    assert_eq!(
        discover::clean_title("<em>Live</em>&amp; &quot;rain&quot;"),
        "Live& \"rain\""
    );
}
#[test]
fn search_user() {
    let page = catalog(Feed::Users, "users");
    let user = &page.details[0];
    assert_eq!(user.id, "91");
    assert_eq!(user.title, "样例音乐人");
    assert!(user.subtitle.contains("333"));
}
#[test]
fn search_space() {
    let page = catalog(Feed::Space, "space");
    assert_eq!(page.tracks[0].duration, 192.);
    assert!(!page.has_more);
}
#[test]
fn search_more() {
    fn next(name: &str, query: &str, cursor: Cursor) -> Page {
        parse(Feed::Videos, query, &SAMPLE[name], cursor).unwrap()
    }
    let mut page = next("videos", "雨", Cursor::default());
    assert!(page.catalog.has_more);
    let stale = next("more", "雪", page.next.clone());
    assert!(matches!(page.append(stale), Err(Error::Cancelled)));
    let tail = next("more", "雨", page.next.clone());
    page.append(tail).unwrap();
    let titles: Vec<_> = page
        .catalog
        .tracks
        .iter()
        .map(|t| t.title.as_str())
        .collect();
    assert_eq!(titles, ["雨声", "江边"]);
    assert!(!page.catalog.has_more);
}
#[test]
fn library_history() {
    let result = catalog(Feed::History, "history");
    assert_eq!(result.tracks.len(), 1);
    assert_eq!(result.tracks[0].title, "曾经听过");
    assert_eq!(result.tracks[0].cid.as_deref(), Some("68"));
    assert!(!result.has_more);
}
#[test]
fn library_folders() {
    let page = catalog(Feed::Folders, "folders");
    assert_eq!(page.details[0].id, "71");
    assert_eq!(page.details[0].title, "公开收藏夹");
    assert!(
        parse(Feed::Folders, "", &json!({"count":0}), Cursor::default())
            .unwrap()
            .catalog
            .details
            .is_empty()
    );
}
#[test]
fn library_folder() {
    let result = catalog(Feed::FolderTracks, "folderTracks");
    assert_eq!(result.tracks[0].artist, "民谣社");
    assert_eq!(result.tracks[0].aid.as_deref(), Some("918"));
}
#[test]
fn playback_parts() {
    let page = catalog(Feed::Parts, "parts");
    let [first, second] = &page.tracks[..] else {
        panic!("missing multi-part tracks")
    };
    assert_ne!(first.id, second.id);
    assert_eq!(second.cid.as_deref(), Some("1500"));
    assert!(second.video_url.ends_with("?p=2"));
    assert_eq!(second.title, "P2 · 尾声");
    let mut seed = Track {
        id: second.id.clone(),
        cid: second.cid.clone(),
        ..Default::default()
    };
    source::enrich(&mut seed, &SAMPLE["parts"]);
    assert_eq!(seed.duration, 79.);
    assert_eq!(seed.cid, second.cid);
    assert_eq!(seed.artist, "测试乐队");
}
#[test]
fn legacy_android_parts_prefer_cid_then_url_then_id() {
    let detail = json!({
        "bvid":"BV1Test00000", "aid":9_007_199_254_740_993_u64, "cid":1200,
        "pages":[
            {"page":"2", "cid":9_007_199_254_740_995_u64, "part":"尾声", "duration":79},
            {"page":1, "cid":1200, "part":"开场", "duration":180}
        ]
    });
    let parts = discover::parts(&detail);
    assert_eq!(parts[0].id, "BV1Test00000-p2");
    assert!(parts[0].video_url.ends_with("?p=2"));
    let mut track = Track {
        id: "BV1Test00000-p1".into(),
        video_url: "https://www.bilibili.com/video/BV1Test00000?from=x&p=%32&tag=y#p=1".into(),
        ..Default::default()
    };
    let mut explicit = Track {
        cid: Some("1200".into()),
        ..track.clone()
    };
    source::enrich(&mut explicit, &detail);
    assert_eq!(explicit.cid.as_deref(), Some("1200"));
    assert_eq!((explicit.duration, explicit.title.as_str()), (180., "开场"));
    source::enrich(&mut track, &detail);
    assert_eq!(track.id, "BV1Test00000-p1");
    assert_eq!(track.aid.as_deref(), Some("9007199254740993"));
    assert_eq!(track.cid.as_deref(), Some("9007199254740995"));
    assert_eq!((track.duration, track.title.as_str()), (79., "尾声"));

    // The recorded pages have no page number. A fragment is not a query.
    for (id, query, expected) in [
        ("BV1Test00000-p2", "?from=x#?p=1", Some("1500")),
        ("BV1Test00000-p2", "?p=1", Some("1200")),
        ("BV1Test00000-p2", "?p=7", None),
        ("BV1Test00000-p7", "", None),
        ("BV1Test00000", "?p=0", None),
        ("BV1Test00000", "", Some("1200")),
    ] {
        let mut track = Track {
            id: id.into(),
            video_url: format!("https://www.bilibili.com/video/BV1Test00000{query}"),
            cid: Some("0".into()),
            ..Default::default()
        };
        source::enrich(&mut track, &SAMPLE["parts"]);
        assert_eq!(track.cid.as_deref(), expected, "{id} {query}");
    }
}
#[test]
fn playback_comments() {
    let page = catalog(Feed::Comments, "comments");
    assert_eq!(page.details[0].title, "山上的听众");
    assert_eq!(page.details[0].subtitle, "这首歌很适合春天");
}
#[test]
fn lyrics_subtitle() {
    let choices = bilibili::subtitles(&SAMPLE["player"], "1200");
    assert_eq!(choices.len(), 2);
    assert_eq!(choices[0].candidate.language, "zh-Hans");
    assert!(choices[0].candidate.id.starts_with("sub:1200:"));
    assert!(choices[0].url.starts_with("https://"));
    let state = bilibili::parse(&SAMPLE["zh"]).unwrap();
    assert!(state.synced);
    assert_eq!(state.lines[1].time_ms, 8500);
    assert_eq!(state.source, Some(LyricsSource::Subtitle));
    let fallible =
        json!({"subtitle":{"subtitles":[{"subtitle_url":"https://example.org/lyrics"}]}});
    assert!(bilibili::subtitles(&fallible, "1200").is_empty());
}
#[test]
fn lyrics_search() {
    let choices = qqmusic::candidates(&SAMPLE["qqSearch"]);
    let candidate = &choices[0];
    assert_eq!(candidate.id, "41");
    assert_eq!(candidate.duration, 181.);
    assert_eq!(candidate.artist, "松林");
    assert_eq!(candidate.source, LyricsSource::QqMusic);
    assert_eq!(
        qqmusic::content(&SAMPLE["qqLyric"]).unwrap(),
        "[00:00.00]庭院的雨\n[00:06.45]雨声渐远"
    );
    assert_eq!(
        qqmusic::content(&json!({"code":1,"data":{"content":"original"}})).unwrap(),
        "original"
    );
    assert!(qqmusic::content(&json!({"code":0,"data":"unstable"})).is_err());
}
#[test]
fn settings_quality() {
    let choices = json!({"dash":{
        "audio":[
            {"id":30216,"bandwidth":64000,"baseUrl":"//audio.bilivideo.com/standard"},
            {"id":30280,"bandwidth":188000,"base_url":"https://example.org/wrong","backup_url":["https://audio.bilivideo.com/high"]},
            {"id":30299,"bandwidth":999999,"mimeType":"video/mp4","baseUrl":"//audio.bilivideo.com/skip"}
        ],
        "flac":{"audio":{"id":30251,"mimeType":"audio/flac","baseUrl":"https://audio.bilivideo.com/lossless"}}
    }});
    for (q, suffix) in [
        (Quality::Standard, "standard"),
        (Quality::High, "high"),
        (Quality::Lossless, "lossless"),
    ] {
        let (url, _) = source::stream(&choices, q).unwrap();
        assert_eq!(url, format!("https://audio.bilivideo.com/{suffix}"));
    }
    assert!(source::stream(&Value::Null, Quality::High).is_err());
}
#[test]
fn provider_contract_errors_and_empty_results_differ() {
    assert!(matches!(data(json!({"code":-101})), Err(Error::Session)));
    assert!(matches!(
        data(json!({"code":-352})),
        Err(Error::Verification)
    ));
    assert!(matches!(
        data(json!({"code":-509})),
        Err(Error::RateLimited)
    ));
    assert!(matches!(data(json!({"code":-403})), Err(Error::Access)));
    assert!(matches!(
        data(json!({"code":-999})),
        Err(Error::Remote(-999))
    ));
    assert!(matches!(data(json!({})), Err(Error::Response)));
    assert!(parse(Feed::Ranking, "", &Value::Null, Cursor::default()).is_err());
    assert!(parse(
        Feed::Videos,
        "",
        &json!({"numResults":0,"result":null}),
        Cursor::default()
    )
    .unwrap()
    .catalog
    .tracks
    .is_empty());
}
#[test]
fn signed_request_matches_legacy_renderer() {
    // Captured from d0547c0 src/services/bilibiliApi.ts encodeWbi with a fixed clock and fixture keys.
    let key = "7cd084941338484aae1ad9425b84077cad0457c000474b0fb1d3075b628432e4";
    let query = api::signed_query(
        &[("foo", "114"), ("bar", "514"), ("baz", "1919810")],
        key,
        1702204169,
    )
    .unwrap();
    assert_eq!(
        query,
        "bar=514&baz=1919810&foo=114&wts=1702204169&w_rid=27b10e055dd04d985a41930b085d5df3"
    );
    let query = api::signed_query(&[("keyword", "夜 曲!*'()")], key, 1702204169).unwrap();
    assert_eq!(
        query,
        "keyword=%E5%A4%9C%20%E6%9B%B2&wts=1702204169&w_rid=5a5f959c2b36227214213912080217cd"
    );
    assert!(api::signed_query(&[], "", 1).is_err());
}
#[test]
fn credentials_and_external_media_are_scoped() {
    let live = Api::new("SESSDATA=fake; bili_jct=first; irrelevant=ignore").unwrap();
    let temporary = live.isolated();
    temporary.absorb("bili_jct=second; Path=/; Secure");
    assert_eq!(live.cookie("bili_jct").as_deref(), Some("first"));
    assert_eq!(temporary.cookie("bili_jct").as_deref(), Some("second"));
    assert!(!live.session().contains("irrelevant"));
    temporary.absorb("SESSDATA=; Max-Age=0");
    assert!(temporary.cookie("SESSDATA").is_none());
    for rejected in [
        "file:///tmp/track",
        "http://127.0.0.1",
        "https://evilbilibili.com/track",
        "https://user@www.bilibili.com/content",
        "javascript:alert(1)",
    ] {
        assert!(media_url(rejected).is_none(), "{rejected}");
    }
    assert_eq!(
        media_url("//audio.bilivideo.com/file").as_deref(),
        Some("https://audio.bilivideo.com/file")
    );
}
#[test]
fn auth_refresh() {
    let guest = auth::nav(&json!({"code":-101})).unwrap();
    assert_eq!(guest.phase, LoginPhase::Guest);
    let refreshed = auth::nav(&json!({"code":0,"data":SAMPLE["nav"]})).unwrap();
    assert_eq!(refreshed.phase, LoginPhase::SignedIn);
    assert_eq!(refreshed.mid, "91");
    assert!(auth::nav(&json!({"code":0,"data":{"isLogin":true}})).is_err());
}
#[test]
fn auth_qr() {
    let rows = auth::qr("https://example.invalid/qr/local").unwrap();
    assert!(rows.len() >= 21);
    assert!(rows
        .iter()
        .all(|r| r.len() == rows.len() && r.chars().all(|c| matches!(c, '0' | '1'))));
    assert_eq!(auth::poll_phase(86101).unwrap(), LoginPhase::Waiting);
    assert_eq!(auth::poll_phase(86090).unwrap(), LoginPhase::Scanned);
    assert_eq!(auth::poll_phase(86038).unwrap(), LoginPhase::Expired);
    assert_eq!(auth::poll_phase(0).unwrap(), LoginPhase::SignedIn);
    assert!(auth::poll_phase(1).is_err());
}

#[test]
fn playback_metadata() {
    use discover::metadata::*;
    let html = r#"<script>{"tag_type":"bgm","music_id":"17","tag_name":"发现《大海》"}</script>"#;
    let (id, name) = tag(html).unwrap();
    assert_eq!((id.as_str(), name.as_str()), ("17", "大海"));
    assert_eq!(
        tag(r#"<meta content="发现《鸟》" name="keywords">"#)
            .unwrap()
            .1,
        "鸟"
    );
    assert!(tag("发现《普通评论》").is_none());
    let mut item = catalog(Feed::Hot, "hot").tracks[0].clone();
    let body = json!({"artists_list":[{"name":"甲"},{"name":"乙"}],"music_title":"晨","album":"风","mv_cover":"//i0.hdslb.com/cover.jpg","cid":"789"});
    let t = detail(item.clone(), &body);
    assert_eq!(t.id, item.id);
    assert_eq!(t.artist, "甲、乙");
    assert_eq!(t.cover_url, "https://i0.hdslb.com/cover.jpg");
    assert_eq!(t.album_title.unwrap(), "风");
    item.cid = Some("789".into());
    assert_eq!(
        matched(&item, std::slice::from_ref(&body)).unwrap().title,
        "晨"
    );
    assert!(matched(&item, &[body, json!({"cid":789,"music_title":"别的歌"})]).is_none());
}
