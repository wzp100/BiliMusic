use crate::*;
use regex::Regex;
use std::sync::LazyLock;

const MAX_INPUT: usize = 2 * 1024 * 1024;
// LRC lets many timestamps refer to one line. Account for the text *and*
// per-line storage before cloning into the shared timeline.
const MAX_TIMELINE: usize = 8 * 1024 * 1024;

fn push(lines: &mut Vec<LyricLine>, budget: &mut usize, text: &str, time_ms: i64) -> Result<()> {
    *budget = budget
        .checked_sub(size_of::<LyricLine>() + text.len())
        .ok_or(Error::Invalid("歌词展开后过大"))?;
    lines.push(LyricLine {
        time_ms,
        text: text.to_owned(),
    });
    Ok(())
}

pub fn parse(input: &str) -> Result<LyricsState> {
    if input.len() > MAX_INPUT {
        return Err(Error::Invalid("歌词文件过大"));
    }
    let mut budget = MAX_TIMELINE;
    static STAMP: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"\[([0-9]{1,4}):([0-5]?[0-9])(?:[.:]([0-9]{1,6}))?\]").unwrap()
    });
    static META: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"(?i)^\[(ti|ar|al|by|offset|kana|tool|length|re|ve):.*?\]").unwrap()
    });
    static OFFSET: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"(?i)\[offset:\s*([+-]?[0-9]+)\]").unwrap());
    let mut timed = vec![];
    let mut plain = vec![];
    let offset = OFFSET
        .captures(input)
        .and_then(|c| c[1].parse::<i64>().ok())
        .unwrap_or(0);
    for line in input
        .trim_start_matches('\u{feff}')
        .lines()
        .map(str::trim)
        .filter(|l| !l.is_empty())
    {
        if META.is_match(line) {
            continue;
        }
        let lyric = STAMP.replace_all(line, "");
        let text = lyric.trim();
        if text.is_empty() {
            continue;
        }
        if text == line {
            push(&mut plain, &mut budget, line, 0)?;
            continue;
        }
        for stamp in STAMP.captures_iter(line) {
            let minutes = stamp[1].parse::<i64>().unwrap_or_default();
            let seconds = stamp[2].parse::<i64>().unwrap_or_default();
            let fraction = stamp.get(3).map_or("", |m| m.as_str());
            let millis = fraction
                .bytes()
                .zip([100, 10, 1])
                .map(|(digit, scale)| i64::from(digit - b'0') * scale)
                .sum::<i64>();
            let t = (minutes * 60 + seconds) * 1000 + millis;
            push(
                &mut timed,
                &mut budget,
                text,
                t.saturating_sub(offset).max(0),
            )?;
        }
    }
    let synced = !timed.is_empty();
    if synced {
        timed.sort_by_key(|l| l.time_ms);
        timed.dedup();
    }
    let lines = if synced { timed } else { plain };
    let instrumental = lines.len() <= 3
        && lines.iter().any(|l| {
            let s = l.text.to_lowercase();
            s.contains("纯音乐")
                || s.contains("此歌曲为没有填词")
                || s.trim_matches(['[', ']', ' ']) == "instrumental"
        });
    let status = if instrumental {
        LyricsStatus::Instrumental
    } else if lines.is_empty() {
        LyricsStatus::Missing
    } else {
        LyricsStatus::Found
    };
    Ok(LyricsState {
        status,
        synced,
        lines,
        ..Default::default()
    })
}
