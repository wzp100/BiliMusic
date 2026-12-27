use super::OptionData;
use crate::{
    api::*,
    network::{media_url, Api},
    *,
};
use serde_json::Value;

pub async fn options(api: &Api, track: &Track) -> Result<Vec<OptionData>> {
    if track.playable_bvid().is_empty() {
        return Ok(vec![]);
    }
    let track = api.resolve_part(track.clone()).await?;
    let cid = track.cid.as_deref().ok_or(Error::Playback)?;
    let data = api
        .signed(
            "/x/player/wbi/v2",
            &[
                ("bvid", &track.bvid),
                ("cid", cid),
                ("isGaiaAvoided", "false"),
                ("web_location", "1315873"),
            ],
        )
        .await?;
    Ok(subtitles(&data, cid))
}
pub fn subtitles(data: &Value, cid: &str) -> Vec<OptionData> {
    let mut options: Vec<_> = data["subtitle"]["subtitles"]
        .as_array()
        .into_iter()
        .flatten()
        .enumerate()
        .filter_map(|(n, v)| {
            let url = media_url(&text(&v["subtitle_url"]))?;
            let language = text(&v["lan"]);
            let title = nonempty(text(&v["lan_doc"])).unwrap_or_else(|| language.clone());
            Some(OptionData {
                url,
                candidate: Candidate {
                    id: format!("sub:{cid}:{language}:{n}"),
                    language,
                    title,
                    artist: "B 站字幕".into(),
                    album: String::new(),
                    duration: 0.,
                    source: LyricsSource::Subtitle,
                },
            })
        })
        .collect();
    options.sort_by_key(|o| {
        let lang = &o.candidate.language;
        if lang == "zh-CN" || lang == "zh-Hans" {
            0
        } else if lang.starts_with("zh") {
            1
        } else if lang.starts_with("ai-zh") {
            2
        } else {
            3
        }
    });
    options
}
pub fn parse(data: &Value) -> Result<LyricsState> {
    let mut lines: Vec<_> = data["body"]
        .as_array()
        .ok_or(Error::Response)?
        .iter()
        .filter_map(|v| {
            let text = v["content"].as_str()?.trim();
            let time = v["from"].as_f64()?;
            if text.is_empty() || time < 0. {
                return None;
            }
            Some(LyricLine {
                time_ms: (time * 1000.).round() as i64,
                text: text.to_owned(),
            })
        })
        .collect();
    lines.sort_by_key(|l| l.time_ms);
    if lines.is_empty() {
        return Err(Error::Response);
    }
    Ok(LyricsState {
        lines,
        synced: true,
        status: LyricsStatus::Found,
        source: Some(LyricsSource::Subtitle),
        ..Default::default()
    })
}
