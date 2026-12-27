use super::*;

impl App {
    pub(super) fn current_job(&self, lane: &Lane, generation: u64) -> bool {
        self.jobs
            .get(lane)
            .is_some_and(|j| j.generation == generation)
    }
    pub(super) fn busy(&self, lane: &Lane, id: i64, active: bool) {
        if id > 0 && lane.visible() {
            self.emit(CoreEvent::Busy {
                request: id,
                active,
            });
        }
    }
    pub(super) fn abort(&mut self, lane: &Lane) {
        if let Some(job) = self.jobs.remove(lane) {
            job.handle.abort();
            self.busy(lane, job.request, false);
        }
    }
    pub(super) fn spawn<F>(&mut self, lane: Lane, request: i64, task: impl FnOnce(Updates) -> F)
    where
        F: Future<Output = Result<Completion>> + Send + 'static,
    {
        self.abort(&lane);
        self.generation += 1;
        self.busy(&lane, request, true);
        let generation = self.generation;
        let sender = self.sender.clone();
        let f = task(Updates {
            sender: sender.clone(),
            lane: lane.clone(),
            generation,
        });
        let key = lane.clone();
        let handle = tokio::spawn(async move {
            let result = f.await;
            let _ = sender.send(Message::Done(key, generation, Box::new(result)));
        });
        self.jobs.insert(
            lane,
            Job {
                request,
                generation,
                handle,
            },
        );
    }
    pub(super) fn update(&mut self, lane: Lane, progress: Progress) {
        match progress {
            Progress::Auth(state) => {
                self.session.login.state = state.clone();
                self.emit(CoreEvent::Auth { state });
            }
            Progress::Bytes(progress) => {
                if let Lane::Download(id) = lane {
                    if let Some(d) = self.downloads.iter_mut().find(|d| d.track.id == id) {
                        d.progress = progress;
                    }
                    self.emit(CoreEvent::DownloadProgress { id, progress });
                }
            }
        }
    }
    pub(super) fn persist_vault(&mut self) -> Result<()> {
        self.vault.cookies = self.session.api.session();
        self.emit(CoreEvent::Vault {
            value: serde_json::to_string(&self.vault)?,
        });
        Ok(())
    }
    pub(super) fn finish_sync(&mut self, message: String) {
        self.sync.running = false;
        self.sync.message = message;
        self.sync_changed();
        if self.auto_sync_pending {
            self.schedule_sync();
        }
    }
    fn commit_sync(
        &mut self,
        payload: Option<Payload>,
        mode: SyncMode,
        revision: u64,
    ) -> Result<&'static str> {
        let Some(remote) = payload else {
            return Ok("连接成功");
        };
        // Never discard edits made after a force-download was confirmed.
        if mode == SyncMode::Download && revision != self.revision {
            return Err(Error::Conflict);
        }
        let mut next = self.library.clone();
        if mode == SyncMode::Download {
            next.replace(remote);
        } else if mode == SyncMode::Merge {
            next.replace(next.payload(&self.device).merge(&remote)?);
        }
        let stamp = now();
        self.db.save_library(&next, Some(&stamp))?;
        self.library = next;
        self.library_changed();
        self.sync.last_sync = stamp;
        Ok("同步完成")
    }
    pub(super) fn finish(&mut self, lane: Lane, id: i64, result: Result<Completion>) -> Result<()> {
        let outcome = match result {
            Ok(o) => o,
            Err(error) => {
                match lane {
                    Lane::Album | Lane::Metadata => return Ok(()),
                    Lane::Catalog | Lane::Comments => {
                        self.catalog_state(&lane).failed_at = Some(tokio::time::Instant::now());
                    }
                    Lane::Source => {
                        let effects = self.player.fault(self.player.state.instance);
                        return self.effects(id, effects);
                    }
                    Lane::Lyrics => {
                        if self.lyrics.status == LyricsStatus::Loading {
                            self.lyrics.status = LyricsStatus::Failed;
                            self.emit(CoreEvent::Lyrics {
                                state: self.lyrics.clone(),
                            });
                            return Ok(());
                        }
                    }
                    Lane::Download(track) => self.transfer_state(&track, Transfer::Failed)?,
                    Lane::Sync => self.finish_sync(error.to_string()),
                    Lane::Login => {
                        if matches!(
                            self.session.login.state.phase,
                            LoginPhase::Waiting | LoginPhase::Scanned
                        ) {
                            self.session.login = Login::default();
                            self.emit(CoreEvent::Auth {
                                state: AuthState::default(),
                            });
                        }
                    }
                    _ => {}
                }
                return Err(error);
            }
        };
        match outcome {
            Completion::Folder(tracks, playlist) => {
                if let Some(playlist) = playlist {
                    self.command(
                        id,
                        Command::AddTracks {
                            id: playlist,
                            tracks,
                        },
                    )?;
                    self.emit(CoreEvent::Notice {
                        message: "已导入收藏夹".into(),
                    });
                } else {
                    self.command(id, Command::PlayAll { tracks, index: 0 })?;
                }
            }
            Completion::Album(instance, tracks) => {
                let effects = self.player.album(instance, tracks);
                if !effects.is_empty() {
                    self.effects(id, effects)?;
                    self.prepare_lyrics(id, false)?;
                    self.start_metadata(id);
                }
            }
            Completion::Metadata(instance, track) => {
                let effects = self.player.metadata(instance, track);
                self.effects(id, effects)?;
            }
            Completion::Source(mut src) => {
                #[cfg(all(debug_assertions, feature = "test-transport"))]
                if let Some(root) = &self.session.api.fixture_root {
                    if src.url == "https://media.bilivideo.com/tone.wav" {
                        src.url = url::Url::from_file_path(root.join("Downloads/track_a.wav"))
                            .map_err(|_| Error::Playback)?
                            .to_string();
                    }
                }
                if let Some(now) = self.player.current() {
                    if now.id != src.track.id
                        && now.bvid == src.track.bvid
                        && now.cid == src.track.cid
                    {
                        src.track = now.clone();
                    }
                }
                let instance = self.player.state.instance;
                let effects = self.player.resolved(instance, src.track, src.url, src.mime);
                if !effects.is_empty() {
                    self.emit(CoreEvent::SourceResolved {
                        instance,
                        timing: src.timing,
                    });
                }
                self.effects(id, effects)?;
                self.start_metadata(id);
            }
            Completion::Candidates(items) => {
                self.emit(CoreEvent::Candidates {
                    items: items.iter().map(|o| o.candidate.clone()).collect(),
                });
                self.candidates = items;
            }
            Completion::Lyrics(state, manual) => self.install_lyrics(state, Some(manual))?,
            Completion::Catalog(page, append) => {
                let state = self.catalog_state(&lane);
                let current = if append {
                    let previous = state.page.as_mut().ok_or(Error::Cancelled)?;
                    previous.append(page)?;
                    previous
                } else {
                    state.page.insert(page)
                };
                state.failed_at = None;
                let page = current.catalog.clone();
                self.emit_page(&lane, page);
                if lane != Lane::Comments {
                    self.schedule_folders();
                }
            }
            Completion::Login(mut session) => {
                let auth = &session.login.state;
                if auth.phase == LoginPhase::Guest
                    || (auth.phase == LoginPhase::SignedIn
                        && self
                            .session
                            .api
                            .cookie("DedeUserID")
                            .is_some_and(|mid| mid != auth.mid))
                {
                    self.clear_account_pages();
                }
                if auth.phase == LoginPhase::Guest {
                    session.api = session.api.guest();
                }
                self.session = *session;
                self.persist_vault()?;
                self.emit(CoreEvent::Auth {
                    state: self.session.login.state.clone(),
                });
            }
            Completion::Added => self.emit(CoreEvent::Notice {
                message: "已加入 B 站收藏夹".into(),
            }),
            Completion::Version(info) => {
                self.version = info.clone();
                self.emit(CoreEvent::Version { info });
            }
            Completion::Moved(plan) => {
                let (count, retained) = plan.commit(&self.db)?;
                self.downloads = Self::read_downloads(&self.db, &self.root, false)?;
                self.downloads_changed();
                let detail = if retained == 0 {
                    String::new()
                } else {
                    format!("，保留了 {retained} 个占用中的副本")
                };
                self.emit(CoreEvent::Notice {
                    message: format!("已迁移 {count} 首{detail}"),
                });
            }
            Completion::Download(item) => {
                self.db.save_download(&item)?;
                self.downloads.retain(|d| d.track.id != item.track.id);
                self.downloads.insert(0, item);
                self.downloads_changed();
            }
            Completion::SyncDue => self.synchronize(0, SyncMode::Merge)?,
            Completion::Sync(payload, mode, revision) => {
                let outcome = self.commit_sync(payload, mode, revision);
                self.finish_sync(match &outcome {
                    Ok(status) => status.to_string(),
                    Err(error) => error.to_string(),
                });
                outcome?;
            }
        }
        Ok(())
    }
}
