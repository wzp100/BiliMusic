use crate::{api::*, network::media_url, *};
use regex::Regex;
use serde_json::Value;
use std::sync::LazyLock;

pub mod metadata;

pub fn categories() -> Vec<Detail> {
    [
        ("经典", "经典老歌"),
        ("流行", "流行音乐"),
        ("J-pop", "Jpop"),
        ("摇滚", "摇滚"),
        ("说唱", "说唱"),
        ("英文", "英文歌"),
        ("日文", "日文歌"),
        ("二次元", "二次元音乐"),
        ("纯音乐", "纯音乐"),
        ("电音", "电音"),
        ("K-pop", "Kpop"),
        ("古风", "古风音乐"),
        ("民谣", "民谣"),
        ("爵士", "爵士乐"),
    ]
    .into_iter()
    .map(|(title, id)| Detail {
        id: id.to_string(),
        title: title.to_string(),
        ..Default::default()
    })
    .collect()
}

pub fn clean_title(input: &str) -> String {
    static TAGS: LazyLock<Regex> = LazyLock::new(|| Regex::new("<[^>]{1,128}>").unwrap());
    TAGS.replace_all(input, "")
        .trim()
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
}

pub fn image(value: &Value) -> String {
    media_url(&text(value)).unwrap_or_default()
}

fn part_suffix(id: &str) -> Option<(&str, &str)> {
    id.rsplit_once("-p")
        .filter(|(_, n)| !n.is_empty() && n.bytes().all(|b| b.is_ascii_digit()))
}

fn positive_page(value: &str) -> Option<usize> {
    value
        .parse()
        .ok()
        .filter(|n| *n > 0 && value.bytes().all(|b| b.is_ascii_digit()))
}

fn valid_cid(cid: &str) -> bool {
    !cid.trim_start_matches('0').is_empty() && cid.bytes().all(|b| b.is_ascii_digit())
}

impl Track {
    pub(crate) fn known_cid(&self) -> Option<&str> {
        self.cid.as_deref().filter(|cid| valid_cid(cid))
    }

    // Some v1 Android exports have a BV-based id but no separate bvid.
    pub(crate) fn playable_bvid(&self) -> &str {
        if !self.bvid.trim().is_empty() {
            return self.bvid.trim();
        }
        let base = part_suffix(&self.id).map_or(self.id.as_str(), |(base, _)| base);
        if base.starts_with("BV") && base.bytes().all(|b| b.is_ascii_alphanumeric()) {
            base
        } else {
            ""
        }
    }

    // The URL query takes precedence over the legacy id suffix. An invalid
    // explicit page must not accidentally request the default audio stream.
    pub(crate) fn requested_page(&self) -> Result<Option<usize>> {
        let mut invalid = false;
        let url = self.video_url.split('#').next().unwrap_or_default();
        if let Some((_, query)) = url.split_once('?') {
            for (key, value) in url::form_urlencoded::parse(query.as_bytes()) {
                if key == "p" {
                    if let Some(page) = positive_page(&value) {
                        return Ok(Some(page));
                    }
                    invalid = true;
                }
            }
        }
        if let Some((_, suffix)) = part_suffix(&self.id) {
            return positive_page(suffix).map(Some).ok_or(Error::Playback);
        }
        if invalid {
            return Err(Error::Playback);
        }
        Ok(None)
    }
}

fn numbered_pages(view: &Value) -> impl Iterator<Item = (usize, &Value)> {
    view["pages"]
        .as_array()
        .into_iter()
        .flatten()
        .enumerate()
        .map(|(index, row)| (positive_page(&text(&row["page"])).unwrap_or(index + 1), row))
}

fn media_cid(row: &Value) -> Option<String> {
    let cid = text(&row["cid"]);
    valid_cid(&cid).then_some(cid)
}

pub(crate) fn view_cid(track: &Track, view: &Value) -> Option<String> {
    if let Some(page) = track.requested_page().ok()? {
        if let Some((_, row)) = numbered_pages(view).find(|(n, _)| *n == page) {
            return media_cid(row);
        }
        return if page == 1 { media_cid(view) } else { None };
    }
    media_cid(view).or_else(|| {
        numbered_pages(view)
            .next()
            .and_then(|(_, row)| media_cid(row))
    })
}

pub(crate) fn page_for_cid<'a>(view: &'a Value, cid: &str) -> Option<(usize, &'a Value)> {
    numbered_pages(view)
        .find(|(_, row)| text(&row["cid"]).trim_start_matches('0') == cid.trim_start_matches('0'))
}

pub fn track(v: &Value) -> Option<Track> {
    let archive = &v["related_archive"];
    let bvid = nonempty(first(archive, &["bvid"]))
        .or_else(|| nonempty(first(v, &["bvid", "bv_id"])))
        .unwrap_or_else(|| text(&v["history"]["bvid"]));
    let aid = nonempty(first(v, &["aid", "id"])).or_else(|| nonempty(text(&v["history"]["oid"])));
    let cid = nonempty(text(&v["cid"])).or_else(|| nonempty(text(&v["history"]["cid"])));
    if bvid.is_empty() && (aid.is_none() || cid.is_none()) {
        return None;
    }
    let id = if bvid.is_empty() {
        format!("av{}:{}", aid.as_ref()?, cid.as_ref()?)
    } else {
        bvid.clone()
    };
    let title = clean_title(&first(v, &["music_title", "title"]));
    let artist = nonempty(first(v, &["author", "author_name", "name"]))
        .or_else(|| nonempty(text(&v["owner"]["name"])))
        .unwrap_or_else(|| text(&v["upper"]["name"]));
    let cover_url = image(&Value::String(first(v, &["pic", "cover"])));
    let duration = [
        &v["duration"],
        &v["length"],
        &archive["duration"],
        &v["duration_text"],
    ]
    .into_iter()
    .map(duration)
    .find(|d| *d > 0.)
    .unwrap_or_default();
    let play_count = [
        &v["play"],
        &v["stat"]["view"],
        &v["stat"]["play"],
        &v["total_vv"],
        &v["cnt_info"]["play"],
    ]
    .into_iter()
    .map(count)
    .find(|n| *n > 0)
    .unwrap_or_default();
    Some(Track {
        id,
        title,
        artist,
        album_title: nonempty(text(&v["album"])),
        cover_url,
        duration,
        video_url: format!("https://www.bilibili.com/video/{bvid}"),
        bvid,
        aid,
        cid,
        play_count,
        ..Default::default()
    })
}
pub fn parts(view: &Value) -> Vec<Track> {
    let Some(track) = track(view) else {
        return vec![];
    };
    numbered_pages(view)
        .filter_map(|(page, p)| {
            let cid = media_cid(p)?;
            Some(Track {
                id: format!("{}-p{page}", track.bvid),
                cid: Some(cid),
                title: format!("P{page} · {}", text(&p["part"])),
                video_url: format!("{}?p={page}", track.video_url),
                duration: duration(&p["duration"]),
                album_title: Some(track.title.clone()),
                ..track.clone()
            })
        })
        .collect()
}
