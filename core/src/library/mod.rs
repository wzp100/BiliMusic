use crate::{
    sync::{local_version, updated, Payload},
    *,
};
use chrono::{SecondsFormat, Utc};
use std::collections::HashSet;
use uuid::Uuid;

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Library {
    pub state: LibraryState,
    pub playlist_tombs: Vec<Tombstone>,
    pub favorite_tombs: Vec<Tombstone>,
}

pub fn now() -> String {
    Utc::now().to_rfc3339_opts(SecondsFormat::Millis, true)
}

fn name(s: &str) -> Result<String> {
    let name = s.trim();
    if name.is_empty() || name.chars().count() > 256 {
        return Err(Error::Invalid("歌单名称长度应为 1 到 256 个字符"));
    }
    Ok(name.to_owned())
}
fn mark(tombs: &mut Vec<Tombstone>, id: &str, deleted_at: String) {
    tombs.retain(|t| t.id != id);
    tombs.push(Tombstone {
        id: id.to_string(),
        deleted_at,
    });
}
pub fn validate_track(t: &Track) -> Result<()> {
    if t.id.trim().is_empty() || !t.duration.is_finite() || t.duration < 0.0 {
        return Err(Error::Invalid("曲目数据无效"));
    }
    Ok(())
}

impl Library {
    pub fn payload(&self, device: &str) -> Payload {
        Payload::new(
            device,
            self.state.playlists.clone(),
            self.state.favorites.clone(),
            self.playlist_tombs.clone(),
            self.favorite_tombs.clone(),
        )
    }
    pub fn replace(&mut self, p: Payload) {
        self.state.playlists = p.playlists;
        self.state.favorites = p.favorites;
        self.playlist_tombs = p.playlist_tombstones;
        self.favorite_tombs = p.favorite_tombstones;
    }
    pub fn remember(&mut self, track: Track) {
        self.state.recent.retain(|t| t.id != track.id);
        self.state.recent.insert(0, track);
        self.state.recent.truncate(50);
    }
    pub fn search(&mut self, query: &str) {
        let q = query.trim();
        if q.is_empty() {
            return;
        }
        self.state.searches.retain(|s| s != q);
        self.state.searches.insert(0, q.to_owned());
        self.state.searches.truncate(30);
    }
    fn change_playlist(&mut self, id: &str, at: &str) -> Result<&mut Playlist> {
        let playlist = self
            .state
            .playlists
            .iter_mut()
            .find(|p| p.id == id)
            .ok_or(Error::Invalid("歌单不存在"))?;
        playlist.updated_at = local_version(at, updated(playlist))?;
        Ok(playlist)
    }
    pub fn apply(&mut self, cmd: Command, at: &str) -> Result<()> {
        match cmd {
            Command::Favorite { mut track } => {
                validate_track(&track)?;
                let id = track.id.clone();
                let fav = &mut self.state.favorites;
                if let Some(old) = fav.iter().find(|t| t.id == id) {
                    let deleted = local_version(at, old.liked_at.as_deref().unwrap_or_default())?;
                    fav.retain(|t| t.id != id);
                    mark(&mut self.favorite_tombs, &id, deleted);
                } else {
                    let previous = self
                        .favorite_tombs
                        .iter()
                        .find(|t| t.id == id)
                        .map_or("", |t| t.deleted_at.as_str());
                    track.liked_at = Some(local_version(at, previous)?);
                    self.favorite_tombs.retain(|t| t.id != id);
                    track.is_liked = true;
                    fav.insert(0, track);
                }
            }
            Command::ClearRecent => self.state.recent.clear(),
            Command::ClearSearches => self.state.searches.clear(),
            Command::CreatePlaylist {
                name: n,
                description,
            } => {
                self.state.playlists.insert(
                    0,
                    Playlist {
                        id: Uuid::new_v4().to_string(),
                        name: name(&n)?,
                        description: description.trim().to_string(),
                        created_at: at.to_owned(),
                        updated_at: at.to_owned(),
                        ..Default::default()
                    },
                );
            }
            Command::EditPlaylist {
                id,
                name: n,
                description,
            } => {
                let title = name(&n)?;
                let p = self.change_playlist(&id, at)?;
                p.name = title;
                p.description = description.trim().to_owned();
            }
            Command::DeletePlaylist { id } => {
                let deleted = self.change_playlist(&id, at)?.updated_at.clone();
                self.state.playlists.retain(|p| p.id != id);
                mark(&mut self.playlist_tombs, &id, deleted);
            }
            Command::AddTracks { id, tracks } => {
                for t in &tracks {
                    validate_track(t)?;
                }
                let p = self.change_playlist(&id, at)?;
                let mut existing: HashSet<_> = p.tracks.iter().map(|t| t.id.clone()).collect();
                // Different pages of the same BV are distinct items.
                p.tracks
                    .extend(tracks.into_iter().filter(|t| existing.insert(t.id.clone())));
                if p.cover_url.is_empty() {
                    p.cover_url = p
                        .tracks
                        .first()
                        .map(|t| t.cover_url.clone())
                        .unwrap_or_default();
                }
            }
            Command::RemoveTracks { id, ids } => {
                let p = self.change_playlist(&id, at)?;
                let remove: HashSet<_> = ids.into_iter().collect();
                p.tracks.retain(|t| !remove.contains(&t.id));
            }
            _ => return Err(Error::Invalid("不是资料库命令")),
        }
        Ok(())
    }
    pub fn export(&self) -> Result<String> {
        Ok(serde_json::to_string_pretty(&serde_json::json!({
            "app":"biliMusic","type":"playlists","version":1,"exportedAt":now(),"playlists":self.state.playlists
        }))?)
    }
}
