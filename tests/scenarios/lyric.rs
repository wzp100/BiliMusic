use super::*;
use bilimusic_core::lyrics::{matching, normalize, parser, timeline};
#[test]
fn lyrics_display() {
    let state = parser::parse(concat!(
        "\u{feff}[ti:曲]\r\n[offset:+200]\n",
        "[01:02.01][00:02.345]星空\n[00:01.2]晚风\n[00:02.345]星空\n",
    ))
    .unwrap();
    assert!(state.synced);
    assert_eq!(state.status, LyricsStatus::Found);
    assert_eq!(
        state.lines.iter().map(|l| l.time_ms).collect::<Vec<_>>(),
        [1000, 2145, 61810]
    );
    assert_eq!(timeline::index(&state, 999), None);
    assert_eq!(timeline::index(&state, 1000), Some(0));
    assert_eq!(timeline::index(&state, 2145), Some(1));
    assert_eq!(timeline::next_boundary(&state, 2144), Some(2145));
    assert_eq!(timeline::next_boundary(&state, 61810), None);
}
#[test]
fn lyrics_seek() {
    let mut state = parser::parse("[00:00.4]一行\n[00:01.50]二行").unwrap();
    state.offset_ms = 500;
    assert_eq!(timeline::seek(&state, 0), Some(0));
    assert_eq!(timeline::seek(&state, 1), Some(1000));
    assert_eq!(timeline::index(&state, 1000), Some(1));
    assert_eq!(timeline::seek(&state, -1), None);
    assert_eq!(timeline::seek(&state, 2), None);
    state.offset_ms = -250;
    assert_eq!(timeline::seek(&state, 1), Some(1750));
}
#[test]
fn text_only_instrumental_and_missing_are_distinct() {
    let plain = parser::parse("Verse 1\n无时间轴\nひかり").unwrap();
    assert!(!plain.synced);
    assert_eq!(plain.lines.len(), 3);
    assert_eq!(timeline::index(&plain, 10000), None);
    assert_eq!(timeline::seek(&plain, 0), None);
    assert_eq!(
        parser::parse("[ar:某人]\n[00:01]纯音乐，请欣赏")
            .unwrap()
            .status,
        LyricsStatus::Instrumental
    );
    assert_eq!(
        parser::parse("Instrumental").unwrap().status,
        LyricsStatus::Instrumental
    );
    assert_eq!(
        parser::parse("[ti:未知]\n[00:00]").unwrap().status,
        LyricsStatus::Missing
    );
}
#[test]
fn name_artist_and_duration_rank_candidates() {
    assert_eq!(normalize::key("ＬｉＶｅ · 雨"), "live雨");
    let words = normalize::keywords("【4K 现场】松林《雨声》官方 MV");
    assert_eq!(words[0], "雨声");
    assert!(!words.iter().any(|s| s.contains("官方")));
    let song = Track {
        title: "雨声".into(),
        artist: "松林".into(),
        duration: 180.,
        ..Default::default()
    };
    let make = |title: &str, artist: &str, duration: f64| Candidate {
        id: format!("{title}-{duration}"),
        title: title.into(),
        artist: artist.into(),
        duration,
        source: LyricsSource::QqMusic,
        album: String::new(),
        language: String::new(),
    };
    let choices = vec![
        make("雨声", "松林", 400.),
        make("雨声 (伴奏)", "松林", 180.),
        make("雨声", "松林", 179.),
        make("雨声", "其他", 183.),
    ];
    assert_eq!(matching::best(&song, &choices), Some(&choices[2]));
    assert!(matching::best(&song, &choices[0..1]).is_none());
}

#[test]
fn lrc_unicode_and_high_precision_fractions() {
    let plain = parser::parse("[00:01.١٢]ناي\n[00:01.１]春").unwrap();
    assert!(!plain.synced);
    assert_eq!(plain.lines[0].text, "[00:01.١٢]ناي");
    let timed = parser::parse("[01:02.007654]思い出\n[1:03:05]햇살\n[1:04.5]🎵").unwrap();
    assert_eq!(
        timed.lines.iter().map(|l| l.time_ms).collect::<Vec<_>>(),
        [62007, 63050, 64500]
    );
}

#[test]
fn lrc_expansion_is_bounded_before_publication() {
    let repeated = "[00:00]".repeat(300) + &"字".repeat(10_000);
    assert!(matches!(parser::parse(&repeated), Err(Error::Invalid(_))));
    assert!(matches!(
        parser::parse(&"a".repeat(2 * 1024 * 1024 + 1)),
        Err(Error::Invalid(_))
    ));
}
