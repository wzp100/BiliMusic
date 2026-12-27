use super::*;
use crate::library::validate_track;

impl App {
    // One cancellable timer per visible folder list. Normal navigation,
    // logout and backgrounding also cancel an in-flight automatic refresh.
    pub(super) fn schedule_folders(&mut self) {
        self.abort(&Lane::FolderRefresh);
        if !self.foreground
            || !self.catalog_visible
            || self.jobs.contains_key(&Lane::Catalog)
            || self
                .catalog
                .page
                .as_ref()
                .is_none_or(|p| p.catalog.feed != Feed::Folders)
        {
            return;
        }
        let api = self.session.api.clone();
        self.spawn(Lane::FolderRefresh, 0, move |_| async move {
            tokio::time::sleep(Duration::from_secs(60)).await;
            let page = api.browse(Feed::Folders, "", Cursor::default()).await?;
            Ok(Completion::Catalog(page, false))
        });
    }
    fn request_page(
        &mut self,
        id: i64,
        lane: Lane,
        feed: Feed,
        query: String,
        append: bool,
    ) -> Result<()> {
        if append && self.jobs.contains_key(&lane) {
            return Ok(());
        }
        let state = self.catalog_state(&lane);
        let cursor = if append {
            if state
                .failed_at
                .is_some_and(|t| t.elapsed() < Duration::from_millis(800))
            {
                return Ok(());
            }
            state
                .page
                .as_ref()
                .filter(|p| {
                    p.catalog.feed == feed && p.catalog.query == query && p.catalog.has_more
                })
                .ok_or(Error::Invalid("没有更多内容"))?
                .next
                .clone()
        } else {
            state.failed_at = None;
            Cursor::default()
        };
        let reset = (!append).then(|| Catalog {
            feed,
            query: query.clone(),
            tracks: vec![],
            details: vec![],
            has_more: false,
        });
        let api = self.session.api.clone();
        if lane == Lane::Catalog {
            self.abort(&Lane::FolderRefresh);
        }
        self.spawn(lane.clone(), id, move |_| async move {
            Ok(Completion::Catalog(
                api.browse(feed, &query, cursor).await?,
                append,
            ))
        });
        // Announce loading before clearing the previous results, including
        // when the response will come directly from the session cache.
        if let Some(page) = reset {
            self.catalog_state(&lane).page = Some(Page {
                catalog: page.clone(),
                next: Cursor::default(),
            });
            self.emit_page(&lane, page);
        }
        Ok(())
    }
    pub(super) fn schedule_sync(&mut self) {
        self.abort(&Lane::Auto);
        let enabled = self.settings.auto_sync && self.sync.configured;
        // Coalesce edits while the current request owns its library snapshot.
        self.auto_sync_pending = enabled && self.sync.running;
        if enabled && !self.sync.running {
            self.spawn(Lane::Auto, 0, |_| async {
                tokio::time::sleep(Duration::from_secs(3)).await;
                Ok(Completion::SyncDue)
            });
        }
    }

    pub(super) fn synchronize(&mut self, id: i64, mode: SyncMode) -> Result<()> {
        if self.sync.running {
            return Err(Error::Conflict);
        }
        let dav = WebDav::new(
            &self.vault.dav_url,
            &self.vault.dav_user,
            &self.vault.dav_password,
        )?;
        // A connection test does not send any of the pending changes.
        self.auto_sync_pending = mode == SyncMode::Test && self.jobs.contains_key(&Lane::Auto);
        self.abort(&Lane::Auto);
        self.sync.running = true;
        self.sync.message = "正在同步…".into();
        self.sync_changed();
        let local = self.library.payload(&self.device);
        let revision = self.revision;
        self.spawn(Lane::Sync, id, move |_| async move {
            Ok(Completion::Sync(
                dav.run(mode, local).await?,
                mode,
                revision,
            ))
        });
        Ok(())
    }

    fn download_directory(&self) -> PathBuf {
        if self.settings.download_dir.is_empty() {
            self.root.join("Downloads")
        } else {
            PathBuf::from(&self.settings.download_dir)
        }
    }
    fn start_download(&mut self, id: i64, track: Track) -> Result<()> {
        if self.jobs.contains_key(&Lane::Relocation) {
            return Err(Error::Invalid("正在迁移下载"));
        }
        validate_track(&track)?;
        let lane = Lane::Download(track.id.clone());
        if self.jobs.contains_key(&lane)
            || self
                .downloads
                .iter()
                .any(|d| d.track.id == track.id && download::offline(d, &self.root).is_some())
        {
            return Err(Error::Invalid("曲目已在下载列表中"));
        }
        let item = Download {
            track: track.clone(),
            status: Transfer::Downloading,
            ..Default::default()
        };
        self.db.save_download(&item)?;
        self.downloads.retain(|i| i.track.id != track.id);
        self.downloads.insert(0, item);
        self.downloads_changed();
        let dir = self.download_directory();
        let quality = self.settings.download_quality;
        let api = self.session.api.clone();
        self.spawn(lane, id, move |updates| async move {
            Ok(Completion::Download(
                download::fetch(api, track, quality, dir, |p| {
                    updates.send(Progress::Bytes(p))
                })
                .await?,
            ))
        });
        Ok(())
    }
    pub(super) fn transfer_state(&mut self, key: &str, status: Transfer) -> Result<()> {
        if let Some(item) = self.downloads.iter_mut().find(|d| d.track.id == key) {
            if item.status == Transfer::Complete {
                return Ok(());
            }
            item.status = status;
            self.db.save_download(item)?;
            self.downloads_changed();
        }
        Ok(())
    }
    fn delete_download(&mut self, key: &str) -> Result<()> {
        self.abort(&Lane::Relocation);
        self.abort(&Lane::Download(key.to_owned()));
        if let Some(item) = self.downloads.iter().find(|i| i.track.id == key) {
            // A migrated index is not permission to delete a legacy file.
            if self.db.managed_download(key)?
                && !item.directory.is_empty()
                && item.file_name.starts_with("bm-")
            {
                if let Some(path) = download::path(item, &self.root) {
                    if path.is_file() {
                        std::fs::remove_file(path)?;
                    }
                }
            }
        }
        self.db.remove_download(key)?;
        self.downloads.retain(|i| i.track.id != key);
        Ok(())
    }
    pub(super) fn clear_account_pages(&mut self) {
        self.abort(&Lane::Folder);
        self.abort(&Lane::FolderRead);
        self.abort(&Lane::FolderRefresh);
        self.abort(&Lane::PlaylistImport);
        for lane in [Lane::Catalog, Lane::Comments] {
            self.abort(&lane);
            let state = self.catalog_state(&lane);
            state.failed_at = None;
            if let Some(mut page) = state.page.take() {
                page.catalog.tracks.clear();
                page.catalog.details.clear();
                page.catalog.has_more = false;
                self.emit_page(&lane, page.catalog);
            }
        }
    }
    fn cancel(&mut self, request: i64) -> Result<()> {
        if request <= 0 {
            return Err(Error::Invalid("请求编号无效"));
        }
        let lanes: Vec<_> = self
            .jobs
            .iter()
            .filter(|(_, j)| j.request == request)
            .map(|(l, _)| l.clone())
            .collect();
        for lane in lanes {
            self.abort(&lane);
            match lane {
                Lane::Download(key) => self.transfer_state(&key, Transfer::Cancelled)?,
                Lane::Sync => {
                    self.auto_sync_pending = false;
                    self.finish_sync("同步已取消".into());
                }
                Lane::Login => {
                    self.session.login = Login::default();
                    self.emit(CoreEvent::Auth {
                        state: AuthState::default(),
                    });
                }
                Lane::Source => {
                    self.player.state.wants_play = false;
                    self.player.state.phase = Phase::Paused;
                    self.emit(CoreEvent::Playback {
                        state: self.player.state.clone(),
                    });
                }
                Lane::Lyrics => {
                    if self.lyrics.status == LyricsStatus::Loading {
                        self.lyrics.status = LyricsStatus::Empty;
                        self.emit(CoreEvent::Lyrics {
                            state: self.lyrics.clone(),
                        });
                    }
                }
                _ => {}
            }
        }
        Ok(())
    }
    pub(super) fn command(&mut self, id: i64, cmd: Command) -> Result<()> {
        use Command::*;
        match cmd {
            Snapshot => self.snapshot(),
            CheckRelease => {
                let api = self.session.api.clone();
                self.spawn(Lane::Release, id, move |_| async move {
                    Ok(Completion::Version(api.latest_release().await?))
                });
            }
            Cancel { request } => self.cancel(request)?,
            Background => {
                self.foreground = false;
                self.schedule_folders();
                self.db.save_player(&self.player)?;
            }
            Foreground => {
                self.foreground = true;
                self.schedule_folders();
                self.schedule_sync();
            }
            CatalogVisibility { visible } => {
                if self.catalog_visible != visible {
                    self.catalog_visible = visible;
                    self.schedule_folders();
                }
            }
            VaultFailed => {
                return Err(Error::Invalid("系统安全存储写入失败，凭据仅在本次运行有效"))
            }
            UseMusicFolder => {
                let mut settings = self.settings.clone();
                settings.download_dir =
                    self.root.join("OfflineMusic").to_string_lossy().to_string();
                self.command(id, SaveSettings { settings })?;
            }
            MoveDownloads => {
                if self
                    .jobs
                    .keys()
                    .any(|key| matches!(key, Lane::Download(_) | Lane::Relocation))
                {
                    return Err(Error::Invalid("请等待下载或迁移完成"));
                }
                let mut items = vec![];
                for item in &self.downloads {
                    if item.status == Transfer::Complete
                        && self.db.managed_download(&item.track.id)?
                    {
                        items.push(item.clone());
                    }
                }
                let root = self.root.clone();
                let dir = self.download_directory();
                self.spawn(Lane::Relocation, id, move |_| async move {
                    Ok(Completion::Moved(
                        download::relocate::Move::prepare(&root, &dir, items).await?,
                    ))
                });
            }
            SaveSettings { settings } => {
                if self.settings.download_dir != settings.download_dir
                    && self.jobs.contains_key(&Lane::Relocation)
                {
                    return Err(Error::Invalid("正在迁移下载"));
                }
                if !settings.download_dir.is_empty()
                    && !PathBuf::from(&settings.download_dir).is_absolute()
                {
                    return Err(Error::Invalid("请选择有效的下载目录"));
                }
                let load_lyrics = settings.show_lyrics
                    && !self.settings.show_lyrics
                    && self.player.current().is_some();
                let schedule = settings.auto_sync != self.settings.auto_sync;
                self.db.save("settings", &settings)?;
                self.settings = settings;
                self.emit(CoreEvent::Preferences {
                    settings: self.settings.clone(),
                });
                if load_lyrics {
                    self.prepare_lyrics(id, false)?;
                }
                if schedule {
                    self.schedule_sync();
                }
            }
            Play { .. }
            | PlayAll { .. }
            | Pause
            | Resume
            | Next
            | Previous
            | Seek { .. }
            | ToggleShuffle
            | CycleRepeat
            | SetVolume { .. }
            | ToggleMute
            | Enqueue { .. }
            | PlayNext { .. }
            | SelectItem { .. }
            | MoveItem { .. }
            | RemoveItems { .. }
            | ClearQueue
            | Feedback { .. } => {
                match &cmd {
                    Play { track } | Enqueue { track } | PlayNext { track } => {
                        validate_track(track)?
                    }
                    PlayAll { tracks, .. } => {
                        for t in tracks {
                            validate_track(t)?;
                        }
                    }
                    _ => {}
                }
                self.shuffle_changed |= matches!(cmd, ToggleShuffle);
                if matches!(
                    cmd,
                    Play { .. }
                        | PlayAll { .. }
                        | Next
                        | Previous
                        | ClearQueue
                        | SelectItem { .. }
                        | MoveItem { .. }
                        | RemoveItems { .. }
                        | Enqueue { .. }
                        | PlayNext { .. }
                ) {
                    self.abort(&Lane::Album);
                    self.abort(&Lane::FolderRead);
                }
                let expand =
                    matches!(&cmd,Play{track} if !track.bvid.is_empty() && track.id==track.bvid);
                let effects = self.player.apply(cmd)?;
                self.effects(id, effects)?;
                if expand && self.jobs.contains_key(&Lane::Source) {
                    let api = self.session.api.clone();
                    let instance = self.player.state.instance;
                    let bvid = self.player.current().ok_or(Error::Cancelled)?.bvid.clone();
                    self.spawn(Lane::Album, id, move |_| async move {
                        let data = api.get("/x/web-interface/view", &[("bvid", &bvid)]).await?;
                        Ok(Completion::Album(instance, discover::parts(&data)))
                    });
                }
            }
            SearchLyrics { .. }
            | SelectLyrics { .. }
            | Subtitles
            | SetOffset { .. }
            | RetryLyrics
            | SeekLine { .. }
            | ImportLyrics { .. } => self.lyric_command(id, cmd)?,
            RefreshCatalog => {
                let Some(page) = &self.catalog.page else {
                    return Err(Error::Invalid("尚未选择列表"));
                };
                let browse = Browse {
                    feed: page.catalog.feed,
                    query: page.catalog.query.clone(),
                };
                self.session.api.cache.clear();
                self.command(id, browse)?;
            }
            Browse { feed, query } => {
                if matches!(feed, Feed::Videos | Feed::Users) && !query.trim().is_empty() {
                    self.library.search(&query);
                    self.db.save("searches", &self.library.state.searches)?;
                    self.library_changed();
                }
                self.request_page(id, Lane::Catalog, feed, query, false)?;
            }
            LoadMore => {
                let page = self
                    .catalog
                    .page
                    .as_ref()
                    .ok_or(Error::Invalid("没有更多内容"))?;
                self.request_page(
                    id,
                    Lane::Catalog,
                    page.catalog.feed,
                    page.catalog.query.clone(),
                    true,
                )?;
            }
            CommentPage { query, append } => {
                self.request_page(
                    id,
                    Lane::Comments,
                    Feed::Comments,
                    query.trim().to_owned(),
                    append,
                )?;
            }
            ImportFolder { folder, playlist } => {
                let api = self.session.api.clone();
                if !self
                    .library
                    .state
                    .playlists
                    .iter()
                    .any(|p| p.id == playlist)
                {
                    return Err(Error::Invalid("歌单不存在"));
                }
                self.spawn(Lane::PlaylistImport, id, move |_| async move {
                    Ok(Completion::Folder(
                        api.folder_tracks(&folder).await?,
                        Some(playlist),
                    ))
                });
            }
            PlayFolder { folder } => {
                let api = self.session.api.clone();
                self.spawn(Lane::FolderRead, id, move |_| async move {
                    Ok(Completion::Folder(api.folder_tracks(&folder).await?, None))
                });
            }
            AddToFolder { folder, track } => {
                let api = self.session.api.clone();
                self.spawn(Lane::Folder, id, move |_| async move {
                    let aid = match track.aid {
                        Some(a) => a,
                        None => api::required(
                            &api.get("/x/web-interface/view", &[("bvid", &track.bvid)])
                                .await?["aid"],
                        )?,
                    };
                    api.favorite(&aid, &folder).await?;
                    Ok(Completion::Added)
                });
            }
            ClearRecent
            | ClearSearches
            | Favorite { .. }
            | CreatePlaylist { .. }
            | EditPlaylist { .. }
            | DeletePlaylist { .. }
            | AddTracks { .. }
            | RemoveTracks { .. } => {
                let sync = !matches!(cmd, ClearRecent | ClearSearches);
                let mut next = self.library.clone();
                next.apply(cmd, &now())?;
                self.db.save_library(&next, None)?;
                self.library = next;
                self.library_changed();
                if sync {
                    self.revision += 1;
                    self.schedule_sync();
                }
            }
            ImportLibrary { json } => {
                let imported = self.db.import(&json)?;
                if imported {
                    self.revision += 1;
                    self.library = self.db.library()?;
                    self.downloads = Self::read_downloads(&self.db, &self.root, false)?;
                    self.settings = self.db.read("settings")?;
                    if self.player.items.is_empty() {
                        self.player = self.db.player()?;
                        self.player.restore(false);
                    }
                    self.snapshot();
                    self.schedule_sync();
                }
                self.emit(CoreEvent::Notice {
                    message: if imported {
                        "导入完成"
                    } else {
                        "已导入过此文件"
                    }
                    .into(),
                });
            }
            ExportPlaylists => self.emit(CoreEvent::Exported {
                json: self.library.export()?,
            }),
            DownloadTrack { track } => self.start_download(id, track)?,
            RetryDownload { id: key } => {
                let track = self
                    .downloads
                    .iter()
                    .find(|i| i.track.id == key)
                    .ok_or(Error::Invalid("下载记录不存在"))?
                    .track
                    .clone();
                self.start_download(id, track)?;
            }
            CancelDownload { id: key } => {
                self.abort(&Lane::Download(key.clone()));
                self.transfer_state(&key, Transfer::Cancelled)?;
            }
            DeleteDownload { id: key } => {
                self.delete_download(&key)?;
                self.downloads_changed();
            }
            ClearDownloads => {
                let keys: Vec<_> = self.downloads.iter().map(|d| d.track.id.clone()).collect();
                let result = keys
                    .into_iter()
                    .try_for_each(|key| self.delete_download(&key));
                self.downloads_changed();
                result?;
            }
            LoginQr
            | BeginVerification
            | SendSms { .. }
            | LoginSms { .. }
            | LoginPassword { .. }
            | RefreshSession => {
                let session = Session {
                    api: self.session.api.isolated(),
                    login: self.session.login.clone(),
                };
                self.spawn(Lane::Login, id, move |u| async move {
                    Ok(Completion::Login(Box::new(
                        session
                            .perform(cmd, |state| u.send(Progress::Auth(state)))
                            .await?,
                    )))
                });
            }
            CompleteVerification {
                challenge,
                validate,
                seccode,
            } => {
                self.session.login.verify(challenge, validate, seccode)?;
                self.emit(CoreEvent::Auth {
                    state: self.session.login.state.clone(),
                });
            }
            Logout => {
                self.abort(&Lane::Login);
                self.clear_account_pages();
                self.session = Session {
                    api: self.session.api.guest(),
                    login: Login::default(),
                };
                self.persist_vault()?;
                self.emit(CoreEvent::Auth {
                    state: AuthState::default(),
                });
            }
            ConfigureDav {
                endpoint,
                username,
                password,
            } => {
                if self.sync.running {
                    return Err(Error::Conflict);
                }
                let clear = endpoint.is_empty() && username.is_empty() && password.is_empty();
                let endpoint = endpoint.trim().to_owned();
                let username = username.trim().to_owned();
                if !clear {
                    WebDav::new(&endpoint, &username, &password)?;
                }
                let same_account =
                    !clear && endpoint == self.sync.endpoint && username == self.sync.username;
                if !same_account && !self.sync.last_sync.is_empty() {
                    self.db.save("last_sync", &"")?;
                }
                self.vault.dav_url = endpoint.clone();
                self.vault.dav_user = username.clone();
                self.vault.dav_password = password;
                self.persist_vault()?;
                self.sync = SyncState {
                    configured: !clear,
                    endpoint,
                    username,
                    last_sync: if same_account {
                        self.sync.last_sync.clone()
                    } else {
                        String::new()
                    },
                    ..Default::default()
                };
                self.sync_changed();
                self.schedule_sync();
            }
            Synchronize { mode } => self.synchronize(id, mode)?,
        }
        Ok(())
    }
}
