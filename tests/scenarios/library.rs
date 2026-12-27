use super::*;
use bilimusic_core::library::Library;
const OLD: &str = "2026-01-02T00:00:01Z";
const NEW: &str = "2026-01-04T01:02:03Z";

fn playlist() -> (Library, String) {
    let mut lib = Library::default();
    lib.apply(
        Command::CreatePlaylist {
            name: "  清晨  ".into(),
            description: "安静".into(),
        },
        OLD,
    )
    .unwrap();
    let id = lib.state.playlists[0].id.clone();
    (lib, id)
}
#[test]
fn library_playlist_create() {
    let (mut lib, id) = playlist();
    assert!(!id.is_empty());
    assert_eq!(lib.state.playlists[0].name, "清晨");
    assert_eq!(lib.state.playlists[0].created_at, OLD);
    assert!(lib
        .apply(
            Command::CreatePlaylist {
                name: "  ".into(),
                description: String::new()
            },
            NEW
        )
        .is_err());
    assert_eq!(lib.state.playlists.len(), 1);
}
#[test]
fn library_playlist_edit() {
    let (mut lib, id) = playlist();
    lib.apply(
        Command::EditPlaylist {
            id: id.clone(),
            name: "夜晚".into(),
            description: "静听".into(),
        },
        NEW,
    )
    .unwrap();
    let p = &lib.state.playlists[0];
    assert_eq!(p.id, id);
    assert_eq!(p.description, "静听");
    assert_eq!(p.created_at, OLD);
    assert_eq!(p.updated_at, NEW);
}
#[test]
fn library_playlist_delete() {
    let (mut lib, id) = playlist();
    let before = lib.payload("before");
    lib.apply(Command::DeletePlaylist { id: id.clone() }, NEW)
        .unwrap();
    assert!(lib.state.playlists.is_empty());
    let after = lib.payload("after");
    assert_eq!(after.playlist_tombstones[0].id, id);
    assert!(before.merge(&after).unwrap().playlists.is_empty());
}
#[test]
fn library_playlist_add() {
    let (mut lib, id) = playlist();
    let mut tracks = songs();
    tracks[1].bvid = tracks[0].bvid.clone();
    tracks.push(tracks[1].clone());
    lib.apply(
        Command::AddTracks {
            id: id.clone(),
            tracks: tracks.clone(),
        },
        NEW,
    )
    .unwrap();
    lib.apply(Command::AddTracks { id, tracks }, NEW).unwrap();
    assert_eq!(lib.state.playlists[0].tracks.len(), 3);
}
#[test]
fn library_playlist_remove() {
    let (mut lib, id) = playlist();
    lib.apply(
        Command::AddTracks {
            id: id.clone(),
            tracks: songs(),
        },
        OLD,
    )
    .unwrap();
    lib.apply(
        Command::RemoveTracks {
            id,
            ids: vec!["track_a".into(), "track_c".into()],
        },
        NEW,
    )
    .unwrap();
    assert_eq!(lib.state.playlists[0].tracks, songs()[1..2]);
    assert_eq!(lib.state.playlists[0].updated_at, NEW);
}
#[test]
fn library_favorite() {
    let mut lib = Library::default();
    let favorite = Command::Favorite {
        track: songs()[0].clone(),
    };
    lib.apply(favorite.clone(), OLD).unwrap();
    let before = lib.payload("device");
    assert!(before.favorites[0].is_liked);
    assert_eq!(before.favorites[0].liked_at.as_deref(), Some(OLD));
    lib.apply(favorite.clone(), NEW).unwrap();
    assert!(lib.state.favorites.is_empty());
    let tomb = lib.payload("second");
    assert_eq!(tomb.favorite_tombstones[0].id, "track_a");
    assert!(tomb.merge(&before).unwrap().favorites.is_empty());
    lib.apply(favorite, "2026-01-05T00:00:00Z").unwrap();
    assert!(lib.payload("third").favorite_tombstones.is_empty());
}
#[test]
fn sync_local_edits_advance_only_their_own_version_when_clocks_go_back() {
    let (mut lib, id) = playlist();
    let before = lib.payload("before");
    let rename = Command::EditPlaylist {
        id: id.clone(),
        name: "A".into(),
        description: String::new(),
    };
    lib.apply(rename, OLD).unwrap();
    let edited = lib.payload("edited");
    assert_eq!(edited.merge(&before).unwrap().playlists[0].name, "A");
    lib.apply(Command::DeletePlaylist { id }, "2025-01-01T00:00:01Z")
        .unwrap();
    assert!(edited
        .merge(&lib.payload("after"))
        .unwrap()
        .playlists
        .is_empty());

    let favorite = Command::Favorite {
        track: songs()[0].clone(),
    };
    lib.apply(favorite.clone(), NEW).unwrap();
    let liked = lib.payload("liked");
    lib.apply(favorite.clone(), OLD).unwrap();
    let deleted = lib.payload("deleted");
    assert!(liked.merge(&deleted).unwrap().favorites.is_empty());
    lib.apply(favorite, OLD).unwrap();
    lib.apply(
        Command::Favorite {
            track: songs()[1].clone(),
        },
        OLD,
    )
    .unwrap();
    let restored = lib.payload("restored").merge(&deleted).unwrap();
    assert_eq!(restored.favorites.len(), 2);
    assert!(restored.favorite_tombstones.is_empty());
    assert_eq!(restored.favorites[1].id, "track_b");
    assert_eq!(restored.favorites[1].liked_at.as_deref(), Some(OLD));
}

#[test]
fn sync_maximum_remote_timestamp_cannot_wrap_or_block_unrelated_edits() {
    let (mut lib, id) = playlist();
    lib.state.playlists[0].updated_at = "9999-12-31T23:59:59.999999Z".into();
    let before = lib.clone();
    assert!(lib.apply(Command::DeletePlaylist { id }, NEW).is_err());
    assert_eq!(lib, before);
    lib.apply(
        Command::Favorite {
            track: songs()[0].clone(),
        },
        OLD,
    )
    .unwrap();
    assert_eq!(lib.state.favorites[0].liked_at.as_deref(), Some(OLD));
    lib.payload("after").validate().unwrap();
}

#[test]
fn library_recent() {
    let mut lib = Library::default();
    for i in 0..76 {
        lib.remember(Track {
            id: i.to_string(),
            ..Default::default()
        });
    }
    lib.remember(Track {
        id: "74".into(),
        ..Default::default()
    });
    assert_eq!(lib.state.recent[0].id, "74");
    assert_eq!(lib.state.recent[1].id, "75");
    assert_eq!(lib.state.recent.len(), 50);
    lib.apply(Command::ClearRecent, NEW).unwrap();
    assert!(lib.state.recent.is_empty());
}
#[test]
fn search_history() {
    let mut lib = Library::default();
    for i in 0..32 {
        lib.search(&i.to_string())
    }
    lib.search("  27 ");
    assert_eq!(lib.state.searches[0], "27");
    assert_eq!(lib.state.searches.len(), 30);
    assert_eq!(
        lib.state
            .searches
            .iter()
            .filter(|s| s.as_str() == "27")
            .count(),
        1
    );
    lib.apply(Command::ClearSearches, NEW).unwrap();
    assert!(lib.state.searches.is_empty());
}
