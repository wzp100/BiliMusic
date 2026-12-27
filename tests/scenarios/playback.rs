use super::*;
use bilimusic_core::playback::{Effect, Player};
use std::collections::HashSet;

fn start() -> Player {
    let mut p = Player::default();
    p.apply(Command::PlayAll {
        tracks: songs(),
        index: 0,
    })
    .unwrap();
    signal(&mut p, AudioSignal::Ready, 0);
    signal(&mut p, AudioSignal::Playing, 0);
    p
}
fn signal(p: &mut Player, signal: AudioSignal, value: i64) -> Vec<Effect> {
    p.apply(Command::Feedback {
        instance: p.state.instance,
        signal,
        value,
    })
    .unwrap()
}
fn instruction(effects: &[Effect], op: AudioOp) -> &AudioAction {
    effects
        .iter()
        .find_map(|e| match e {
            Effect::Emit(CoreEvent::Audio { action }) if action.op == op => Some(action),
            _ => None,
        })
        .unwrap_or_else(|| panic!("missing instruction {op:?}"))
}
fn current(p: &Player) -> &str {
    &p.current().unwrap().id
}

#[test]
fn playback_play() {
    let mut p = Player::default();
    let track = songs()[0].clone();
    let effects = p
        .apply(Command::Play {
            track: track.clone(),
        })
        .unwrap();
    assert!(matches!(
        effects.last(),
        Some(Effect::Resolve {
            instance: 1,
            refresh: false,
            ..
        })
    ));
    assert_eq!(p.state.phase, Phase::Loading);
    let url = "https://fixture.bilivideo.com/file".to_owned();
    let load = p.resolved(1, track.clone(), url.clone(), "audio/mp4".into());
    assert_eq!(instruction(&load, AudioOp::Load).source, url);
    assert_eq!(
        instruction(&signal(&mut p, AudioSignal::Ready, 0), AudioOp::Play).instance,
        1
    );
    let played = signal(&mut p, AudioSignal::Playing, 0);
    assert!(played.contains(&Effect::Started(track)));
    assert_eq!(p.state.phase, Phase::Playing);
    assert!(signal(&mut p, AudioSignal::Playing, 0).is_empty());
}

#[test]
fn legacy_android_album_expansion_before_audio_uses_requested_page() {
    let data: Value = serde_json::from_str(include_str!("../fixtures/service.json")).unwrap();
    let mut player = Player::default();
    for page in [2, 7] {
        let track = Track {
            id: "BV1Test00000".into(),
            bvid: "BV1Test00000".into(),
            video_url: format!("https://www.bilibili.com/video/BV1Test00000?p={page}"),
            ..Default::default()
        };
        player.apply(Command::Play { track }).unwrap();
        let instance = player.state.instance;
        let current = player.state.current.clone().unwrap();
        let effects = player.album(instance, discover::parts(&data["parts"]));
        if page == 7 {
            assert!(effects.is_empty());
            assert_eq!(player.state.current.as_ref(), Some(&current));
            continue;
        }
        let expanded = player.state.current.as_ref().unwrap();
        assert_eq!(expanded.track.id, "BV1Test00000-p2");
        assert_eq!(expanded.track.cid.as_deref(), Some("1500"));
        assert_eq!(player.state.duration_ms, 79_000);
        assert_eq!(
            (player.state.instance, expanded.key),
            (instance, current.key)
        );
    }
}

#[cfg(all(debug_assertions, feature = "test-transport"))]
#[test]
fn legacy_android_multipart_audio_and_subtitles_share_the_resolved_part() {
    use std::time::{Duration, Instant};
    let root = tempfile::tempdir().unwrap();
    std::fs::write(root.path().join("offline.test"), "offline-v1").unwrap();
    let id = "BV1Test00000-p2";
    let tracks = {
        let store = storage::Store::open(root.path()).unwrap();
        let export = json!([{"id":"old","name":"旧歌单","tracks":[{
            "id":id, "bvid":"", "cid":null, "title":"尾声",
            "videoUrl":"https://www.bilibili.com/video/BV1Test00000?p=2"
        }]}]);
        store.import(&export.to_string()).unwrap();
        // A previous version may have cached subtitles from the first part.
        let stale = LyricsState {
            track_id: id.into(),
            source: Some(LyricsSource::Subtitle),
            status: LyricsStatus::Found,
            selected: Some("sub:1200:zh-Hans:1".into()),
            ..Default::default()
        };
        store
            .save_lyrics(&stale, false, chrono::Utc::now().timestamp())
            .unwrap();
        store.library().unwrap().state.playlists[0].tracks.clone()
    };
    let app = MusicCore::new(
        root.path().to_string_lossy().into(),
        String::new(),
        String::new(),
    );
    assert!(app.dispatch(Command::PlayAll { tracks, index: 0 }) > 0);
    let (mut loaded, mut found) = (false, false);
    let mut current = None;
    let deadline = Instant::now() + Duration::from_secs(5);
    while !loaded || !found {
        match app
            .receive_timeout(deadline.saturating_duration_since(Instant::now()))
            .unwrap()
        {
            CoreEvent::Playback { state } => current = state.current,
            CoreEvent::Audio { action } if action.op == AudioOp::Load => {
                let track = &current.as_ref().unwrap().track;
                assert_eq!(track.id, id);
                assert_eq!(track.bvid, "BV1Test00000");
                assert_eq!(track.cid.as_deref(), Some("1500"));
                assert_eq!(track.duration, 79.);
                loaded = true;
            }
            CoreEvent::Lyrics { state } if state.status == LyricsStatus::Found => {
                assert_eq!(state.track_id, id);
                assert_eq!(state.selected.as_deref(), Some("sub:1500:zh-Hans:1"));
                found = true;
            }
            CoreEvent::Failed { error, .. } => panic!("{error:?}"),
            _ => {}
        }
    }
    app.shutdown();
}

#[test]
fn playback_all() {
    let mut p = start();
    let effects = p
        .apply(Command::PlayAll {
            tracks: songs(),
            index: 2,
        })
        .unwrap();
    assert_eq!(current(&p), "track_c");
    assert_eq!(p.items.len(), 3);
    assert_eq!(instruction(&effects, AudioOp::Stop).instance, 1);
    assert!(p
        .apply(Command::PlayAll {
            tracks: vec![],
            index: -1
        })
        .is_err());
    assert_eq!(current(&p), "track_c");
}
#[test]
fn playback_pause() {
    let mut p = start();
    let effects = p.apply(Command::Pause).unwrap();
    assert_eq!(instruction(&effects, AudioOp::Pause).instance, 1);
    assert!(!p.state.wants_play);
    assert_eq!(p.state.phase, Phase::Paused);
    let stale = signal(&mut p, AudioSignal::Playing, 0);
    instruction(&stale, AudioOp::Pause);
    assert_eq!(p.state.phase, Phase::Paused);
    p.apply(Command::Next).unwrap();
    p.apply(Command::Pause).unwrap();
    signal(&mut p, AudioSignal::Ready, 0);
    assert_eq!(p.state.phase, Phase::Paused);
}
#[test]
fn route_loss_during_loading_and_buffering_blocks_late_play_and_end() {
    for phase in [Phase::Loading, Phase::Buffering] {
        let mut p = start();
        if phase == Phase::Loading {
            p.apply(Command::Next).unwrap();
        } else {
            signal(&mut p, AudioSignal::Buffering, 0);
        }
        assert_eq!(p.state.phase, phase);
        let original = p.state.current.clone();
        let id = p.state.instance;
        let pause = signal(&mut p, AudioSignal::Interrupted, 0);
        assert_eq!(instruction(&pause, AudioOp::Pause).instance, id);
        assert!(!p.state.wants_play);
        let ready = signal(&mut p, AudioSignal::Ready, 0);
        assert!(!ready.iter().any(
            |e| matches!(e, Effect::Emit(CoreEvent::Audio { action }) if action.op == AudioOp::Play)
        ));
        assert_eq!(p.state.phase, Phase::Paused);
        let delayed = signal(&mut p, AudioSignal::Playing, 0);
        assert_eq!(instruction(&delayed, AudioOp::Pause).instance, id);
        assert!(signal(&mut p, AudioSignal::Ended, 0).is_empty());
        assert_eq!(p.state.current, original);
        assert!(!p.state.wants_play);
        let resume = p.apply(Command::Resume).unwrap();
        assert_eq!(instruction(&resume, AudioOp::Play).instance, id);
    }
}

#[test]
fn playback_resume() {
    let mut p = start();
    signal(&mut p, AudioSignal::Interrupted, 0);
    assert_eq!(p.state.phase, Phase::Paused);
    let resume = signal(&mut p, AudioSignal::ResumeAllowed, 0);
    instruction(&resume, AudioOp::Play);
    signal(&mut p, AudioSignal::Playing, 0);
    signal(&mut p, AudioSignal::Interrupted, 0);
    p.apply(Command::Pause).unwrap();
    assert!(signal(&mut p, AudioSignal::ResumeAllowed, 0).is_empty());
    let resume = p.apply(Command::Resume).unwrap();
    instruction(&resume, AudioOp::Play);
    assert!(p.state.wants_play);
}
#[test]
fn playback_next() {
    let mut p = start();
    let previous = p.state.instance;
    let step = p.apply(Command::Next).unwrap();
    assert_eq!(instruction(&step, AudioOp::Stop).instance, previous);
    assert!(p.state.instance > previous);
    assert_eq!(current(&p), "track_b");
    assert_eq!(p.state.position_ms, 0);
    p.apply(Command::Next).unwrap();
    assert_eq!(current(&p), "track_c");
}
#[test]
fn playback_previous() {
    let mut p = start();
    p.apply(Command::Previous).unwrap();
    assert_eq!(current(&p), "track_c");
    p.apply(Command::Previous).unwrap();
    assert_eq!(current(&p), "track_b");
}
#[test]
fn playback_seek() {
    let mut p = start();
    signal(&mut p, AudioSignal::Duration, 24567);
    let moved = p
        .apply(Command::Seek {
            position_ms: i64::MAX,
        })
        .unwrap();
    assert_eq!(instruction(&moved, AudioOp::Seek).position_ms, 24567);
    p.apply(Command::Seek { position_ms: -13 }).unwrap();
    assert_eq!(p.state.position_ms, 0);
    let sample = signal(&mut p, AudioSignal::Position, 250);
    assert!(matches!(
        sample.as_slice(),
        [Effect::Emit(CoreEvent::Position {
            position_ms: 250,
            ..
        })]
    ));
    assert!(signal(&mut p, AudioSignal::Position, 250).is_empty());
}
#[test]
fn playback_shuffle() {
    let mut p = start();
    p.apply(Command::ToggleShuffle).unwrap();
    assert!(p.state.shuffled);
    let mut keys = HashSet::new();
    for _ in 0..p.items.len() {
        keys.insert(p.state.current.clone().unwrap().key);
        p.apply(Command::Next).unwrap();
    }
    assert_eq!(keys.len(), 3);
    assert_eq!(current(&p), "track_a");
    p.apply(Command::ToggleShuffle).unwrap();
    p.apply(Command::Next).unwrap();
    assert_eq!(current(&p), "track_b");
}
#[test]
fn playback_repeat() {
    let mut p = start();
    p.apply(Command::Previous).unwrap();
    signal(&mut p, AudioSignal::Ready, 0);
    signal(&mut p, AudioSignal::Ended, 0);
    assert_eq!(p.state.phase, Phase::Ended);
    assert!(!p.state.wants_play);
    p.apply(Command::Resume).unwrap();
    p.apply(Command::CycleRepeat).unwrap();
    assert_eq!(p.state.repeat_mode, RepeatMode::All);
    signal(&mut p, AudioSignal::Ready, 0);
    signal(&mut p, AudioSignal::Ended, 0);
    assert_eq!(current(&p), "track_a");
    p.apply(Command::CycleRepeat).unwrap();
    assert_eq!(p.state.repeat_mode, RepeatMode::One);
    let previous = p.state.instance;
    signal(&mut p, AudioSignal::Ready, 0);
    signal(&mut p, AudioSignal::Ended, 0);
    assert_eq!(current(&p), "track_a");
    assert_ne!(previous, p.state.instance);
    p.apply(Command::Next).unwrap();
    assert_eq!(current(&p), "track_b");
    p.apply(Command::CycleRepeat).unwrap();
    assert_eq!(p.state.repeat_mode, RepeatMode::None);
}
#[test]
fn playback_volume() {
    let mut p = start();
    let effects = p.apply(Command::SetVolume { volume: 0.4 }).unwrap();
    assert_eq!(instruction(&effects, AudioOp::Volume).volume, 0.4);
    p.apply(Command::SetVolume { volume: 3. }).unwrap();
    assert_eq!(p.state.volume, 1.);
    assert!(p.apply(Command::SetVolume { volume: f64::NAN }).is_err());
}
#[test]
fn playback_mute() {
    let mut p = start();
    let volume = p.state.volume;
    let effects = p.apply(Command::ToggleMute).unwrap();
    assert_eq!(instruction(&effects, AudioOp::Volume).volume, 0.);
    assert_eq!(p.state.volume, volume);
    let effects = p.apply(Command::ToggleMute).unwrap();
    assert_eq!(instruction(&effects, AudioOp::Volume).volume, volume);
}
#[test]
fn playback_queue_add() {
    let mut p = start();
    let current_key = p.state.current.as_ref().unwrap().key;
    p.apply(Command::Enqueue {
        track: songs()[0].clone(),
    })
    .unwrap();
    assert_eq!(p.items.len(), 4);
    assert_ne!(current_key, p.items[3].key);
    assert_eq!(p.items[0].track, p.items[3].track);
}
#[test]
fn playback_queue_next() {
    let mut p = start();
    p.apply(Command::ToggleShuffle).unwrap();
    p.apply(Command::PlayNext {
        track: songs()[2].clone(),
    })
    .unwrap();
    let key = p.items[1].key;
    p.apply(Command::Next).unwrap();
    assert_eq!(p.state.current.unwrap().key, key);
}
#[test]
fn playback_queue_select() {
    let mut p = start();
    assert!(p.apply(Command::SelectItem { key: -1 }).is_err());
    p.apply(Command::SelectItem {
        key: p.items[2].key,
    })
    .unwrap();
    assert_eq!(current(&p), "track_c");
}
#[test]
fn playback_queue_move() {
    let mut p = start();
    let key = p.items[2].key;
    p.apply(Command::MoveItem { key, to: 1 }).unwrap();
    assert_eq!(current(&p), "track_a");
    p.apply(Command::Next).unwrap();
    assert_eq!(current(&p), "track_c");
    assert!(p.apply(Command::MoveItem { key, to: 4 }).is_err());
}
#[test]
fn playback_queue_remove() {
    let mut p = start();
    p.apply(Command::Pause).unwrap();
    p.apply(Command::RemoveItems {
        keys: vec![p.items[0].key, p.items[1].key],
    })
    .unwrap();
    assert_eq!(current(&p), "track_c");
    assert!(!p.state.wants_play);
    p.apply(Command::RemoveItems {
        keys: vec![p.items[0].key],
    })
    .unwrap();
    assert!(p.current().is_none());
    assert_eq!(p.state.phase, Phase::Idle);
}
#[test]
fn playback_queue_clear() {
    let mut p = start();
    let id = p.state.instance;
    let effects = p.apply(Command::ClearQueue).unwrap();
    assert_eq!(instruction(&effects, AudioOp::Stop).instance, id);
    assert!(p.items.is_empty() && p.state.current.is_none());
    assert!(p
        .apply(Command::Feedback {
            instance: id,
            signal: AudioSignal::Ended,
            value: 0
        })
        .unwrap()
        .is_empty());
    assert!(p.apply(Command::Next).unwrap().is_empty());
}
#[test]
fn retry_has_its_own_identity_and_bounded_budget() {
    let mut p = start();
    p.apply(Command::Seek { position_ms: 4800 }).unwrap();
    for _ in 0..2 {
        let stale = p.state.instance;
        let effects = signal(&mut p, AudioSignal::Failed, 0);
        assert!(effects
            .iter()
            .any(|e| matches!(e, Effect::Resolve { refresh: true, .. })));
        assert!(stale < p.state.instance);
        assert!(p.fault(stale).is_empty());
        assert_eq!(p.state.position_ms, 4800);
    }
    let exhausted = signal(&mut p, AudioSignal::Failed, 0);
    assert!(exhausted.contains(&Effect::Exhausted));
    assert_eq!(p.state.phase, Phase::Failed);
    assert!(!p.state.wants_play);
    assert!(signal(&mut p, AudioSignal::Ready, 0).is_empty());
}
#[test]
fn no_retired_callback_changes_current_track() {
    let mut p = start();
    let old = p.state.instance;
    p.apply(Command::Next).unwrap();
    let value = p.state.clone();
    for signal in [
        AudioSignal::Ready,
        AudioSignal::Playing,
        AudioSignal::Paused,
        AudioSignal::Buffering,
        AudioSignal::Position,
        AudioSignal::Duration,
        AudioSignal::Ended,
        AudioSignal::Failed,
        AudioSignal::Interrupted,
        AudioSignal::ResumeAllowed,
    ] {
        assert!(p
            .apply(Command::Feedback {
                instance: old,
                signal,
                value: 777
            })
            .unwrap()
            .is_empty());
        assert_eq!(p.state, value);
    }
    assert!(p
        .resolved(
            old,
            songs()[0].clone(),
            "expired".into(),
            "audio/mp4".into()
        )
        .is_empty());
    assert_eq!(current(&p), "track_b");
}

#[test]
fn shuffled_checkpoint_preserves_upcoming_order_after_crash() {
    let root = tempfile::tempdir().unwrap();
    let mut p = start();
    p.apply(Command::ToggleShuffle).unwrap();
    {
        let db = storage::Store::open(root.path()).unwrap();
        db.save_player(&p).unwrap();
        p.apply(Command::Next).unwrap();
        p.apply(Command::Seek { position_ms: 3000 }).unwrap();
        db.save_transport(&p.state).unwrap();
        db.save("checkpoint", &(p.state.instance, 5600)).unwrap();
    }
    let db = storage::Store::open(root.path()).unwrap();
    let mut restored = db.player().unwrap();
    restored.restore(false);
    assert_eq!(restored.state.position_ms, 5600);
    for _ in 0..8 {
        assert_eq!(p.state.current, restored.state.current);
        p.apply(Command::Next).unwrap();
        restored.apply(Command::Next).unwrap();
    }
    restored.apply(Command::ClearQueue).unwrap();
    db.save_player(&restored).unwrap();
    assert!(db.player().unwrap().state.current.is_none());
}
#[test]
fn late_pause_does_not_override_resume_or_duplicate_focus_interruptions() {
    let mut p = start();
    p.apply(Command::Pause).unwrap();
    p.apply(Command::Resume).unwrap();
    assert!(signal(&mut p, AudioSignal::Paused, 0).is_empty());
    assert!(p.state.wants_play);
    signal(&mut p, AudioSignal::Playing, 0);
    signal(&mut p, AudioSignal::Interrupted, 0);
    signal(&mut p, AudioSignal::Interrupted, 0);
    instruction(
        &signal(&mut p, AudioSignal::ResumeAllowed, 0),
        AudioOp::Play,
    );
    assert!(signal(&mut p, AudioSignal::ResumeAllowed, 0).is_empty());
}

#[test]
fn queue_remove_selected() {
    let mut p = start();
    let (a, b) = (p.items[0].key, p.items[1].key);
    p.apply(Command::RemoveItems { keys: vec![a, b] }).unwrap();
    assert_eq!(current(&p), "track_c");
    assert_eq!(p.items.len(), 1);
    assert_eq!(p.state.instance, 2);
}
#[test]
fn play_now_moves_to_front_and_stale_metadata_is_inert() {
    let mut p = start();
    let previous = p.state.instance;
    let key = p.items[2].key;
    let track = p.items[2].track.clone();
    p.apply(Command::Play { track }).unwrap();
    assert_eq!(p.items[0].key, key);
    assert_eq!(p.items.len(), 3);
    assert!(p.metadata(previous, songs()[0].clone()).is_empty());
    assert!(p.album(previous, songs()).is_empty());
    assert_eq!(current(&p), "track_c");
}
