use super::*;
use lyrics::{
    providers::{bilibili, qqmusic},
    service, timeline,
};

// Legacy imports may reuse a library id for a different part. Only Bilibili
// subtitles are CID-specific. Do not discard imported lyrics or QQ matches.
fn cached_lyrics_match(track: &Track, lyrics: &LyricsState) -> bool {
    if lyrics.source != Some(LyricsSource::Subtitle) {
        return true;
    }
    let Some(cid) = track.known_cid() else {
        return matches!(track.requested_page(), Ok(None));
    };
    let selected = lyrics.selected.as_deref().unwrap_or_default();
    selected.starts_with(&format!("sub:{cid}:"))
        || selected.starts_with(&format!(
            "bili-subtitle-v2:{}:{cid}:",
            track.playable_bvid()
        ))
}

impl App {
    pub(super) fn start_metadata(&mut self, id: i64) {
        let Some(track) = self
            .player
            .current()
            .cloned()
            .filter(|t| !t.bvid.is_empty())
        else {
            return;
        };
        let api = self.session.api.clone();
        let instance = self.player.state.instance;
        self.spawn(Lane::Metadata, id, move |_| async move {
            Ok(Completion::Metadata(
                instance,
                discover::metadata::lookup(&api, track).await?,
            ))
        });
    }
    pub(super) fn effects(&mut self, id: i64, effects: Vec<Effect>) -> Result<()> {
        let mut save = false;
        let mut queue_changed = false;
        for effect in effects {
            match effect {
                Effect::Emit(CoreEvent::Position {
                    instance,
                    position_ms,
                    duration_ms,
                }) => {
                    self.emit(CoreEvent::Position {
                        instance,
                        position_ms,
                        duration_ms,
                    });
                    self.line(position_ms);
                    if position_ms.abs_diff(self.checkpoint) >= 5000 {
                        self.db.save("checkpoint", &(instance, position_ms))?;
                        self.checkpoint = position_ms;
                    }
                }
                Effect::Emit(event) => {
                    match &event {
                        CoreEvent::Playback { state } => {
                            save = true;
                            if state.current.is_none() {
                                self.abort(&Lane::Source);
                                self.abort(&Lane::Album);
                                self.abort(&Lane::Metadata);
                                self.reset_lyrics();
                                self.emit(CoreEvent::Lyrics {
                                    state: self.lyrics.clone(),
                                });
                            }
                            self.emit(event);
                            self.line(self.player.state.position_ms);
                            continue;
                        }
                        CoreEvent::Queue { .. } => queue_changed = true,
                        _ => {}
                    }
                    self.emit(event);
                }
                Effect::Started(track) => {
                    if self.library.state.recent.first() != Some(&track) {
                        self.library.remember(track);
                        self.db.save("recent", &self.library.state.recent)?;
                        self.library_changed();
                    }
                }
                Effect::Resolve {
                    instance,
                    track,
                    refresh,
                } => {
                    self.abort(&Lane::Source);
                    self.abort(&Lane::Metadata);
                    self.abort(&Lane::Album);
                    if !refresh || self.lyrics.track_id != track.id {
                        self.prepare_lyrics(id, false)?;
                    }
                    if let Some((url, mime)) = self
                        .downloads
                        .iter()
                        .find(|d| d.track.id == track.id && !refresh)
                        .and_then(|d| {
                            download::offline(d, &self.root)
                                .map(|url| (url, d.audio_mime_type.clone()))
                        })
                    {
                        let load = self.player.resolved(instance, track, url, mime);
                        for effect in load {
                            if let Effect::Emit(event) = effect {
                                self.emit(event);
                            }
                        }
                    } else {
                        let api = self.session.api.clone();
                        let quality = self.settings.play_quality;
                        self.spawn(Lane::Source, id, move |_| async move {
                            if refresh {
                                tokio::time::sleep(Duration::from_millis(300)).await;
                            }
                            Ok(Completion::Source(api.resolve(track, quality).await?))
                        });
                    }
                }
                Effect::Exhausted => self.emit(CoreEvent::Failed {
                    request: id,
                    error: Error::Playback.into(),
                }),
            }
        }
        if queue_changed || self.shuffle_changed {
            self.db.save_player(&self.player)?;
            self.shuffle_changed = false;
        } else if save {
            self.db.save_transport(&self.player.state)?;
        }
        if queue_changed || save {
            self.checkpoint = self.player.state.position_ms;
        }
        Ok(())
    }

    fn reset_lyrics(&mut self) {
        self.abort(&Lane::Lyrics);
        self.abort(&Lane::Candidates);
        self.timeline_version = self.timeline_version.wrapping_add(1);
        if let Some(timer) = self.boundary.take() {
            timer.abort();
        }
        self.candidates.clear();
        self.emit(CoreEvent::Candidates { items: vec![] });
        self.lyrics = LyricsState::default();
    }

    pub(super) fn prepare_lyrics(&mut self, id: i64, force: bool) -> Result<()> {
        let t = self
            .player
            .current()
            .ok_or(Error::Invalid("请先选择一首歌"))?
            .clone();
        self.reset_lyrics();
        if !force {
            if let Some(state) = self
                .db
                .lyrics(&t.id, chrono::Utc::now().timestamp())?
                .filter(|state| cached_lyrics_match(&t, state))
            {
                return self.install_lyrics(state, None);
            }
        }
        self.lyrics = LyricsState {
            track_id: t.id.clone(),
            status: if self.settings.show_lyrics || force {
                LyricsStatus::Loading
            } else {
                LyricsStatus::Empty
            },
            offset_ms: self.db.offset(&t.id)?,
            ..Default::default()
        };
        self.emit(CoreEvent::Lyrics {
            state: self.lyrics.clone(),
        });
        if self.settings.show_lyrics || force {
            let api = self.session.api.clone();
            self.spawn(Lane::Lyrics, id, move |_| async move {
                Ok(Completion::Lyrics(service::auto(&api, &t).await?, false))
            });
        }
        Ok(())
    }
    pub(super) fn install_lyrics(
        &mut self,
        mut state: LyricsState,
        manual: Option<bool>,
    ) -> Result<()> {
        let track = self.player.current().ok_or(Error::Cancelled)?;
        state.track_id = track.id.clone();
        state.offset_ms = self.db.offset(&track.id)?;
        state.active_index = timeline::index(&state, self.player.state.position_ms);
        if let Some(user) = manual {
            if user && state.status == LyricsStatus::Missing {
                return Err(Error::Invalid("歌词为空"));
            }
            self.db
                .save_lyrics(&state, user, chrono::Utc::now().timestamp())?;
        }
        self.lyrics = state;
        self.emit(CoreEvent::Lyrics {
            state: self.lyrics.clone(),
        });
        self.line(self.player.state.position_ms);
        Ok(())
    }
    pub(super) fn line(&mut self, position: i64) {
        self.timeline_version = self.timeline_version.wrapping_add(1);
        if let Some(timer) = self.boundary.take() {
            timer.abort();
        }
        if !self.lyrics.synced
            || self
                .player
                .current()
                .is_none_or(|t| t.id != self.lyrics.track_id)
        {
            return;
        }
        let instance = self.player.state.instance;
        let index = timeline::index(&self.lyrics, position);
        if self.lyrics.active_index != index {
            self.lyrics.active_index = index;
            self.emit(CoreEvent::Line { instance, index });
        }
        if self.player.state.phase == Phase::Playing {
            if let Some(target) = timeline::next_boundary(&self.lyrics, position) {
                // The next actual audio sample corrects this estimate after a stall.
                if target > position && target.saturating_sub(self.player.state.position_ms) <= 300
                {
                    let tx = self.sender.clone();
                    let version = self.timeline_version;
                    self.boundary = Some(tokio::spawn(async move {
                        tokio::time::sleep(Duration::from_millis((target - position) as u64)).await;
                        let _ = tx.send(Message::Boundary(instance, version, target));
                    }));
                }
            }
        }
    }
    pub(super) fn lyric_command(&mut self, id: i64, cmd: Command) -> Result<()> {
        let t = self
            .player
            .current()
            .ok_or(Error::Invalid("请先选择一首歌"))?
            .clone();
        let api = self.session.api.clone();
        match cmd {
            Command::SearchLyrics { query } => {
                self.spawn(Lane::Candidates, id, move |_| async move {
                    Ok(Completion::Candidates(qqmusic::search(&api, &query).await?))
                })
            }
            Command::Subtitles => self.spawn(Lane::Candidates, id, move |_| async move {
                Ok(Completion::Candidates(bilibili::options(&api, &t).await?))
            }),
            Command::SelectLyrics { id: key } => {
                let item = self
                    .candidates
                    .iter()
                    .find(|o| o.candidate.id == key)
                    .cloned()
                    .ok_or(Error::Invalid("歌词候选已过期"))?;
                self.spawn(Lane::Lyrics, id, move |_| async move {
                    let state = service::load(&api, &item).await?;
                    if state.status == LyricsStatus::Missing {
                        return Err(Error::Invalid("歌词为空"));
                    }
                    Ok(Completion::Lyrics(state, true))
                });
            }
            Command::RetryLyrics => {
                self.session.api.cache.clear();
                self.prepare_lyrics(id, true)?;
            }
            Command::ImportLyrics { text } => {
                let mut state = lyrics::parser::parse(&text)?;
                state.source = Some(LyricsSource::Imported);
                self.install_lyrics(state, Some(true))?;
                self.abort(&Lane::Lyrics);
            }
            Command::SetOffset { offset_ms } => {
                let offset_ms = offset_ms.clamp(-600_000, 600_000);
                self.db.set_offset(&t.id, offset_ms)?;
                self.lyrics.offset_ms = offset_ms;
                self.emit(CoreEvent::Offset { offset_ms });
                self.line(self.player.state.position_ms);
            }
            Command::SeekLine { index } => {
                let position_ms = timeline::seek(&self.lyrics, index)
                    .ok_or(Error::Invalid("此行没有时间信息"))?;
                let e = self.player.apply(Command::Seek { position_ms })?;
                self.effects(id, e)?;
            }
            _ => return Err(Error::Invalid("不是歌词命令")),
        }
        Ok(())
    }
}
