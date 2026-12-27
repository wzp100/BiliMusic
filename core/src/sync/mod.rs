//! The v1 wire format is shared by the Electron, Apple and Android releases.
use crate::{
    library::{now, validate_track},
    *,
};
use chrono::{DateTime, Datelike, SecondsFormat};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
pub mod dav;

const EPOCH: &str = "1970-01-01T00:00:00.000Z";

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Payload {
    pub app: String,
    #[serde(rename = "type")]
    pub kind: String,
    pub version: i32,
    pub device_id: String,
    pub synced_at: String,
    pub playlists: Vec<Playlist>,
    #[serde(default)]
    pub playlist_tombstones: Vec<Tombstone>,
    pub favorites: Vec<Track>,
    #[serde(default)]
    pub favorite_tombstones: Vec<Tombstone>,
}

fn time(s: &str) -> Result<i64> {
    DateTime::parse_from_rfc3339(if s.is_empty() { EPOCH } else { s })
        .map(|dt| dt.timestamp_micros())
        .map_err(|_| Error::Invalid("同步数据时间戳无效"))
}
fn liked(t: &Track) -> &str {
    t.liked_at.as_deref().unwrap_or(EPOCH)
}
pub(crate) fn updated(p: &Playlist) -> &str {
    if p.updated_at.is_empty() {
        &p.created_at
    } else {
        &p.updated_at
    }
}

// Only advance past the version the user actually edited. A clock adjustment
// or two taps in the same millisecond cannot undo a later local operation.
pub(crate) fn local_version(at: &str, previous: &str) -> Result<String> {
    if previous.is_empty() {
        return Ok(at.to_owned());
    }
    let prior = time(previous)?;
    if time(at)? > prior {
        return Ok(at.to_owned());
    }
    let next = prior
        .div_euclid(1000)
        .checked_add(1)
        .and_then(DateTime::from_timestamp_millis)
        .filter(|stamp| (0..=9999).contains(&stamp.year()))
        .ok_or(Error::Invalid("此项时间戳超出同步格式范围"))?;
    Ok(next.to_rfc3339_opts(SecondsFormat::Millis, true))
}

/// Android 1.1 accepts a missing title on an otherwise identified playlist.
/// Preserve explicit invalid values for validation. Never infer a list of
/// tracks or a sync envelope, which could turn damaged input into a deletion.
pub(crate) fn v1_playlist_names(items: &mut [serde_json::Value]) -> bool {
    let mut changed = false;
    for item in items {
        if item.get("name").is_none()
            && item["id"].as_str().is_some_and(|id| !id.trim().is_empty())
            && item["tracks"].is_array()
        {
            item["name"] = serde_json::Value::String("未命名歌单".to_owned());
            changed = true;
        }
    }
    changed
}

impl Payload {
    pub fn new(
        device: &str,
        playlists: Vec<Playlist>,
        favorites: Vec<Track>,
        playlist_tombstones: Vec<Tombstone>,
        favorite_tombstones: Vec<Tombstone>,
    ) -> Self {
        Self {
            app: "biliMusic".into(),
            kind: "sync".into(),
            version: 1,
            device_id: device.into(),
            synced_at: now(),
            playlists,
            favorites,
            playlist_tombstones,
            favorite_tombstones,
        }
    }
    pub fn parse(bytes: &[u8]) -> Result<Self> {
        let bytes = bytes.strip_prefix(b"\xef\xbb\xbf").unwrap_or(bytes);
        // Keep the usual direct, single-pass deserialization for complete v1 files.
        let p: Self = match serde_json::from_slice(bytes) {
            Err(error) if error.is_data() => {
                let mut legacy: serde_json::Value = serde_json::from_slice(bytes)?;
                if !legacy
                    .get_mut("playlists")
                    .and_then(serde_json::Value::as_array_mut)
                    .is_some_and(|items| v1_playlist_names(items))
                {
                    return Err(error.into());
                }
                serde_json::from_value(legacy)?
            }
            result => result?,
        };
        p.validate()?;
        Ok(p)
    }
    pub fn validate(&self) -> Result<()> {
        if self.app != "biliMusic" || self.kind != "sync" || self.version != 1 {
            return Err(Error::Invalid("不支持的同步文件，未修改任何数据"));
        }
        time(&self.synced_at)?;
        for p in &self.playlists {
            if p.id.trim().is_empty() || p.name.trim().is_empty() {
                return Err(Error::Invalid("歌单标识或名称为空"));
            }
            time(updated(p))?;
            for t in &p.tracks {
                validate_track(t)?;
            }
        }
        for t in &self.favorites {
            validate_track(t)?;
            time(liked(t))?;
        }
        for t in self
            .playlist_tombstones
            .iter()
            .chain(&self.favorite_tombstones)
        {
            if t.id.is_empty() || t.deleted_at.is_empty() {
                return Err(Error::Invalid("删除记录无效"));
            }
            time(&t.deleted_at)?;
        }
        Ok(())
    }

    /// LWW with timestamp comparison across ISO offsets, deletion on ties, and
    /// deterministic content tie-breaking so concurrent equal-time edits converge.
    pub fn merge(&self, other: &Self) -> Result<Self> {
        self.validate()?;
        other.validate()?;
        let (p, pt) = merge_items(
            self.playlists.iter().chain(&other.playlists),
            self.playlist_tombstones
                .iter()
                .chain(&other.playlist_tombstones),
            |p| &p.id,
            updated,
        )?;
        let (f, ft) = merge_items(
            self.favorites.iter().chain(&other.favorites),
            self.favorite_tombstones
                .iter()
                .chain(&other.favorite_tombstones),
            |t| &t.id,
            liked,
        )?;
        Ok(Self::new(&self.device_id, p, f, pt, ft))
    }
}

fn merge_items<'a, T: Serialize + Clone + 'a>(
    items: impl Iterator<Item = &'a T>,
    tombs: impl Iterator<Item = &'a Tombstone>,
    id: fn(&T) -> &str,
    version: fn(&T) -> &str,
) -> Result<(Vec<T>, Vec<Tombstone>)> {
    let mut deleted: BTreeMap<&str, (i64, &Tombstone)> = BTreeMap::new();
    for t in tombs {
        let ts = time(&t.deleted_at)?;
        if deleted
            .get(t.id.as_str())
            .is_none_or(|(at, old)| (ts, &t.deleted_at) > (*at, &old.deleted_at))
        {
            deleted.insert(&t.id, (ts, t));
        }
    }
    let mut versions: BTreeMap<&str, (i64, &T)> = BTreeMap::new();
    for item in items {
        let ts = time(version(item))?;
        let choose = match versions.get(id(item)) {
            None => true,
            Some((prev, old)) if *prev == ts => {
                serde_json::to_vec(item)? > serde_json::to_vec(old)?
            }
            Some((prev, _)) => ts > *prev,
        };
        if choose {
            versions.insert(id(item), (ts, item));
        }
    }
    let mut live = Vec::new();
    for (key, (ts, item)) in versions {
        if deleted.get(key).is_some_and(|(when, _)| *when >= ts) {
            continue;
        }
        deleted.remove(key);
        live.push((ts, item.clone()));
    }
    // Stable order on every peer, including items created in the same millisecond.
    live.sort_by_key(|(ts, _)| std::cmp::Reverse(*ts));
    Ok((
        live.into_iter().map(|(_, t)| t).collect(),
        deleted.into_values().map(|(_, t)| t.clone()).collect(),
    ))
}
