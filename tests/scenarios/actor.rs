//! Exercise the public event stream, including the real actor, worker lanes,
//! SQLite and request encoding. The offline transport rejects unknown requests.
use super::*;
use std::{
    fs,
    sync::Arc,
    time::{Duration, Instant},
};

struct Rig {
    client: Arc<MusicCore>,
    dir: tempfile::TempDir,
}
impl Rig {
    fn new() -> Self {
        let dir = tempfile::tempdir().unwrap();
        fs::write(dir.path().join("offline.test"), "offline-v1").unwrap();
        fs::create_dir(dir.path().join("Downloads")).unwrap();
        fs::write(dir.path().join("Downloads/track_a.wav"), b"example bytes").unwrap();
        let tracks = songs();
        let doc = json!({
            "bilimusic_settings":{"autoSync":false,"autoPlay":false,"showLyrics":false},
            "bilimusic_player_state":{"currentTrack":tracks[0],"queue":tracks,"currentIndex":0,"duration":180,"progress":3.5},
            "bilimusic_downloads_v1":[{"track":tracks[0],"fileName":"track_a.wav","audioMimeType":"audio/wav"},
                                    {"track":remote(701),"fileName":"no-such.wav"}]
        });
        let client = MusicCore::new(
            dir.path().to_string_lossy().into(),
            String::new(),
            doc.to_string(),
        );
        let rig = Self { dir, client };
        rig.get(|e| matches!(e, CoreEvent::Initialized));
        rig
    }
    fn restart(&mut self) {
        self.restart_with_vault(String::new());
    }
    fn restart_with_vault(&mut self, vault: String) {
        self.client.shutdown();
        self.client = MusicCore::new(
            self.dir.path().to_string_lossy().into(),
            vault,
            String::new(),
        );
    }
    fn send(&self, cmd: Command) -> i64 {
        let id = self.client.dispatch(cmd);
        assert!(id > 0);
        id
    }
    #[track_caller]
    fn get(&self, predicate: impl Fn(&CoreEvent) -> bool) -> CoreEvent {
        let deadline = Instant::now() + Duration::from_secs(5);
        loop {
            let e = self
                .client
                .receive_timeout(deadline.saturating_duration_since(Instant::now()))
                .expect("expected event before timeout");
            if predicate(&e) {
                return e;
            }
            if let CoreEvent::Failed { request, error } = e {
                panic!("request {request} failed: {error:?}")
            }
            assert!(
                Instant::now() < deadline,
                "timeout waiting for expected event"
            );
        }
    }
    fn fails(&self, cmd: Command, code: ErrorKind) {
        let id = self.send(cmd);
        self.get(
            |e| matches!(e,CoreEvent::Failed{request,error} if *request==id && error.code==code),
        );
    }
    fn auth(&self, phase: LoginPhase) -> AuthState {
        let CoreEvent::Auth { state } =
            self.get(|e| matches!(e,CoreEvent::Auth{state} if state.phase==phase))
        else {
            unreachable!()
        };
        state
    }
    fn begin(&self) {
        self.send(Command::BeginVerification);
        assert!(!self.auth(LoginPhase::Captcha).challenge.is_empty());
        self.send(Command::CompleteVerification {
            challenge: "local".into(),
            validate: "local-validation".into(),
            seccode: "local-validation|jordan".into(),
        });
        assert!(self.auth(LoginPhase::Captcha).challenge.is_empty());
    }
    fn vault(&self) -> auth::Vault {
        let CoreEvent::Vault { value } = self.get(|e| matches!(e, CoreEvent::Vault { .. })) else {
            unreachable!()
        };
        auth::Vault::open(&value).unwrap()
    }
    fn downloaded(&self, id: &str, status: Transfer) -> Download {
        let CoreEvent::Downloads{items}=self.get(|e|matches!(e,CoreEvent::Downloads{items} if items.iter().any(|d| d.track.id==id && d.status==status))) else{unreachable!()};
        items.into_iter().find(|d| d.track.id == id).unwrap()
    }
    fn lyrics(&self, src: LyricsSource) -> LyricsState {
        let CoreEvent::Lyrics { state } =
            self.get(|e| matches!(e,CoreEvent::Lyrics{state} if state.source==Some(src)))
        else {
            unreachable!()
        };
        assert_eq!(state.track_id, "track_a");
        state
    }
    fn pref(&self) -> Settings {
        let CoreEvent::Preferences { settings } =
            self.get(|e| matches!(e, CoreEvent::Preferences { .. }))
        else {
            unreachable!()
        };
        settings
    }
}
fn remote(cid: u32) -> Track {
    Track {
        id: format!("item-{cid}"),
        cid: Some(cid.to_string()),
        bvid: "BV1Rank00001".into(),
        title: "测试".into(),
        ..Default::default()
    }
}
#[test]
fn auth_captcha() {
    let rig = Rig::new();
    rig.fails(
        Command::CompleteVerification {
            challenge: "local".into(),
            validate: "unsolicited".into(),
            seccode: "early".into(),
        },
        ErrorKind::Verification,
    );
    rig.begin();
    rig.send(Command::Logout);
    assert!(rig.auth(LoginPhase::Guest).challenge.is_empty());
    rig.fails(
        Command::SendSms {
            country: "86".into(),
            phone: "00000000000".into(),
        },
        ErrorKind::Verification,
    );
}
#[test]
fn auth_sms() {
    let rig = Rig::new();
    rig.fails(
        Command::SendSms {
            country: "86".into(),
            phone: "?".into(),
        },
        ErrorKind::Invalid,
    );
    rig.fails(
        Command::LoginSms {
            code: "000000".into(),
        },
        ErrorKind::Invalid,
    );
    rig.begin();
    rig.send(Command::SendSms {
        country: "86".into(),
        phone: "00000000000".into(),
    });
    rig.auth(LoginPhase::CodeSent);
    rig.send(Command::LoginSms {
        code: "000000".into(),
    });
    assert!(rig.vault().cookies.contains("SESSDATA=test-session"));
    assert_eq!(rig.auth(LoginPhase::SignedIn).mid, "91");
}
#[test]
fn auth_password() {
    let rig = Rig::new();
    let login = Command::LoginPassword {
        username: "listener".into(),
        password: "synthetic-password".into(),
    };
    rig.fails(login.clone(), ErrorKind::Verification);
    rig.begin();
    rig.send(login);
    let vault = rig.vault();
    assert!(vault.cookies.contains("SESSDATA=test-session"));
    assert!(!vault.cookies.contains("synthetic-password"));
    assert_eq!(rig.auth(LoginPhase::SignedIn).name, "样例听众");
    rig.fails(
        Command::LoginPassword {
            username: "listener".into(),
            password: "again".into(),
        },
        ErrorKind::Verification,
    );
}
#[test]
fn auth_logout() {
    let rig = Rig::new();
    rig.send(Command::RefreshSession);
    rig.auth(LoginPhase::SignedIn);
    rig.send(Command::LoginQr);
    assert!(!rig.auth(LoginPhase::Waiting).qr.is_empty());
    rig.send(Command::Logout);
    assert!(rig.vault().cookies.is_empty());
    assert!(rig.auth(LoginPhase::Guest).qr.is_empty());
    rig.fails(
        Command::AddToFolder {
            folder: "71".into(),
            track: songs()[0].clone(),
        },
        ErrorKind::Session,
    );
}
#[test]
fn login_cancellation_clears_qr_and_busy() {
    let rig = Rig::new();
    let id = rig.send(Command::LoginQr);
    rig.auth(LoginPhase::Waiting);
    rig.send(Command::Cancel { request: id });
    rig.get(|e| matches!(e,CoreEvent::Busy{request,active:false} if *request==id));
    assert!(rig.auth(LoginPhase::Guest).challenge.is_empty());
    assert!(rig
        .client
        .receive_timeout(Duration::from_millis(60))
        .is_none());
}
#[test]
fn library_folder_add() {
    let rig = Rig::new();
    rig.send(Command::AddToFolder {
        folder: "71".into(),
        track: songs()[1].clone(),
    });
    assert!(
        matches!(rig.get(|e| matches!(e,CoreEvent::Notice{..})), CoreEvent::Notice{message} if message.contains("已加入"))
    );
}
#[test]
fn download_start() {
    let mut rig = Rig::new();
    let song = remote(702);
    rig.send(Command::DownloadTrack {
        track: song.clone(),
    });
    let item = rig.downloaded(&song.id, Transfer::Complete);
    let path = download::path(&item, rig.dir.path()).unwrap();
    assert_eq!(fs::read(&path).unwrap(), b"example bytes");
    assert_eq!(item.file_size, 13);
    assert_eq!(item.progress, 1.);
    rig.fails(
        Command::DownloadTrack {
            track: song.clone(),
        },
        ErrorKind::Invalid,
    );
    rig.restart();
    rig.downloaded(&song.id, Transfer::Complete);
    rig.send(Command::Play { track: song });
    let CoreEvent::Audio { action } =
        rig.get(|e| matches!(e,CoreEvent::Audio{action} if action.op==AudioOp::Load))
    else {
        unreachable!()
    };
    assert_eq!(
        url::Url::parse(&action.source)
            .unwrap()
            .to_file_path()
            .unwrap(),
        path
    );
}
#[test]
fn download_cancel() {
    let mut rig = Rig::new();
    let song = remote(711);
    rig.send(Command::DownloadTrack {
        track: song.clone(),
    });
    rig.downloaded(&song.id, Transfer::Downloading);
    rig.send(Command::CancelDownload {
        id: song.id.clone(),
    });
    rig.downloaded(&song.id, Transfer::Cancelled);
    rig.restart();
    rig.downloaded(&song.id, Transfer::Cancelled);
    assert_eq!(
        fs::read_dir(rig.dir.path().join("Downloads"))
            .unwrap()
            .count(),
        1
    );
}
#[test]
fn download_retry() {
    let rig = Rig::new();
    let id = remote(701).id;
    rig.send(Command::Snapshot);
    rig.downloaded(&id, Transfer::Failed);
    rig.send(Command::RetryDownload { id: id.clone() });
    rig.downloaded(&id, Transfer::Downloading);
    let item = rig.downloaded(&id, Transfer::Complete);
    assert!(download::offline(&item, rig.dir.path()).is_some());
}
#[test]
fn download_delete() {
    let rig = Rig::new();
    let song = remote(705);
    rig.send(Command::DownloadTrack {
        track: song.clone(),
    });
    let item = rig.downloaded(&song.id, Transfer::Complete);
    let path = download::path(&item, rig.dir.path()).unwrap();
    assert!(path.is_file());
    for id in [song.id, "track_a".into()] {
        rig.send(Command::DeleteDownload { id: id.clone() });
        rig.get(|e| matches!(e,CoreEvent::Downloads{items} if items.iter().all(|d|d.track.id!=id)));
    }
    assert!(!path.exists());
    assert!(
        rig.dir.path().join("Downloads/track_a.wav").is_file(),
        "never delete an imported file"
    );
}
#[test]
fn lyrics_import() {
    let mut rig = Rig::new();
    rig.send(Command::ImportLyrics {
        text: "[00:00]冬雪\n[00:08.62]春风".into(),
    });
    let state = rig.lyrics(LyricsSource::Imported);
    assert_eq!(state.active_index, Some(0));
    assert_eq!(state.lines[1].time_ms, 8620);
    rig.fails(
        Command::ImportLyrics {
            text: String::new(),
        },
        ErrorKind::Invalid,
    );
    rig.fails(
        Command::ImportLyrics {
            text: "[00:00]".repeat(300) + &"字".repeat(10_000),
        },
        ErrorKind::Invalid,
    );
    rig.restart();
    assert_eq!(rig.lyrics(LyricsSource::Imported).lines, state.lines);
}
#[test]
fn lyrics_offset() {
    let mut rig = Rig::new();
    rig.send(Command::ImportLyrics {
        text: "[00:00]甲\n[00:04]乙".into(),
    });
    rig.lyrics(LyricsSource::Imported);
    rig.send(Command::SetOffset { offset_ms: 500 });
    rig.get(|e| matches!(e, CoreEvent::Offset { offset_ms: 500 }));
    rig.get(|e| matches!(e, CoreEvent::Line { index: Some(1), .. }));
    rig.restart();
    assert_eq!(rig.lyrics(LyricsSource::Imported).offset_ms, 500);
    rig.send(Command::SetOffset {
        offset_ms: i64::MAX,
    });
    rig.get(|e| matches!(e, CoreEvent::Offset { offset_ms: 600000 }));
    rig.send(Command::SetOffset { offset_ms: 0 });
    rig.get(|e| matches!(e, CoreEvent::Line { index: Some(0), .. }));
}
#[test]
fn lyrics_select() {
    let mut rig = Rig::new();
    rig.send(Command::SearchLyrics {
        query: "雨声".into(),
    });
    rig.get(|e| matches!(e,CoreEvent::Candidates{items} if items.iter().any(|i|i.id=="41")));
    rig.send(Command::SelectLyrics { id: "41".into() });
    let state = rig.lyrics(LyricsSource::QqMusic);
    assert_eq!(state.lines[0].text, "庭院的雨");
    rig.restart();
    assert_eq!(
        rig.lyrics(LyricsSource::QqMusic).selected,
        Some("41".into())
    );
    rig.fails(
        Command::SelectLyrics { id: "41".into() },
        ErrorKind::Invalid,
    );
}
#[test]
fn lyrics_retry() {
    let rig = Rig::new();
    rig.send(Command::ImportLyrics {
        text: "temporary".into(),
    });
    rig.lyrics(LyricsSource::Imported);
    rig.send(Command::RetryLyrics);
    rig.get(|e| matches!(e,CoreEvent::Lyrics{state} if state.status==LyricsStatus::Loading));
    let state = rig.lyrics(LyricsSource::Subtitle);
    assert_eq!(state.lines[0].text, "春天的第一句");
    assert_eq!(state.lines[1].time_ms, 8500);
}
fn preference_change(change: impl Fn(&mut Settings)) -> Settings {
    let mut rig = Rig::new();
    rig.send(Command::Snapshot);
    let old = rig.pref();
    let mut settings = old.clone();
    change(&mut settings);
    assert_ne!(settings, old);
    rig.send(Command::SaveSettings {
        settings: settings.clone(),
    });
    assert_eq!(rig.pref(), settings);
    rig.restart();
    let stored = rig.pref();
    assert_eq!(stored, settings);
    stored
}
#[test]
fn settings_theme() {
    assert_eq!(
        preference_change(|s| s.theme = Theme::Dark).theme,
        Theme::Dark
    );
}
#[test]
fn settings_sidebar() {
    assert_eq!(
        preference_change(|s| s.sidebar_state = Sidebar::Collapsed).sidebar_state,
        Sidebar::Collapsed
    );
}
#[test]
fn settings_lyrics() {
    assert!(preference_change(|s| s.show_lyrics = true).show_lyrics);
}
#[test]
fn settings_autoplay() {
    assert!(preference_change(|s| s.auto_play = true).auto_play);
}
#[test]
fn settings_autosync() {
    assert!(!Settings::default().auto_sync);
    assert!(!serde_json::from_str::<Settings>("{}").unwrap().auto_sync);
    assert!(
        serde_json::from_value::<Settings>(json!({"autoSync": true}))
            .unwrap()
            .auto_sync
    );
    assert!(preference_change(|s| s.auto_sync = true).auto_sync);
}
#[test]
fn settings_download() {
    assert_eq!(
        preference_change(|s| s.download_quality = Quality::Lossless).download_quality,
        Quality::Lossless
    );
    let rig = Rig::new();
    rig.fails(
        Command::SaveSettings {
            settings: Settings {
                download_dir: "../other".into(),
                ..Default::default()
            },
        },
        ErrorKind::Invalid,
    );
}
#[test]
fn graceful_shutdown_unblocks_a_reader_and_rejects_commands() {
    let rig = Rig::new();
    let client = rig.client.clone();
    let reader = std::thread::spawn(move || while client.next_event().is_some() {});
    rig.client.shutdown();
    assert_eq!(rig.client.dispatch(Command::Next), 0);
    reader.join().unwrap();
    rig.client.shutdown();
}

impl Rig {
    fn browse(&self, feed: Feed, query: &str) -> Catalog {
        self.send(Command::Browse {
            feed,
            query: query.into(),
        });
        self.results(feed)
    }
    fn results(&self, feed: Feed) -> Catalog {
        let CoreEvent::Results{page}=self.get(|e| matches!(e,CoreEvent::Results{page} if page.feed==feed && (!page.tracks.is_empty() || !page.details.is_empty()))) else { unreachable!() };
        page
    }
    fn comment_results(&self) -> Catalog {
        let CoreEvent::CommentResults { page } =
            self.get(|e| matches!(e, CoreEvent::CommentResults { .. }))
        else {
            unreachable!()
        };
        assert_eq!(page.feed, Feed::Comments);
        page
    }
    fn busy(&self, id: i64, expected: bool) {
        self.get(|e| {
            matches!(e, CoreEvent::Busy { request, active }
            if *request == id && *active == expected)
        });
    }
    fn make_playlist(&self) -> String {
        self.send(Command::CreatePlaylist {
            name: "五月".into(),
            description: String::new(),
        });
        let CoreEvent::Library { state } =
            self.get(|e| matches!(e,CoreEvent::Library{state} if !state.playlists.is_empty()))
        else {
            unreachable!()
        };
        state.playlists[0].id.clone()
    }
    fn synchronize(&self, mode: SyncMode) -> SyncState {
        self.send(Command::ConfigureDav {
            endpoint: "https://sync.bilimusic.invalid/backup".into(),
            username: "listener".into(),
            password: "example".into(),
        });
        let vault = self.vault();
        assert_eq!(vault.dav_user, "listener");
        self.send(Command::Synchronize { mode });
        self.get(|e| matches!(e,CoreEvent::Sync{state} if state.running));
        self.idle_sync()
    }
    fn idle_sync(&self) -> SyncState {
        let CoreEvent::Sync { state } =
            self.get(|e| matches!(e,CoreEvent::Sync{state} if !state.running))
        else {
            unreachable!()
        };
        state
    }
}

fn comments(query: &str, append: bool) -> Command {
    Command::CommentPage {
        query: query.to_owned(),
        append,
    }
}

#[test]
fn playback_comments_return() {
    let rig = Rig::new();
    let first = rig.browse(Feed::Videos, "雨");
    assert!(first.has_more);
    let id = rig.send(comments("6061", false));
    rig.busy(id, true);
    let empty = rig.comment_results();
    assert_eq!(empty.query, "6061");
    assert!(empty.details.is_empty() && !empty.has_more);
    let comments_first = rig.comment_results();
    assert_eq!(comments_first.details[0].id, "1241");
    assert!(comments_first.has_more);
    rig.busy(id, false);

    // An old scroll callback must not advance either cursor.
    rig.fails(comments("123", true), ErrorKind::Invalid);
    rig.send(Command::LoadMore);
    let videos = rig.results(Feed::Videos);
    assert_eq!(videos.query, first.query);
    assert_eq!(videos.tracks.len(), 2);
    assert_eq!(videos.tracks[0], first.tracks[0]);
    assert_eq!(videos.tracks[1].title, "江边");
    assert!(!videos.has_more);
    rig.send(comments("6061", true));
    let replies = rig.comment_results();
    assert_eq!(replies.details.len(), 2);
    assert_eq!(replies.details[0], comments_first.details[0]);
    assert_eq!(replies.details[1].id, "1242");
    assert_eq!(replies.details[1].subtitle, "评论翻页成功");
    assert!(!replies.has_more);
    rig.fails(comments("6061", true), ErrorKind::Invalid);
    rig.send(Command::Snapshot);
    assert_eq!(rig.results(Feed::Videos), videos);
    assert_eq!(rig.comment_results(), replies);

    // Keep a comment request open while refreshing the underlying catalog.
    let hot = rig.browse(Feed::Hot, "");
    assert_eq!(hot.tracks[0].title, "热歌新声");
    let pending = rig.send(comments("6062", false));
    rig.busy(pending, true);
    let reset = rig.comment_results();
    assert_eq!(reset.query, "6062");
    assert!(reset.details.is_empty());
    rig.send(Command::RefreshCatalog);
    let refreshed = rig.results(Feed::Hot);
    assert_eq!(refreshed.tracks[0].title, "再会热歌新声");
    let newest = rig.send(comments("BV1Test00000", false));
    rig.busy(pending, false);
    rig.busy(newest, true);
    assert!(rig.comment_results().details.is_empty());
    let latest = rig.comment_results();
    assert_eq!(latest.query, "BV1Test00000");
    assert_eq!(latest.details.len(), 1);
    rig.busy(newest, false);
    rig.send(Command::Snapshot);
    assert_eq!(rig.results(Feed::Hot), refreshed);
    assert_eq!(rig.comment_results(), latest);
}

#[test]
fn comment_panel_cancellation_and_logout_preserve_legacy_browse_routing() {
    let rig = Rig::new();
    let legacy = rig.browse(Feed::Comments, "1000");
    assert_eq!(legacy.details[0].subtitle, "这首歌很适合春天");
    let request = rig.send(comments("6062", false));
    rig.busy(request, true);
    assert!(rig.comment_results().details.is_empty());
    rig.send(Command::Cancel { request });
    rig.busy(request, false);
    rig.send(comments("6061", false));
    assert!(rig.comment_results().details.is_empty());
    let panel = rig.comment_results();
    assert_eq!(panel.query, "6061");
    assert!(panel.has_more);
    rig.send(Command::Snapshot);
    assert_eq!(rig.results(Feed::Comments), legacy);
    assert_eq!(rig.comment_results(), panel);
    rig.send(Command::Logout);
    rig.get(|e| {
        matches!(e, CoreEvent::Results { page }
        if page.query == "1000" && page.details.is_empty())
    });
    let cleared = rig.comment_results();
    assert_eq!(cleared.query, panel.query);
    assert!(cleared.details.is_empty() && !cleared.has_more);
    rig.fails(comments("6061", true), ErrorKind::Invalid);
}

#[test]
fn library_refresh() {
    let rig = Rig::new();
    let page = rig.browse(Feed::Folders, "");
    assert_eq!(page.details[0].title, "公开收藏夹");
    fs::write(rig.dir.path().join("new.folder"), "ok").unwrap();
    assert_eq!(rig.browse(Feed::Folders, ""), page);
    rig.send(Command::RefreshCatalog);
    assert_eq!(
        rig.results(Feed::Folders).details[0].title,
        "更新后的收藏夹"
    );
    rig.send(Command::Logout);
    rig.get(|e| matches!(e,CoreEvent::Results{page} if page.feed==Feed::Folders && page.details.is_empty()));
}

#[test]
fn channel_falls_back_to_recommendations_if_region_empty() {
    let rig = Rig::new();
    fs::write(rig.dir.path().join("empty.channel"), "ok").unwrap();
    assert_eq!(rig.browse(Feed::Channel, "").tracks[0].title, "夜色排行榜");
}

#[test]
fn playback_artist() {
    let rig = Rig::new();
    let query = songs()[0].artist.clone();
    let page = rig.browse(Feed::Users, &query);
    assert_eq!(page.query, query);
    assert_eq!(page.details[0].title, "样例音乐人");
}
#[test]
fn playback_mini_artist() {
    let rig = Rig::new();
    rig.send(Command::Snapshot);
    let CoreEvent::Playback { state } = rig.get(|e| matches!(e, CoreEvent::Playback { .. })) else {
        unreachable!()
    };
    let current = state.current.unwrap().track;
    let matches = rig.browse(Feed::Users, &current.artist);
    assert_eq!(matches.query, current.artist);
    let space = rig.browse(Feed::Space, &matches.details[0].id);
    assert_eq!(space.tracks[0].title, "空间小曲");
}

#[test]
fn library_folder_import() {
    let mut rig = Rig::new();
    let playlist = rig.make_playlist();
    let cmd = Command::ImportFolder {
        playlist: playlist.clone(),
        folder: "71".into(),
    };
    fs::write(rig.dir.path().join("fail.page2"), "ok").unwrap();
    let id = rig.send(cmd.clone());
    rig.get(|e| matches!(e,CoreEvent::Failed{request,..} if *request==id));
    rig.restart();
    rig.get(|e|matches!(e,CoreEvent::Library{state} if state.playlists[0].id==playlist && state.playlists[0].tracks.is_empty()));
    fs::remove_file(rig.dir.path().join("fail.page2")).unwrap();
    for _ in 0..2 {
        rig.send(cmd.clone());
        let CoreEvent::Library { state } = rig.get(|e| matches!(e, CoreEvent::Library { .. }))
        else {
            unreachable!()
        };
        assert_eq!(state.playlists[0].tracks.len(), 2);
        assert_eq!(state.playlists[0].tracks[1].title, "第二页的歌");
        rig.get(|e| matches!(e,CoreEvent::Notice{message} if message=="已导入收藏夹"));
    }
}

#[test]
fn playback_folder() {
    let rig = Rig::new();
    rig.send(Command::PlayFolder {
        folder: "71".into(),
    });
    rig.get(|e|matches!(e,CoreEvent::Queue{items} if items.len()==2 && items[1].track.title=="第二页的歌"));
    rig.get(|e|matches!(e,CoreEvent::Playback{state} if state.wants_play && state.current.as_ref().is_some_and(|i|i.track.title=="收藏夹里的歌")));
    let loaded = rig.get(|e| matches!(e, CoreEvent::Audio{action} if action.op == AudioOp::Load));
    assert!(matches!(loaded, CoreEvent::Audio{action} if action.source.starts_with("file:")));
}

#[test]
fn playback_album() {
    let rig = Rig::new();
    let mut seed = songs()[0].clone();
    seed.id = seed.bvid.clone();
    seed.cid = Some("1500".into());
    rig.send(Command::Play { track: seed });
    let CoreEvent::Playback { state } =
        rig.get(|e| matches!(e,CoreEvent::Playback{state} if state.wants_play))
    else {
        unreachable!()
    };
    rig.get(|e|matches!(e,CoreEvent::Queue{items} if items.len()==2 && items[0].track.id=="BV1Test00000-p1"));
    let matching = rig.get(|e|matches!(e,CoreEvent::Playback{state:updated} if updated.current.as_ref().is_some_and(|i| i.track.id=="BV1Test00000-p2")));
    assert!(
        matches!(matching,CoreEvent::Playback{state:updated} if updated.instance==state.instance && updated.current.as_ref().unwrap().key==state.current.as_ref().unwrap().key)
    );
}

#[test]
fn download_clear() {
    let mut rig = Rig::new();
    let original = rig.dir.path().join("Downloads/track_a.wav");
    rig.send(Command::DownloadTrack { track: remote(666) });
    let item = rig.downloaded("item-666", Transfer::Complete);
    let path = download::path(&item, rig.dir.path()).unwrap();
    assert!(path.is_file());
    rig.send(Command::ClearDownloads);
    rig.get(|e| matches!(e,CoreEvent::Downloads{items} if items.is_empty()));
    assert!(!path.exists());
    assert!(original.is_file());
    rig.restart();
    rig.get(|e| matches!(e,CoreEvent::Downloads{items} if items.is_empty()));
}
#[test]
fn sync_test() {
    let state = Rig::new().synchronize(SyncMode::Test);
    assert!(state.last_sync.is_empty());
    assert_eq!(state.message, "连接成功");
}
#[test]
fn sync_upload() {
    let rig = Rig::new();
    let id = rig.make_playlist();
    let state = rig.synchronize(SyncMode::Upload);
    assert!(!state.last_sync.is_empty());
    rig.send(Command::Snapshot);
    rig.get(|e|matches!(e,CoreEvent::Library{state} if state.playlists.len()==1 && state.playlists[0].id==id));
}
#[test]
fn sync_download() {
    let rig = Rig::new();
    rig.make_playlist();
    let state = rig.synchronize(SyncMode::Download);
    assert_eq!(state.message, "同步完成");
    rig.send(Command::Snapshot);
    rig.get(|e| matches!(e,CoreEvent::Library{state} if state.playlists.len()==1 && state.playlists[0].id=="first" && state.favorites[0].title=="红豆"));
}

#[test]
fn sync_configuration_scopes_the_last_sync_across_restarts() {
    let backup = "https://sync.bilimusic.invalid/backup";
    for (url, user) in [
        (backup, "other"),
        ("https://sync.bilimusic.invalid/other", "listener"),
        ("", ""),
        (backup, "listener"),
    ] {
        let mut rig = Rig::new();
        let stamp = rig.synchronize(SyncMode::Upload).last_sync;
        assert!(!stamp.is_empty());
        let same_account = url == backup && user == "listener";
        let expected = if same_account { stamp.as_str() } else { "" };
        let password = if user.is_empty() { "" } else { "updated" };
        rig.send(Command::ConfigureDav {
            endpoint: url.into(),
            username: user.into(),
            password: password.into(),
        });
        let vault = rig.vault();
        assert_eq!(vault.dav_url, url);
        assert_eq!(vault.dav_user, user);
        assert_eq!(vault.dav_password, password);
        let configured = rig.idle_sync();
        assert_eq!(configured.configured, !url.is_empty());
        assert_eq!(configured.last_sync, expected);
        rig.restart_with_vault(serde_json::to_string(&vault).unwrap());
        assert_eq!(rig.idle_sync(), configured);
    }
}

#[test]
fn sync_write_failure_ends_busy_state_and_rolls_back_before_retry() {
    let rig = Rig::new();
    let local_id = rig.make_playlist();
    let stamp = rig.synchronize(SyncMode::Upload).last_sync;
    // Fail at the final write of the transaction, after replacing library rows.
    let db = rusqlite::Connection::open(rig.dir.path().join("bilimusic.sqlite3")).unwrap();
    db.execute_batch(
        "CREATE TRIGGER fail_sync BEFORE INSERT ON data WHEN NEW.key='last_sync'
         BEGIN SELECT RAISE(ABORT, 'failed checkpoint'); END;",
    )
    .unwrap();
    let request = rig.send(Command::Synchronize {
        mode: SyncMode::Download,
    });
    rig.get(|e| matches!(e, CoreEvent::Sync { state } if state.running));
    let failed = rig.idle_sync();
    assert_eq!(failed.last_sync, stamp);
    rig.get(|e| {
        matches!(e, CoreEvent::Failed { request: id, error }
        if *id == request && error.code == ErrorKind::Storage && error.message == failed.message)
    });
    rig.get(|e| matches!(e, CoreEvent::Busy { request: id, active: false } if *id == request));
    rig.send(Command::Snapshot);
    rig.get(|e| {
        matches!(e, CoreEvent::Library { state }
        if state.playlists.len() == 1 && state.playlists[0].id == local_id)
    });
    assert_eq!(rig.idle_sync(), failed);
    let store = storage::Store::open(rig.dir.path()).unwrap();
    assert_eq!(store.library().unwrap().state.playlists[0].id, local_id);
    assert_eq!(store.read::<String>("last_sync").unwrap(), stamp);
    db.execute_batch("DROP TRIGGER fail_sync;").unwrap();
    rig.send(Command::Synchronize {
        mode: SyncMode::Download,
    });
    rig.get(|e| matches!(e, CoreEvent::Sync { state } if state.running));
    assert_eq!(rig.idle_sync().message, "同步完成");
    assert_eq!(store.library().unwrap().state.playlists[0].id, "first");
}

#[test]
fn download_directory() {
    let mut rig = Rig::new();
    rig.send(Command::UseMusicFolder);
    let settings = rig.pref();
    assert!(settings.download_dir.ends_with("OfflineMusic"));
    rig.restart();
    assert_eq!(settings, rig.pref());
    rig.send(Command::DownloadTrack { track: remote(614) });
    let file = rig.downloaded("item-614", Transfer::Complete);
    assert_eq!(file.directory, settings.download_dir);
    assert!(download::offline(&file, rig.dir.path()).is_some());
}
#[test]
fn download_move() {
    let mut rig = Rig::new();
    let mut original = vec![];
    for cid in [765, 766] {
        rig.send(Command::DownloadTrack { track: remote(cid) });
        original.push(rig.downloaded(&format!("item-{cid}"), Transfer::Complete));
    }
    rig.send(Command::UseMusicFolder);
    let dir = std::path::PathBuf::from(rig.pref().download_dir);
    fs::create_dir(&dir).unwrap();
    let conflicting = dir.join(&original[0].file_name);
    fs::write(&conflicting, "unrelated").unwrap();
    let request = rig.send(Command::MoveDownloads);
    rig.get(|e| matches!(e,CoreEvent::Failed{request:id,..} if *id==request));
    for d in &original {
        assert!(download::offline(d, rig.dir.path()).is_some());
    }
    assert_eq!(fs::read_to_string(&conflicting).unwrap(), "unrelated");
    assert_eq!(dir.read_dir().unwrap().count(), 1);
    fs::remove_file(conflicting).unwrap();
    rig.send(Command::MoveDownloads);
    rig.get(|e| matches!(e,CoreEvent::Notice{message} if message=="已迁移 2 首"));
    rig.restart();
    let CoreEvent::Downloads { items } = rig.get(|e| matches!(e, CoreEvent::Downloads { .. }))
    else {
        unreachable!()
    };
    for old in original {
        assert!(!download::path(&old, rig.dir.path()).unwrap().exists());
        let moved = items.iter().find(|d| d.track.id == old.track.id).unwrap();
        assert_eq!(
            fs::read(dir.join(&moved.file_name)).unwrap(),
            b"example bytes"
        );
        assert!(download::offline(moved, rig.dir.path()).is_some());
    }
    assert!(rig.dir.path().join("Downloads/track_a.wav").exists());
}

#[test]
fn settings_update() {
    let rig = Rig::new();
    rig.send(Command::CheckRelease);
    let CoreEvent::Version { info } =
        rig.get(|e| matches!(e,CoreEvent::Version{info} if info.latest.is_some()))
    else {
        unreachable!()
    };
    assert!(info.update_available);
    assert_eq!(info.latest.as_deref(), Some("2.9.0"));
    assert_eq!(
        info.releases,
        "https://github.com/wzp100/BiliMusic/releases"
    );
    let release =
        ReleaseInfo::from_release(&json!({"tag_name":"v1.9.9","html_url":"javascript:invalid"}))
            .unwrap();
    assert!(!release.update_available);
    assert_eq!(release.releases, info.releases);
    assert!(ReleaseInfo::from_release(&json!({"tag_name":"v2.3.0-rc1"})).is_err());
    let installed = semver::Version::parse(&info.installed).unwrap();
    if !installed.pre.is_empty() {
        let stable = semver::Version::new(installed.major, installed.minor, installed.patch);
        let target = ReleaseInfo::from_release(&json!({"tag_name":stable.to_string()})).unwrap();
        assert!(target.update_available);
    }
}

#[test]
fn playback_rapid_switch() {
    let scenario: Value = serde_json::from_str(include_str!("rapid_switch.json")).unwrap();
    let rig = Rig::new();
    let mut instances = std::collections::HashMap::new();
    for step in scenario["steps"].as_array().unwrap() {
        if let Some(id) = step["play"].as_str() {
            let track = songs().into_iter().find(|t| t.id == id).unwrap();
            rig.send(Command::Play { track });
            let CoreEvent::Playback { state } = rig.get(|e| {
                matches!(e,CoreEvent::Playback{state}
                if state.wants_play && state.current.as_ref().is_some_and(|q|q.track.id==id))
            }) else {
                unreachable!()
            };
            instances.insert(id, state.instance);
        } else if let Some(old) = step["feedback"].as_str() {
            assert_eq!(step["signal"], "Ended");
            rig.send(Command::Feedback {
                instance: instances[old],
                signal: AudioSignal::Ended,
                value: 0,
            });
        } else {
            rig.send(Command::ImportLyrics {
                text: step["text"].as_str().unwrap().to_owned(),
            });
        }
    }
    let CoreEvent::Lyrics { state } = rig.get(
        |e| matches!(e, CoreEvent::Lyrics{state} if state.source==Some(LyricsSource::Imported)),
    ) else {
        unreachable!()
    };
    assert_eq!(state.track_id, scenario["expect"]["lyrics"]);
    assert_eq!(
        state.lines.len(),
        scenario["expect"]["lines"].as_u64().unwrap() as usize
    );
    rig.send(Command::Snapshot);
    let CoreEvent::Playback { state } = rig.get(|e| matches!(e, CoreEvent::Playback { .. })) else {
        unreachable!()
    };
    assert_eq!(
        state.current.unwrap().track.id,
        scenario["expect"]["current"]
    );
}

#[test]
fn search_result_to_album_and_metadata_reaches_the_player() {
    let rig = Rig::new();
    let album = rig.browse(Feed::Videos, "Album").tracks.remove(0);
    assert_eq!(album.title, "选集现场");
    rig.send(Command::Play { track: album });
    rig.get(|e| {
        matches!(e,CoreEvent::Playback{state} if state.current.as_ref().is_some_and(|q|
        q.track.title=="P1 · 开场" && q.track.album_title.as_deref()==Some("青鸟")))
    });
    let tagged = rig.browse(Feed::Videos, "Tags").tracks.remove(0);
    assert_eq!(tagged.title, "歌名待补全");
    rig.send(Command::Play { track: tagged });
    rig.get(|e| matches!(e, CoreEvent::Playback{state} if state.current.as_ref().is_some_and(|q|
        q.track.title=="海岸" && q.track.artist=="低语乐队" && q.track.album_title.as_deref()==Some("落日"))));
}

#[test]
fn catalog_busy_encloses_empty_page_and_final_result_or_error() {
    let rig = Rig::new();
    for (query, expected) in [("BV1Test00000", "two parts"), ("", "error")] {
        let id = rig.send(Command::Browse {
            feed: Feed::Parts,
            query: query.into(),
        });
        let mut order = Vec::new();
        loop {
            let e = rig.get(|e| match e {
                CoreEvent::Busy { request, .. } | CoreEvent::Failed { request, .. } => {
                    *request == id
                }
                CoreEvent::Results { page } => page.feed == Feed::Parts,
                _ => false,
            });
            order.push(match e {
                CoreEvent::Busy { active: true, .. } => "start",
                CoreEvent::Busy { active: false, .. } => "end",
                CoreEvent::Failed { .. } => "error",
                CoreEvent::Results { page } => match page.tracks.len() {
                    0 => "clear",
                    2 => "two parts",
                    n => panic!("unexpected parts count {n}"),
                },
                _ => unreachable!(),
            });
            if order.len() == 4 {
                break;
            }
        }
        assert_eq!(order, ["start", "clear", expected, "end"]);
    }
}

#[test]
fn resolution_samples_are_per_load_and_distinguish_fixtures() {
    let rig = Rig::new();
    for need_detail in [false, true] {
        let mut track = remote(901);
        if need_detail {
            track.cid = None;
            track.id = "test-no-part".into();
        }
        rig.send(Command::Play { track });
        let CoreEvent::SourceResolved { instance, timing } =
            rig.get(|e| matches!(e, CoreEvent::SourceResolved { .. }))
        else {
            unreachable!()
        };
        assert!(!timing.online);
        assert_eq!(timing.detail_us.is_some(), need_detail);
        assert!(timing.play_url_us >= 0 && timing.selection_us >= 0);
        rig.get(|e| matches!(e,CoreEvent::Audio{ action } if action.op == AudioOp::Load && action.instance == instance));
    }
}

#[test]
fn initialized_follows_the_first_complete_snapshot_only() {
    for legacy in ["", "not a JSON preference document"] {
        let dir = tempfile::tempdir().unwrap();
        let client = MusicCore::new(
            dir.path().to_string_lossy().into_owned(),
            String::new(),
            legacy.to_owned(),
        );
        // Queue a window reconstruction before the initial reader starts.
        // Joining the worker gives a deterministic end to both snapshots.
        assert!(client.dispatch(Command::Snapshot) > 0);
        client.shutdown();
        let messages: Vec<_> = std::iter::from_fn(|| client.next_event()).collect();
        let mut events = messages.as_slice();
        if !legacy.is_empty() {
            // A rejected import is a warning. The local store is still usable.
            assert!(matches!(
                events.first(),
                Some(CoreEvent::Failed { request: 0, .. })
            ));
            events = &events[1..];
        }
        let mut snapshots = events.split(|event| matches!(event, CoreEvent::Initialized));
        let initial = snapshots.next().unwrap();
        let replay = snapshots.next().expect("missing initialization event");
        assert!(snapshots.next().is_none(), "duplicate initialization event");
        assert_eq!(initial, replay);
        assert!(initial.iter().any(
            |event| matches!(event, CoreEvent::Library {state} if state.playlists.is_empty())
        ));
        assert!(initial
            .iter()
            .any(|event| matches!(event, CoreEvent::Queue {items} if items.is_empty())));
        assert!(initial
            .iter()
            .any(|event| matches!(event, CoreEvent::Playback {state} if state.current.is_none())));
        assert!(initial
            .iter()
            .any(|e| matches!(e, CoreEvent::Preferences { .. })));
        assert!(initial.iter().any(|e| matches!(e, CoreEvent::Auth { .. })));
        assert!(initial
            .iter()
            .any(|e| matches!(e, CoreEvent::Lyrics { .. })));
        assert!(initial
            .iter()
            .any(|e| matches!(e, CoreEvent::Downloads { .. })));
        assert!(initial
            .iter()
            .any(|e| matches!(e, CoreEvent::Version { .. })));
        assert!(initial.iter().any(|e| matches!(e, CoreEvent::Sync { .. })));
    }
}

#[test]
fn database_open_failure_never_announces_initialization() {
    let dir = tempfile::tempdir().unwrap();
    let blocked = dir.path().join("bilimusic.sqlite3");
    fs::create_dir(&blocked).unwrap();
    let root = dir.path().to_string_lossy().into_owned();
    let first = MusicCore::new(root.clone(), String::new(), String::new());
    assert!(matches!(
        first.receive_timeout(Duration::from_secs(5)),
        Some(CoreEvent::Failed { request: 0, error }) if error.code == ErrorKind::Storage
    ));
    first.shutdown();
    assert!(first.next_event().is_none());
    assert!(blocked.is_dir());

    fs::rename(&blocked, dir.path().join("preserved")).unwrap();
    let reopened = MusicCore::new(root, String::new(), String::new());
    reopened.shutdown();
    let events = std::iter::from_fn(|| reopened.next_event());
    assert_eq!(
        events
            .filter(|e| matches!(e, CoreEvent::Initialized))
            .count(),
        1
    );
    assert!(blocked.is_file());
}

#[test]
fn failed_startup_reports_once_and_ends_the_subscription() {
    let client = MusicCore::new("relative-path".to_owned(), String::new(), String::new());
    let event = client
        .receive_timeout(Duration::from_secs(5))
        .expect("missing startup error");
    assert!(
        matches!(event, CoreEvent::Failed { request: 0, error } if error.code == ErrorKind::Invalid)
    );
    let (tx, rx) = std::sync::mpsc::channel();
    let handle = client.clone();
    let reader = std::thread::spawn(move || tx.send(handle.next_event().is_none()).unwrap());
    assert!(rx
        .recv_timeout(Duration::from_secs(5))
        .expect("reader remained blocked"));
    reader.join().unwrap();
    assert_eq!(client.dispatch(Command::Snapshot), 0);
    client.shutdown();
}
