//! Reducer for the sole logical playback queue. Native callbacks carry the instance
//! captured when an item was loaded, including on retries of the same song.
use crate::*;
use rand::{seq::SliceRandom, thread_rng};
use serde::{Deserialize, Serialize};

pub mod source;

#[derive(Debug, Default, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct Player {
    pub state: PlaybackState,
    pub items: Vec<QueueItem>,
    order: Vec<i64>,
    next_key: i64,
    #[serde(skip)]
    retries: u8,
    #[serde(skip)]
    prepared: bool,
    #[serde(skip)]
    interrupted: bool,
}

#[derive(Debug, PartialEq)]
pub enum Effect {
    Resolve {
        instance: i64,
        track: Track,
        refresh: bool,
    },
    Emit(CoreEvent),
    Started(Track),
    Exhausted,
}

impl Default for PlaybackState {
    fn default() -> Self {
        Self {
            instance: 0,
            current: None,
            phase: Phase::Idle,
            position_ms: 0,
            duration_ms: 0,
            volume: 0.8,
            muted: false,
            repeat_mode: RepeatMode::None,
            shuffled: false,
            wants_play: false,
        }
    }
}

impl Player {
    fn item(&mut self, track: Track) -> QueueItem {
        self.next_key += 1;
        QueueItem {
            key: self.next_key,
            track,
        }
    }

    pub fn current(&self) -> Option<&Track> {
        self.state.current.as_ref().map(|i| &i.track)
    }
    fn key(&self) -> Option<i64> {
        self.state.current.as_ref().map(|i| i.key)
    }

    pub(crate) fn rebuild_order(&mut self) {
        self.order = self.items.iter().map(|i| i.key).collect();
        if self.state.shuffled {
            self.order.shuffle(&mut thread_rng());
            if let Some(index) = self.order.iter().position(|k| Some(*k) == self.key()) {
                self.order.swap(0, index);
            }
        }
    }

    pub fn queue(&self) -> CoreEvent {
        CoreEvent::Queue {
            items: self.items.clone(),
        }
    }
    fn state_effect(&self) -> Effect {
        Effect::Emit(CoreEvent::Playback {
            state: self.state.clone(),
        })
    }
    fn action(&self, op: AudioOp) -> AudioAction {
        let s = &self.state;
        AudioAction {
            instance: s.instance,
            op,
            source: String::new(),
            referer: String::new(),
            mime: String::new(),
            position_ms: s.position_ms,
            volume: if s.muted { 0.0 } else { s.volume },
            autoplay: s.wants_play,
        }
    }
    fn audio(&self, op: AudioOp) -> Effect {
        Effect::Emit(CoreEvent::Audio {
            action: self.action(op),
        })
    }

    /// Return the existing load's Stop before changing IDs so adapters can retire their observers.
    fn load(
        &mut self,
        item: QueueItem,
        position: i64,
        autoplay: bool,
        refresh: bool,
    ) -> Vec<Effect> {
        let mut out = vec![];
        if self.state.instance > 0 {
            out.push(self.audio(AudioOp::Stop));
        }
        if !refresh {
            self.retries = 0;
        }
        self.prepared = false;
        self.interrupted = false;
        let s = &mut self.state;
        s.instance += 1;
        s.position_ms = position.max(0);
        s.duration_ms = (item.track.duration.max(0.0) * 1000.0) as i64;
        s.phase = Phase::Loading;
        s.wants_play = autoplay;
        s.current = Some(item.clone());
        out.push(self.state_effect());
        out.push(Effect::Resolve {
            instance: self.state.instance,
            track: item.track,
            refresh,
        });
        out
    }

    fn select(&mut self, key: i64) -> Result<Vec<Effect>> {
        let item = self
            .items
            .iter()
            .find(|i| i.key == key)
            .cloned()
            .ok_or(Error::Invalid("队列条目不存在"))?;
        Ok(self.load(item, 0, true, false))
    }
    fn stop(&mut self) -> Vec<Effect> {
        let stop = self.audio(AudioOp::Stop);
        let s = &mut self.state;
        s.instance += 1;
        s.current = None;
        s.position_ms = 0;
        s.duration_ms = 0;
        s.phase = Phase::Idle;
        s.wants_play = false;
        self.prepared = false;
        vec![stop, self.state_effect()]
    }

    fn step(&mut self, previous: bool, ended: bool) -> Result<Vec<Effect>> {
        let n = self.order.len();
        if n == 0 {
            return Ok(vec![]);
        }
        let pos = self.order.iter().position(|key| Some(*key) == self.key());
        let index = match pos {
            None => 0,
            Some(i) if ended && self.state.repeat_mode == RepeatMode::One => i,
            Some(i) if previous => (i + n - 1) % n,
            Some(i) if ended && i + 1 == n && self.state.repeat_mode == RepeatMode::None => {
                self.state.phase = Phase::Ended;
                self.state.wants_play = false;
                self.prepared = false;
                return Ok(vec![self.state_effect()]);
            }
            Some(i) => (i + 1) % n,
        };
        self.select(self.order[index])
    }

    fn insert(&mut self, track: Track, next: bool) {
        let item = self.item(track);
        let at = if next {
            self.items
                .iter()
                .position(|x| Some(x.key) == self.key())
                .map_or(0, |i| i + 1)
        } else {
            self.items.len()
        };
        let play_at = if next {
            self.order
                .iter()
                .position(|x| Some(*x) == self.key())
                .map_or(0, |i| i + 1)
        } else {
            self.order.len()
        };
        self.order.insert(play_at, item.key);
        self.items.insert(at, item);
    }

    fn remove(&mut self, keys: &[i64]) -> Result<Vec<Effect>> {
        let deleted: std::collections::HashSet<_> = keys.iter().copied().collect();
        let lost = self.key().is_some_and(|k| deleted.contains(&k));
        let successor = self
            .order
            .iter()
            .skip_while(|k| Some(**k) != self.key())
            .find(|k| !deleted.contains(k))
            .copied();
        self.items.retain(|i| !deleted.contains(&i.key));
        self.order.retain(|k| !deleted.contains(k));
        let mut out = vec![Effect::Emit(self.queue())];
        if lost {
            if let Some(key) = successor.or_else(|| self.order.first().copied()) {
                let keep_playing = self.state.wants_play;
                let item = self.items.iter().find(|i| i.key == key).unwrap().clone();
                out.extend(self.load(item, 0, keep_playing, false));
            } else {
                out.extend(self.stop());
            }
        }
        Ok(out)
    }

    pub fn restore(&mut self, autoplay: bool) -> Vec<Effect> {
        // Preserve the rest of a shuffled session on relaunch. A migrated
        // snapshot may have no order, and a corrupt permutation is rebuilt.
        let keys: std::collections::HashSet<_> = self.items.iter().map(|item| item.key).collect();
        if !self.state.shuffled
            || self.order.len() != self.items.len()
            || self
                .order
                .iter()
                .copied()
                .collect::<std::collections::HashSet<_>>()
                != keys
        {
            self.rebuild_order();
        }
        self.next_key = self
            .items
            .iter()
            .map(|i| i.key)
            .max()
            .unwrap_or_default()
            .max(self.next_key);
        let Some(item) = self.state.current.clone() else {
            return vec![];
        };
        let play = autoplay && self.state.wants_play;
        if !play {
            self.state.wants_play = false;
            self.state.phase = Phase::Paused;
            self.prepared = false;
            return vec![self.state_effect()];
        }
        self.load(item, self.state.position_ms, true, false)
    }

    pub fn from_legacy(queue: Vec<Track>, current: Option<Track>, index: i32) -> Self {
        let mut p = Self::default();
        for t in queue {
            p.insert(t, false);
        }
        let selected = p
            .items
            .get(index as usize)
            .filter(|i| current.as_ref().is_none_or(|t| i.track.id == t.id))
            .cloned();
        p.state.current = selected.or_else(|| {
            current.map(|t| {
                if let Some(item) = p.items.iter().find(|i| i.track.id == t.id) {
                    return item.clone();
                }
                p.insert(t, false);
                p.items.last().unwrap().clone()
            })
        });
        p
    }

    /// The decoder is already loading the same cid. Keep its token, position,
    /// and queue key while expanding the video into its legacy page IDs.
    pub fn album(&mut self, instance: i64, pages: Vec<Track>) -> Vec<Effect> {
        let Some(active) = self.state.current.clone() else {
            return vec![];
        };
        if instance != self.state.instance
            || pages.len() < 2
            || pages
                .iter()
                .any(|p| p.bvid != active.track.bvid || p.cid.is_none())
        {
            return vec![];
        }
        // Album expansion may finish before the audio job resolves a CID.
        // Select the requested page in either completion order.
        let index = match active.track.known_cid() {
            Some(cid) => pages.iter().position(|p| p.cid.as_deref() == Some(cid)),
            None => match active.track.requested_page() {
                Ok(requested) => pages.iter().position(|p| {
                    p.requested_page()
                        .is_ok_and(|n| n.unwrap_or(1) == requested.unwrap_or(1))
                }),
                Err(_) => None,
            },
        };
        let Some(index) = index else {
            return vec![];
        };
        let mut items = Vec::with_capacity(pages.len());
        for (i, mut track) in pages.into_iter().enumerate() {
            if track.cover_url.is_empty() {
                track.cover_url = active.track.cover_url.clone();
            }
            if track.artist.is_empty() {
                track.artist = active.track.artist.clone();
            }
            items.push(if i == index {
                QueueItem {
                    key: active.key,
                    track,
                }
            } else {
                self.item(track)
            });
        }
        self.state.current = Some(items[index].clone());
        if items[index].track.duration > 0.0 {
            self.state.duration_ms = (items[index].track.duration * 1000.).round() as i64;
        }
        self.items = items;
        self.rebuild_order();
        vec![Effect::Emit(self.queue()), self.state_effect()]
    }

    pub fn metadata(&mut self, instance: i64, track: Track) -> Vec<Effect> {
        let Some(active) = self.state.current.as_mut() else {
            return vec![];
        };
        if instance != self.state.instance
            || active.track.id != track.id
            || active.track.cid != track.cid
            || active.track == track
        {
            return vec![];
        }
        active.track = track;
        if let Some(item) = self.items.iter_mut().find(|i| i.key == active.key) {
            item.track = active.track.clone();
        }
        vec![Effect::Emit(self.queue()), self.state_effect()]
    }

    /// Enriched video metadata must never change a library identity.
    pub fn resolved(
        &mut self,
        instance: i64,
        track: Track,
        source: String,
        mime: String,
    ) -> Vec<Effect> {
        if !self.loading(instance) || self.current().is_none_or(|t| t.id != track.id) {
            return vec![];
        }
        let Some(item) = self.state.current.as_mut() else {
            return vec![];
        };
        let mut out = vec![];
        if item.track != track {
            item.track = track;
            if let Some(i) = self.items.iter_mut().find(|i| i.key == item.key) {
                i.track = item.track.clone();
            }
            self.state.duration_ms = (item.track.duration * 1000.0) as i64;
            out.push(Effect::Emit(self.queue()));
            out.push(self.state_effect());
        }
        let mut action = self.action(AudioOp::Load);
        if source.starts_with("https://") {
            action.referer = crate::network::REFERER.to_owned();
        }
        action.source = source;
        action.mime = mime;
        out.push(Effect::Emit(CoreEvent::Audio { action }));
        out
    }
    pub fn loading(&self, id: i64) -> bool {
        self.state.instance == id && self.state.phase == Phase::Loading
    }
    pub fn fault(&mut self, instance: i64) -> Vec<Effect> {
        if instance != self.state.instance
            || matches!(self.state.phase, Phase::Ended | Phase::Failed | Phase::Idle)
        {
            return vec![];
        }
        if self.retries < 2 {
            if let Some(item) = self.state.current.clone() {
                self.retries += 1;
                return self.load(item, self.state.position_ms, self.state.wants_play, true);
            }
        }
        self.prepared = false;
        self.state.phase = Phase::Failed;
        self.state.wants_play = false;
        vec![
            self.audio(AudioOp::Stop),
            self.state_effect(),
            Effect::Exhausted,
        ]
    }
    fn feedback(&mut self, instance: i64, signal: AudioSignal, value: i64) -> Result<Vec<Effect>> {
        if self.state.instance != instance
            || self.current().is_none()
            || matches!(self.state.phase, Phase::Failed | Phase::Ended)
        {
            return Ok(vec![]);
        }
        let mut out = vec![];
        match signal {
            AudioSignal::Failed => return Ok(self.fault(instance)),
            AudioSignal::Ready => {
                if self.prepared {
                    return Ok(vec![]);
                }
                self.prepared = true;
                self.state.phase = if self.state.wants_play {
                    Phase::Ready
                } else {
                    Phase::Paused
                };
                if self.state.position_ms > 0 {
                    out.push(self.audio(AudioOp::Seek));
                }
                if self.state.wants_play {
                    out.push(self.audio(AudioOp::Play));
                }
            }
            AudioSignal::Playing => {
                if !self.state.wants_play {
                    return Ok(vec![self.audio(AudioOp::Pause)]);
                }
                if self.state.phase == Phase::Playing {
                    return Ok(vec![]);
                }
                self.prepared = true;
                self.state.phase = Phase::Playing;
                if let Some(t) = self.current() {
                    out.push(Effect::Started(t.clone()));
                }
            }
            AudioSignal::Paused => {
                // Resume may be queued before the engine acknowledges our last
                // Pause. Do not turn that delayed acknowledgement into a new pause.
                if !self.prepared
                    || self.state.phase == Phase::Paused
                    || self.state.phase == Phase::Buffering && self.state.wants_play
                {
                    return Ok(vec![]);
                }
                self.state.phase = Phase::Paused;
                self.state.wants_play = false;
            }
            AudioSignal::Interrupted => {
                self.interrupted |= self.state.wants_play;
                self.state.wants_play = false;
                if self.prepared {
                    self.state.phase = Phase::Paused;
                }
                out.push(self.audio(AudioOp::Pause));
            }
            AudioSignal::ResumeAllowed => {
                if !self.interrupted {
                    return Ok(vec![]);
                }
                self.interrupted = false;
                return self.apply(Command::Resume);
            }
            AudioSignal::Buffering => {
                if !self.prepared || !self.state.wants_play {
                    return Ok(vec![]);
                }
                self.state.phase = Phase::Buffering;
            }
            AudioSignal::Duration => {
                if value <= 0 || value == self.state.duration_ms {
                    return Ok(vec![]);
                }
                self.state.duration_ms = value;
            }
            AudioSignal::Position => {
                if !self.prepared || value < 0 || value == self.state.position_ms {
                    return Ok(vec![]);
                }
                self.state.position_ms = self.clamp(value);
                return Ok(vec![Effect::Emit(CoreEvent::Position {
                    instance,
                    position_ms: self.state.position_ms,
                    duration_ms: self.state.duration_ms,
                })]);
            }
            AudioSignal::Ended => {
                // A queued end callback must not restart playback on the
                // speaker after an interruption or an explicit pause.
                if !self.prepared || !self.state.wants_play {
                    return Ok(vec![]);
                }
                return self.step(false, true);
            }
        }
        out.push(self.state_effect());
        Ok(out)
    }

    fn clamp(&self, v: i64) -> i64 {
        if self.state.duration_ms > 0 {
            v.clamp(0, self.state.duration_ms)
        } else {
            v.max(0)
        }
    }

    pub fn apply(&mut self, cmd: Command) -> Result<Vec<Effect>> {
        use Command::*;
        let mut out = vec![];
        match cmd {
            Play { track } => {
                let key = self
                    .items
                    .iter()
                    .find(|i| i.track.id == track.id)
                    .map(|i| i.key);
                self.items.retain(|i| i.track.id != track.id);
                let item = if let Some(key) = key {
                    QueueItem { key, track }
                } else {
                    self.item(track)
                };
                let key = item.key;
                self.items.insert(0, item);
                out.push(Effect::Emit(self.queue()));
                out.extend(self.select(key)?);
                self.rebuild_order();
                return Ok(out);
            }
            PlayAll { tracks, index } => {
                if tracks.get(index as usize).is_none() {
                    return Err(Error::Invalid("曲目索引无效"));
                }
                self.items = tracks.into_iter().map(|t| self.item(t)).collect();
                let key = self.items[index as usize].key;
                out.push(Effect::Emit(self.queue()));
                out.extend(self.select(key)?);
                self.rebuild_order();
                return Ok(out);
            }
            SelectItem { key } => return self.select(key),
            Next => return self.step(false, false),
            Previous => return self.step(true, false),
            Pause => {
                self.interrupted = false;
                self.state.wants_play = false;
                if self.prepared {
                    self.state.phase = Phase::Paused;
                    out.push(self.audio(AudioOp::Pause));
                }
            }
            Resume => {
                self.interrupted = false;
                let Some(item) = self.state.current.clone() else {
                    return self.step(false, false);
                };
                self.state.wants_play = true;
                if self.prepared {
                    out.push(self.audio(AudioOp::Play));
                } else if self.state.phase != Phase::Loading {
                    let position = if self.state.phase == Phase::Ended {
                        0
                    } else {
                        self.state.position_ms
                    };
                    return Ok(self.load(item, position, true, false));
                }
            }
            Seek { position_ms } => {
                self.state.position_ms = self.clamp(position_ms);
                if self.prepared {
                    out.push(self.audio(AudioOp::Seek));
                }
            }
            ToggleShuffle => {
                self.state.shuffled = !self.state.shuffled;
                self.rebuild_order();
            }
            CycleRepeat => {
                self.state.repeat_mode = match self.state.repeat_mode {
                    RepeatMode::None => RepeatMode::All,
                    RepeatMode::All => RepeatMode::One,
                    RepeatMode::One => RepeatMode::None,
                }
            }
            SetVolume { volume } => {
                if !volume.is_finite() {
                    return Err(Error::Invalid("音量无效"));
                }
                self.state.volume = volume.clamp(0., 1.);
                self.state.muted = false;
                out.push(self.audio(AudioOp::Volume));
            }
            ToggleMute => {
                self.state.muted = !self.state.muted;
                out.push(self.audio(AudioOp::Volume));
            }
            Enqueue { track } => {
                self.insert(track, false);
                return Ok(vec![Effect::Emit(self.queue())]);
            }
            PlayNext { track } => {
                self.insert(track, true);
                return Ok(vec![Effect::Emit(self.queue())]);
            }
            MoveItem { key, to } => {
                let from = self
                    .items
                    .iter()
                    .position(|i| i.key == key)
                    .ok_or(Error::Invalid("队列条目不存在"))?;
                if to < 0 || to as usize >= self.items.len() {
                    return Err(Error::Invalid("队列位置无效"));
                }
                let item = self.items.remove(from);
                self.items.insert(to as usize, item);
                if !self.state.shuffled {
                    self.rebuild_order();
                }
                return Ok(vec![Effect::Emit(self.queue())]);
            }
            RemoveItems { keys } => return self.remove(&keys),
            ClearQueue => {
                self.items.clear();
                self.order.clear();
                out.extend(self.stop());
                out.push(Effect::Emit(self.queue()));
                return Ok(out);
            }
            Feedback {
                instance,
                signal,
                value,
            } => return self.feedback(instance, signal, value),
            _ => return Err(Error::Invalid("不是播放命令")),
        }
        out.push(self.state_effect());
        Ok(out)
    }
}
