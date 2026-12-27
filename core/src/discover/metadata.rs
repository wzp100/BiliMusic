//! Optional music tags from the public video page and the music center.
//! These requests never delay a decoder load or replace the underlying media.
use super::*;

pub fn tag(html: &str) -> Option<(String, String)> {
    static BGM: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r#"\{[^{}]*"tag_type"\s*:\s*"bgm"[^{}]*\}"#).unwrap());
    static TITLE: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"发现《([^》]{1,250})》").unwrap());
    static NODE: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(
            r#"(?is)(?:<div\b[^>]*\bbpx-player-music\b[^>]*>.*?</div>|<meta\b[^>]*keywords[^>]*>)"#,
        )
        .unwrap()
    });
    let title = |s: &str| TITLE.captures(s).map(|c| clean_title(&c[1]));
    for m in BGM.find_iter(html).take(32) {
        if let Ok(v) = serde_json::from_str::<Value>(m.as_str()) {
            let id = text(&v["music_id"]);
            let name = title(&text(&v["tag_name"])).unwrap_or_default();
            if !id.is_empty() || !name.is_empty() {
                return Some((id, name));
            }
        }
    }
    NODE.find_iter(html)
        .find_map(|m| title(m.as_str()).map(|v| (String::new(), v)))
}

pub fn detail(mut track: Track, value: &Value) -> Track {
    let artists: Vec<_> = value["artists_list"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(|v| nonempty(text(&v["name"]).trim().to_owned()))
        .collect();
    let artist = nonempty(artists.join("、")).unwrap_or_else(|| {
        first(
            value,
            &[
                "origin_artist_list",
                "origin_artist",
                "author",
                "name",
                "author_name",
            ],
        )
    });
    if let Some(name) = nonempty(clean_title(&text(&value["music_title"]))) {
        track.title = name;
    }
    if !artist.is_empty() {
        track.artist = artist;
    }
    if let Some(album) = nonempty(text(&value["album"])) {
        track.album_title = Some(album);
    }
    if let Some(cover) = media_url(&first(value, &["mv_cover", "cover"])) {
        track.cover_url = cover;
    }
    track
}

pub fn matched(track: &Track, items: &[Value]) -> Option<Track> {
    let mut matches = items.iter().filter(|v| {
        if let Some(cid) = &track.cid {
            return cid == &text(&v["cid"]);
        }
        if !track.bvid.is_empty() {
            return text(&v["bvid"]) == track.bvid
                || text(&v["related_archive"]["bvid"]) == track.bvid;
        }
        track
            .aid
            .as_ref()
            .is_some_and(|aid| text(&v["aid"]) == *aid)
    });
    let first = matches.next()?;
    if matches.any(|v| v != first) {
        return None;
    }
    Some(detail(track.clone(), first))
}

async fn video_tag(api: &network::Api, track: &Track) -> Option<(String, String)> {
    let bvid = track.playable_bvid();
    let page = match track.known_cid() {
        Some(cid) => {
            // A supplied CID may contradict the URL, or refer to a non-first
            // part without any URL hint. Reuse the cached detail when present.
            let view = api
                .get("/x/web-interface/view", &[("bvid", bvid)])
                .await
                .ok()?;
            if let Some((n, _)) = page_for_cid(&view, cid) {
                n
            } else if text(&view["cid"]) == cid
                || (view["pages"].as_array().is_some_and(|p| p.len() == 1)
                    && matches!(track.requested_page(), Ok(None)))
            {
                1
            } else {
                return None;
            }
        }
        None => track.requested_page().ok()?.unwrap_or(1),
    };
    tag(&api.video_page(bvid, page).await.ok()?)
}

pub async fn lookup(api: &network::Api, mut track: Track) -> Result<Track> {
    if let Some((id, title)) = video_tag(api, &track).await {
        if !title.is_empty() {
            track.title = title;
        }
        if !id.is_empty() {
            if let Ok(v) = api
                .get(
                    "/x/copyright-music-publicity/bgm/detail",
                    &[("music_id", &id), ("relation_from", "bgm_page")],
                )
                .await
            {
                track = detail(track, &v);
            }
        }
        return Ok(track);
    }
    let (hot, new) = tokio::join!(
        api.get(
            "/x/centralization/interface/music/comprehensive/web/rank",
            &[("pn", "1"), ("ps", "60")]
        ),
        api.get("/x/centralization/interface/new/music", &[])
    );
    let items: Vec<_> = [hot, new]
        .iter()
        .flatten()
        .filter_map(|v| v["list"].as_array())
        .flatten()
        .cloned()
        .collect();
    Ok(matched(&track, &items).unwrap_or(track))
}
