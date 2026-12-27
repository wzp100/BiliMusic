use crate::{
    api::{count, duration, first, nonempty, text},
    network::{media_url, Api},
    *,
};
use serde_json::Value;
use std::time::Instant;

pub struct Source {
    pub track: Track,
    pub url: String,
    pub mime: String,
    pub timing: ResolutionTiming,
}

fn micros(start: Instant) -> i64 {
    start.elapsed().as_micros().try_into().unwrap_or(i64::MAX)
}

pub fn stream(data: &Value, quality: Quality) -> Result<(String, String)> {
    let dash = &data["dash"];
    let mut streams: Vec<&Value> = dash["audio"].as_array().into_iter().flatten().collect();
    if quality == Quality::Lossless {
        if let Some(item) = dash.pointer("/flac/audio").filter(|v| v.is_object()) {
            streams.push(item);
        }
    }
    streams.retain(|s| {
        let mime = first(s, &["mimeType", "mime_type"]);
        (mime.is_empty() || mime.starts_with("audio/"))
            && (quality == Quality::Lossless || count(&s["id"]) != 30251)
    });
    streams.sort_by_key(|s| {
        (
            count(&s["id"]) == 30251,
            count(&s["bandwidth"]),
            count(&s["id"]),
        )
    });
    if quality != Quality::Standard {
        streams.reverse();
    }
    for s in streams {
        let alternatives = s["backupUrl"]
            .as_array()
            .or_else(|| s["backup_url"].as_array());
        for url in std::iter::once(first(s, &["baseUrl", "base_url"]))
            .chain(alternatives.into_iter().flatten().map(text))
        {
            if let Some(url) = media_url(&url) {
                return Ok((
                    url,
                    nonempty(first(s, &["mimeType", "mime_type"]))
                        .unwrap_or_else(|| "audio/mp4".into()),
                ));
            }
        }
    }
    Err(Error::Playback)
}

pub fn enrich(track: &mut Track, view: &Value) {
    if track.aid.is_none() {
        track.aid = nonempty(text(&view["aid"]));
    }
    if track.known_cid().is_none() {
        track.cid = discover::view_cid(track, view);
    }
    let page = track
        .cid
        .as_deref()
        .and_then(|cid| discover::page_for_cid(view, cid))
        .map(|(_, row)| row);
    if track.title.is_empty() {
        track.title = page
            .filter(|_| view["pages"].as_array().is_some_and(|p| p.len() > 1))
            .and_then(|row| nonempty(text(&row["part"])))
            .unwrap_or_else(|| text(&view["title"]));
    }
    if track.artist.is_empty() {
        track.artist = text(&view["owner"]["name"]);
    }
    if track.cover_url.is_empty() {
        track.cover_url = media_url(&text(&view["pic"])).unwrap_or_default();
    }
    if let Some(page) = page {
        if duration(&page["duration"]) > 0. {
            track.duration = duration(&page["duration"]);
        }
    } else if track.cid.is_some() && track.duration <= 0. {
        track.duration = duration(&view["duration"]);
    }
}

impl Api {
    // Source and subtitle jobs can run concurrently. Both use the same cached
    // video detail and part selection, without changing the stored library id.
    pub(crate) async fn resolve_part(&self, mut track: Track) -> Result<Track> {
        if track.bvid.trim().is_empty() {
            track.bvid = track.playable_bvid().to_owned();
        }
        if track.known_cid().is_none() {
            if track.bvid.is_empty() {
                return Err(Error::Playback);
            }
            let detail = self
                .get("/x/web-interface/view", &[("bvid", &track.bvid)])
                .await?;
            enrich(&mut track, &detail);
        }
        Ok(track)
    }

    pub async fn resolve(&self, track: Track, quality: Quality) -> Result<Source> {
        let detail = track.known_cid().is_none().then(Instant::now);
        let track = self.resolve_part(track).await?;
        let detail_us = detail.map(micros);
        let cid = track.cid.as_deref().ok_or(Error::Playback)?;
        let flags = if quality == Quality::Lossless {
            "4048"
        } else {
            "16"
        };
        let play = |key: &'static str, value: String| {
            let cid = cid.to_owned();
            async move {
                self.get(
                    "/x/player/playurl",
                    &[
                        (key, &value),
                        ("cid", &cid),
                        ("qn", "0"),
                        ("fnver", "0"),
                        ("fnval", flags),
                        ("fourk", "1"),
                    ],
                )
                .await
            }
        };
        let request = Instant::now();
        let data = if track.bvid.is_empty() {
            Err(Error::Remote(-404))
        } else {
            play("bvid", track.bvid.clone()).await
        };
        let data = match data {
            Err(Error::Remote(-404)) if track.aid.is_some() => {
                play("avid", track.aid.clone().unwrap()).await?
            }
            r => r?,
        };
        let play_url_us = micros(request);
        let selection = Instant::now();
        let (url, mime) = stream(&data, quality)?;
        #[cfg(all(debug_assertions, feature = "test-transport"))]
        let online = self.fixture_root.is_none();
        #[cfg(not(all(debug_assertions, feature = "test-transport")))]
        let online = true;
        let timing = ResolutionTiming {
            online,
            detail_us,
            play_url_us,
            selection_us: micros(selection),
        };
        Ok(Source {
            track,
            url,
            mime,
            timing,
        })
    }
}
