use super::OptionData;
use crate::{api::*, network::Api, *};
use serde_json::Value;
const ENDPOINT: &str = "https://www.oiapi.net/api/QQMusicLyric";

pub fn candidates(data: &Value) -> Vec<Candidate> {
    data["data"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(|v| {
            let id = nonempty(first(v, &["id", "mid"]))?;
            let artist = if let Some(list) = v["singer"].as_array() {
                list.iter()
                    .map(|s| {
                        if s.is_object() {
                            text(&s["name"])
                        } else {
                            text(s)
                        }
                    })
                    .collect::<Vec<_>>()
                    .join(" / ")
            } else {
                text(&v["singer"])
            };
            let mut seconds = duration(&v["duration"]);
            if seconds > 86400. {
                seconds /= 1000.;
            }
            Some(Candidate {
                id,
                source: LyricsSource::QqMusic,
                title: nonempty(text(&v["name"]))?,
                artist,
                album: text(&v["album"]),
                duration: seconds,
                language: String::new(),
            })
        })
        .collect()
}

pub async fn search(api: &Api, query: &str) -> Result<Vec<OptionData>> {
    if query.trim().is_empty() {
        return Err(Error::Invalid("请输入歌词关键词"));
    }
    let data = api
        .external_json(
            ENDPOINT,
            &[
                ("keyword", query.trim()),
                ("page", "1"),
                ("limit", "15"),
                ("type", "json"),
            ],
        )
        .await?;
    Ok(candidates(&data)
        .into_iter()
        .map(|candidate| OptionData {
            candidate,
            url: String::new(),
        })
        .collect())
}

pub fn content(data: &Value) -> Result<String> {
    if data["code"] != 1 {
        return Err(Error::Response);
    }
    let body = &data["data"];
    nonempty(first(body, &["content", "conteng", "lyric"]))
        .or_else(|| nonempty(text(body)))
        .or_else(|| {
            data["message"]
                .as_str()
                .filter(|s| s.contains('['))
                .map(str::to_owned)
        })
        .ok_or(Error::Response)
}
pub async fn load(api: &Api, id: &str) -> Result<LyricsState> {
    let data = api
        .external_json(ENDPOINT, &[("id", id), ("format", "lrc"), ("type", "json")])
        .await?;
    let mut state = crate::lyrics::parser::parse(&content(&data)?).map_err(|_| Error::Response)?;
    state.source = Some(LyricsSource::QqMusic);
    Ok(state)
}
