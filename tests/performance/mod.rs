//! Measures the public in-process boundary, SQLite included, without an audio
//! device or a network. Hardware frame rate, decoder and power need a device.
use bilimusic_core::*;
use serde_json::json;
use std::{
    fs,
    time::{Duration, Instant},
};

const TRACKS: usize = 1000;
const SWITCHES: usize = 2000;
const BOUNDARIES: usize = 40;
const INTERVAL_MS: u64 = 100;

fn p95(mut samples: Vec<f64>) -> f64 {
    samples.sort_by(f64::total_cmp);
    samples[(samples.len() * 95).div_ceil(100) - 1]
}
fn resident_kib() -> Option<u64> {
    let text = fs::read_to_string("/proc/self/status").ok()?;
    text.lines()
        .find_map(|line| line.strip_prefix("VmRSS:"))?
        .split_whitespace()
        .next()?
        .parse()
        .ok()
}
fn observe(core: &MusicCore, until: impl Fn(&CoreEvent) -> bool) -> CoreEvent {
    let end = Instant::now() + Duration::from_secs(30);
    loop {
        let event = core
            .receive_timeout(end.saturating_duration_since(Instant::now()))
            .expect("core stopped responding");
        if let CoreEvent::Failed { error, .. } = &event {
            panic!("unexpected failure: {error:?}");
        }
        if until(&event) {
            return event;
        }
        assert!(Instant::now() < end);
    }
}
fn feedback(core: &MusicCore, instance: i64, signal: AudioSignal, value: i64) {
    assert!(
        core.dispatch(Command::Feedback {
            instance,
            signal,
            value
        }) > 0
    );
}

#[test]
fn actor_latency_timing_and_retention() {
    let dir = tempfile::tempdir().unwrap();
    let downloads = dir.path().join("Downloads");
    fs::create_dir(&downloads).unwrap();
    fs::write(downloads.join("offline.wav"), b"locator only").unwrap();
    let tracks: Vec<_> = (0..TRACKS)
        .map(|n| Track {
            id: format!("local-{n}"),
            title: format!("曲目 {n}"),
            artist: "样例".into(),
            duration: 360.,
            ..Default::default()
        })
        .collect();
    let records: Vec<_> = tracks
        .iter()
        .map(|t| json!({"track":t,"fileName":"offline.wav","audioMimeType":"audio/wav"}))
        .collect();
    let doc = json!({"bilimusic_settings":{"showLyrics":false,"autoPlay":false,"autoSync":false},
                   "bilimusic_downloads_v1":records})
    .to_string();
    let root = dir.path().to_string_lossy().into_owned();
    let cold = Instant::now();
    let core = MusicCore::new(root.clone(), String::new(), doc);
    observe(&core, |e| matches!(e, CoreEvent::Initialized));
    let import_ms = cold.elapsed().as_secs_f64() * 1000.;
    core.dispatch(Command::PlayAll { tracks, index: 0 });
    observe(
        &core,
        |e| matches!(e,CoreEvent::Audio{action} if action.op==AudioOp::Load),
    );
    let mut switches = vec![];
    let mut rss = vec![];
    let mut current = 0;
    for n in 1..=SWITCHES {
        let start = Instant::now();
        core.dispatch(Command::Next);
        let event = observe(&core, |e| {
            assert!(
                !matches!(e, CoreEvent::Queue { .. }),
                "next copied the entire queue"
            );
            matches!(e,CoreEvent::Playback{state} if state.phase==Phase::Loading)
        });
        switches.push(start.elapsed().as_secs_f64() * 1000.);
        let CoreEvent::Playback { state } = event else {
            unreachable!()
        };
        assert!(state.instance > current);
        current = state.instance;
        assert_eq!(
            state.current.unwrap().track.id,
            format!("local-{}", n % TRACKS)
        );
        observe(
            &core,
            |e| matches!(e,CoreEvent::Audio{action} if action.op==AudioOp::Load && action.instance==current && action.source.starts_with("file:")),
        );
        feedback(&core, current, AudioSignal::Ready, 0);
        feedback(&core, current, AudioSignal::Playing, 0);
        observe(
            &core,
            |e| matches!(e,CoreEvent::Playback{state} if state.instance==current && state.phase==Phase::Playing),
        );
        if n >= 500 && n % 100 == 0 {
            rss.extend(resident_kib());
        }
    }

    core.dispatch(Command::Pause);
    observe(
        &core,
        |e| matches!(e,CoreEvent::Playback{state} if state.phase==Phase::Paused),
    );
    let text: String = (0..=BOUNDARIES)
        .map(|i| {
            let millis = i as u64 * INTERVAL_MS;
            format!("[00:{:02}.{:03}]第{i}行\n", millis / 1000, millis % 1000)
        })
        .collect();
    core.dispatch(Command::ImportLyrics { text });
    observe(
        &core,
        |e| matches!(e,CoreEvent::Lyrics{state} if state.lines.len()==BOUNDARIES+1),
    );
    core.dispatch(Command::Resume);
    observe(
        &core,
        |e| matches!(e,CoreEvent::Audio{action} if action.op==AudioOp::Play),
    );
    let start = Instant::now();
    feedback(&core, current, AudioSignal::Playing, 0);
    let mut sample = Duration::from_millis(250);
    let mut errors = vec![];
    let mut samples = 0;
    while errors.len() < BOUNDARIES && start.elapsed() < Duration::from_secs(6) {
        if start.elapsed() >= sample {
            feedback(
                &core,
                current,
                AudioSignal::Position,
                start.elapsed().as_millis() as i64,
            );
            sample += Duration::from_millis(250);
            samples += 1;
        }
        if let Some(event) = core.receive_timeout(sample.saturating_sub(start.elapsed())) {
            match event {
                CoreEvent::Line {
                    instance,
                    index: Some(i),
                } => {
                    assert_eq!(instance, current);
                    assert_eq!(i as usize, errors.len() + 1);
                    errors.push(
                        (start.elapsed().as_secs_f64() * 1000. - f64::from(i) * INTERVAL_MS as f64)
                            .abs(),
                    );
                }
                CoreEvent::Queue { .. } | CoreEvent::Lyrics { .. } => {
                    panic!("unexpected full-state copy during position feedback")
                }
                CoreEvent::Failed { error, .. } => panic!("{error:?}"),
                _ => {}
            }
        }
    }
    assert_eq!(errors.len(), BOUNDARIES);
    core.dispatch(Command::Pause);
    observe(
        &core,
        |e| matches!(e,CoreEvent::Playback{state} if state.phase==Phase::Paused),
    );
    core.dispatch(Command::Background);
    assert!(
        core.receive_timeout(Duration::from_millis(600)).is_none(),
        "paused background emitted an event"
    );
    core.shutdown();
    let restart = Instant::now();
    let restored = MusicCore::new(root, String::new(), String::new());
    observe(&restored, |e| matches!(e, CoreEvent::Initialized));
    let open_ms = restart.elapsed().as_secs_f64() * 1000.;
    restored.shutdown();
    let next = p95(switches);
    let lyrics = p95(errors);
    let growth = rss
        .first()
        .zip(rss.last())
        .map(|(first, last)| last.saturating_sub(*first));
    let passed = next <= 100. && lyrics <= 100. && growth.is_none_or(|kib| kib <= 12 * 1024);
    let metrics = json!({
        "ok":passed,"scope":"host core, public command to event, simulated 250ms audio feedback",
        "target":std::env::consts::OS,"profile":if cfg!(debug_assertions){"debug"}else{"release"},
        "queue_tracks":TRACKS,"switches":SWITCHES,"initial_import_ms":import_ms,
        "reopen_ms":open_ms,"next_p95_ms":next,"lyric_boundaries":BOUNDARIES,
        "audio_samples":samples,"lyric_p95_abs_error_ms":lyrics,"rss_after_warmup_kib":rss,
        "rss_growth_kib":growth,"frame_rate_hz":null,"power_mw":null,"network_startup_ms":null
    });
    println!("{metrics}");
    if let Some(file) = std::env::var_os("BM_PERFORMANCE_OUTPUT") {
        fs::write(file, serde_json::to_vec_pretty(&metrics).unwrap()).unwrap();
    }
    assert!(passed, "P95 or memory budget exceeded");
}
