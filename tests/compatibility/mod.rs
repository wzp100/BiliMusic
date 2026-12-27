use bilimusic_core::{storage::Store, sync::Payload, *};
use serde_json::{json, Value};
use tempfile::tempdir;

const SYNC: &str = include_str!("../fixtures/sync-v1.json");
const APPLE: &str = include_str!("../fixtures/apple.json");
const WEB: &str = include_str!("../fixtures/electron.json");
const PL: &str = include_str!("../fixtures/library.json");

#[test]
fn library_playlist_import() {
    let dir = tempdir().unwrap();
    let db = Store::open(dir.path()).unwrap();
    for input in [WEB, APPLE, PL, SYNC] {
        assert!(db.import(input).unwrap());
        assert!(!db.import(input).unwrap());
    }
    drop(db);
    let db = Store::open(dir.path()).unwrap();
    let lib = db.library().unwrap();
    assert_eq!(lib.state.playlists.len(), 3);
    assert_eq!(lib.state.favorites.len(), 2);
    assert_eq!(lib.playlist_tombs[0].id, "removed");
    assert_eq!(lib.favorite_tombs[0].id, "gone");
    assert_eq!(lib.state.recent[0].id, "a");
    let settings: Settings = db.read("settings").unwrap();
    assert_eq!(settings.download_quality, Quality::Standard);
    assert!(!settings.auto_play);
    let player = db.player().unwrap();
    assert!(player.state.muted);
    assert_eq!(player.state.position_ms, 33250);
    assert_eq!(player.state.volume, 0.65);
    assert_eq!(player.items.len(), 1);
    let payload = lib.payload("new");
    let body = serde_json::to_string(&payload).unwrap();
    assert!(!body.contains("expired.invalid"));
    assert_eq!(Payload::parse(body.as_bytes()).unwrap(), payload);
}

#[test]
fn playback_restore() {
    let dir = tempdir().unwrap();
    let db = Store::open(dir.path()).unwrap();
    db.import(APPLE).unwrap();
    let mut p = db.player().unwrap();
    p.restore(false);
    assert_eq!(p.current().unwrap().id, "b");
    assert_eq!(p.state.position_ms, 50250);
    assert_eq!(p.state.repeat_mode, RepeatMode::One);
    assert!(p.state.shuffled);
    assert_eq!(p.state.phase, Phase::Paused);
    let settings: Settings = db.read("settings").unwrap();
    assert_eq!(settings.play_quality, Quality::Lossless);
    assert_eq!(settings.theme, Theme::Dark);
    assert!(settings.download_dir.is_empty());
    let row = db.downloads().unwrap().remove(0);
    assert_eq!(row.file_name, "audio.m4a");
    let path = download::path(&row, dir.path()).unwrap();
    std::fs::create_dir_all(path.parent().unwrap()).unwrap();
    std::fs::write(&path, [0; 64]).unwrap();
    assert!(download::offline(&row, dir.path())
        .unwrap()
        .starts_with("file:"));
    std::fs::write(path, [0; 20]).unwrap();
    assert_eq!(download::offline(&row, dir.path()), None);
}

#[test]
fn migration_failure_rolls_back_even_partially_written_rows() {
    let dir = tempdir().unwrap();
    let db = Store::open(dir.path()).unwrap();
    db.import(SYNC).unwrap();
    let before = db.library().unwrap();
    let mut value: Value = serde_json::from_str(APPLE).unwrap();
    value["bilimusic_downloads_v1"][0]["fileName"] = json!("../stolen");
    assert!(db.import(&value.to_string()).is_err());
    assert!(db.read::<Option<Settings>>("settings").unwrap().is_none());
    assert!(db.downloads().unwrap().is_empty());
    assert!(db.player().unwrap().items.is_empty());
    assert_eq!(before, db.library().unwrap());
    assert!(db.import(APPLE).unwrap());
    for bad in [
        "null",
        "{",
        "{}",
        "[3]",
        r#"{"type":"playlists","version":55,"playlists":[]}"#,
    ] {
        assert!(db.import(bad).is_err(), "{bad}");
    }
}
#[test]
fn library_playlist_export() {
    let dir = tempdir().unwrap();
    let store = Store::open(dir.path()).unwrap();
    let list = serde_json::from_str::<Value>(PL).unwrap()["playlists"].to_string();
    store.import(&list).unwrap();
    let json = store.library().unwrap().export().unwrap();
    let doc: Value = serde_json::from_str(&json).unwrap();
    assert_eq!(doc["type"], "playlists");
    assert_eq!(doc["version"], 1);
    assert_eq!(doc["app"], "biliMusic");
    assert_eq!(doc["playlists"][0]["tracks"][1]["cid"], "1201");
    assert!(!json.contains("password"));
    let other = tempdir().unwrap();
    let migrated = Store::open(other.path()).unwrap();
    migrated.import(&json).unwrap();
    assert_eq!(migrated.library().unwrap(), store.library().unwrap());
}

#[test]
fn android_v1_missing_playlist_name_does_not_weaken_document_validation() {
    let dir = tempdir().unwrap();
    let db = Store::open(dir.path()).unwrap();
    let list = json!([{"id":"no-name","tracks":[{"id":"BV1legacy"}]}]);
    let mut sync: Value = serde_json::from_str(SYNC).unwrap();
    sync["playlists"] = list.clone();
    let remote = Payload::parse(sync.to_string().as_bytes()).unwrap();
    assert_eq!(remote.playlists[0].name, "未命名歌单");
    assert_eq!(remote.playlists[0].tracks[0].id, "BV1legacy");
    assert!(db.import(&list.to_string()).unwrap());
    assert!(!db.import(&list.to_string()).unwrap());
    let empty = json!([{"id":"empty","name":"空歌单"}]);
    assert!(db.import(&empty.to_string()).unwrap());
    let before = db.library().unwrap();
    assert_eq!(before.state.playlists[0].name, remote.playlists[0].name);
    assert!(before.state.playlists[1].tracks.is_empty());
    sync["playlists"] = empty;
    assert!(Payload::parse(sync.to_string().as_bytes()).is_err());
    for invalid in [
        json!([{"id":"no-name"}]),
        json!([{"id":"no-name","name":null,"tracks":[]}]),
        json!([{"id":"no-name","name":"  ","tracks":[]}]),
    ] {
        sync["playlists"] = invalid.clone();
        assert!(Payload::parse(sync.to_string().as_bytes()).is_err());
        assert!(db.import(&invalid.to_string()).is_err());
    }
    for broken in ["true", "[]", "null", r#"{"type":"sync"}"#] {
        assert!(Payload::parse(broken.as_bytes()).is_err());
    }
    assert_eq!(db.library().unwrap(), before);
}

#[test]
fn sync_legacy_utf8_bom_round_trip() {
    let text = format!("\u{feff}{SYNC}");
    let dav = Payload::parse(text.as_bytes()).unwrap();
    assert_eq!(dav, Payload::parse(SYNC.as_bytes()).unwrap());
    let dir = tempdir().unwrap();
    let db = Store::open(dir.path()).unwrap();
    assert!(db.import(&text).unwrap());
    assert!(!db.import(SYNC).unwrap());
    assert_eq!(db.library().unwrap().state.favorites, dav.favorites);
}

#[test]
fn sync_conflict_merge() {
    let a = Payload::parse(SYNC.as_bytes()).unwrap();
    let mut b = a.clone();
    b.favorites[0].title = "本地修订".into();
    b.playlist_tombstones.push(Tombstone {
        id: "first".into(),
        deleted_at: "2026-01-02T08:00:00+08:00".into(),
    });
    b.favorites.push(Track {
        id: "gone".into(),
        liked_at: Some("2026-01-03T00:00:00.001Z".into()),
        ..Default::default()
    });
    let left = a.merge(&b).unwrap();
    let right = b.merge(&a).unwrap();
    assert_eq!(left.favorites, right.favorites);
    assert!(left.playlists.is_empty());
    assert_eq!(left.playlist_tombstones.len(), 1);
    assert!(left.favorite_tombstones.is_empty());
    assert_eq!(left.favorites.len(), 2);
    assert_eq!(left.merge(&a).unwrap().favorites, left.favorites);
    b.playlist_tombstones[0].deleted_at = "not a timestamp".into();
    assert!(a.merge(&b).is_err());
}

#[test]
fn future_database_version_is_never_downgraded() {
    let dir = tempdir().unwrap();
    let file = dir.path().join("bilimusic.sqlite3");
    let db = rusqlite::Connection::open(&file).unwrap();
    db.pragma_update(None, "user_version", 99).unwrap();
    drop(db);
    assert!(Store::open(dir.path()).is_err());
    let db = rusqlite::Connection::open(file).unwrap();
    assert_eq!(
        db.pragma_query_value(None, "user_version", |r| r.get::<_, i64>(0))
            .unwrap(),
        99
    );
}
mod dav;

#[test]
fn lyric_cache_carries_only_valid_successes_and_respects_manual_choices() {
    let dir = tempdir().unwrap();
    let db = Store::open(dir.path()).unwrap();
    let doc = json!({"bilimusic_lyrics_v2":json!({
        "first|BV1|cid:17":{"status":"ok","result":{
            "sourceId":"bili-subtitle-v2:BV1:17:zh","synced":true,"lines":[{"time":8.01,"text":"副歌"},{"time":1.25,"text":"开场"}]}},
        "wrong|BV1|cid:23":{"status":"ok","result":{
            "sourceId":"bili-subtitle-v2:BV1:17:zh","synced":true,"lines":[{"time":3,"text":"错 P"}]}},
        "miss|BV2|cid:":{"status":"miss","ts":1},
        "old|BV3|cid:":{"status":"ok","result":{"synced":false,"sourceId":"10","lines":[{"time":-1,"text":"静夜"}]}},
        "user|BV4|cid:":{"status":"ok","result":{"synced":false,"sourceId":"44","lines":[{"time":-1,"text":"旧歌词"}]}}
    }).to_string()});
    let original = LyricsState {
        track_id: "user".into(),
        source: Some(LyricsSource::Imported),
        ..Default::default()
    };
    db.save_lyrics(&original, true, 5).unwrap();
    db.import(&doc.to_string()).unwrap();
    let lyrics = db.lyrics("first", 10).unwrap().unwrap();
    assert_eq!(lyrics.lines[0].time_ms, 1250);
    assert_eq!(lyrics.lines[1].time_ms, 8010);
    assert!(lyrics.synced);
    assert_eq!(db.lyrics("user", 10).unwrap().unwrap(), original);
    assert!(!db.lyrics("old", 10).unwrap().unwrap().synced);
    for id in ["wrong", "miss"] {
        assert!(db.lyrics(id, 10).unwrap().is_none());
    }
}

#[test]
fn native_settings_preserve_device_volume_and_protect_migrated_files() {
    use std::{fs, time::Duration};
    for (origin, volume, muted) in [("ios", 1.0, false), ("macos", 0.25, true)] {
        let dir = tempdir().unwrap();
        let target = tempdir().unwrap();
        let path = target.path().join("bm-legacy.m4a");
        fs::write(&path, b"original").unwrap();
        let doc=json!({
            "bilimusic_origin":origin,
            "bilimusic_volume":"0.25",
            "bilimusic_muted":"true",
            "bilimusic_device_id":"original-device",
            "bilimusic_last_sync":"2026-05-09T01:02:03Z",
            "bilimusic_settings":{"downloadDir":target.path(),"autoSync":false},
            "bilimusic_downloads_v1":[{"track":{"id":"a","title":"歌"},"fileName":"bm-legacy.m4a","fileSize":8}]
        }).to_string();
        let core = MusicCore::new(
            dir.path().to_string_lossy().into(),
            String::new(),
            doc.clone(),
        );
        let mut seen = false;
        loop {
            match core.receive_timeout(Duration::from_secs(3)).unwrap() {
                CoreEvent::Failed { error, .. } => panic!("{error:?}"),
                CoreEvent::Playback { state } => {
                    assert_eq!(state.volume, volume);
                    assert_eq!(state.muted, muted);
                    seen = true;
                }
                CoreEvent::Downloads { items } => {
                    assert_eq!(items[0].status == Transfer::Complete, origin == "macos");
                    break;
                }
                _ => {}
            }
        }
        assert!(seen);
        core.dispatch(Command::ClearDownloads);
        core.shutdown();
        assert_eq!(fs::read(&path).unwrap(), b"original");
        let db = Store::open(dir.path()).unwrap();
        assert!(db.downloads().unwrap().is_empty());
        assert_eq!(db.device_id().unwrap(), "original-device");
        assert_eq!(
            db.read::<String>("last_sync").unwrap(),
            "2026-05-09T01:02:03Z"
        );
        let other = tempdir().unwrap();
        let untrusted = Store::open(other.path()).unwrap();
        untrusted.import(&doc).unwrap();
        assert_ne!(untrusted.device_id().unwrap(), "original-device");
        assert!(untrusted
            .read::<Settings>("settings")
            .unwrap()
            .download_dir
            .is_empty());
        assert!(untrusted.downloads().unwrap()[0].directory.is_empty());
    }
}
