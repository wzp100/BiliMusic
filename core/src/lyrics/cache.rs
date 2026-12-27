//! Legacy web clients used id|bvid|cid:... and seconds, including -1 for
//! unsynced text. Do not migrate misses, malformed or mismatched subtitles.
use crate::*;
use serde_json::Value;

pub(crate) fn legacy(key: &str, entry: &Value) -> Option<LyricsState> {
    if entry["status"] != "ok" {
        return None;
    }
    let (id, rest) = key.split_once('|')?;
    let (bvid, cid) = rest.split_once("|cid:")?;
    if id.is_empty() || id.len() > 512 || cid.contains('|') {
        return None;
    }
    let result = &entry["result"];
    let selected = result["sourceId"].as_str()?;
    let source = if selected.starts_with("bili-subtitle-v2:") {
        if !cid.is_empty() && !selected.starts_with(&format!("bili-subtitle-v2:{bvid}:{cid}:")) {
            return None;
        }
        LyricsSource::Subtitle
    } else if selected.starts_with("bili-subtitle:") {
        return None;
    } else {
        LyricsSource::QqMusic
    };
    let instrumental = result["instrumental"] == true;
    let synced = result["synced"] == true && !instrumental;
    let mut lines = vec![];
    let original = result["lines"].as_array()?;
    if original.len() > 20_000 {
        return None;
    }
    for line in original {
        let text = line["text"].as_str()?.trim();
        if text.is_empty() {
            continue;
        }
        let time = if synced { line["time"].as_f64()? } else { 0.0 };
        if !(0.0..=86400.0).contains(&time) {
            return None;
        }
        lines.push(LyricLine {
            time_ms: (time * 1000.).round() as i64,
            text: text.to_owned(),
        });
    }
    if lines.is_empty() && !instrumental {
        return None;
    }
    if synced {
        lines.sort_by_key(|line| line.time_ms);
    }
    Some(LyricsState {
        track_id: id.to_owned(),
        lines,
        synced,
        source: Some(source),
        selected: Some(selected.to_owned()),
        status: if instrumental {
            LyricsStatus::Instrumental
        } else {
            LyricsStatus::Found
        },
        ..Default::default()
    })
}
