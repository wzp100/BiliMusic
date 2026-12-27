//! Read-only import from JSON exports, WebDAV v1 and the two legacy preferences
//! formats. Never deserialize the legacy account/session, or follow an imported path.
use super::*;
use crate::{
    library::{now, validate_track},
    sync::Payload,
};
use serde::Deserialize;
use serde_json::Value;
use sha2::{Digest, Sha256};

#[derive(Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct LegacyPlayer {
    current_track: Option<Track>,
    queue: Vec<Track>,
    current_index: Option<i32>,
    progress: f64,
    duration: f64,
    volume: Option<f64>,
    is_muted: bool,
    repeat_mode: RepeatMode,
    is_shuffled: bool,
    was_playing: bool,
}
impl LegacyPlayer {
    fn convert(self) -> Result<Player> {
        for t in self.queue.iter().chain(self.current_track.iter()) {
            validate_track(t)?;
        }
        let mut p = Player::from_legacy(
            self.queue,
            self.current_track,
            self.current_index.unwrap_or(-1),
        );
        p.state.position_ms = (self.progress.max(0.) * 1000.).round() as i64;
        p.state.duration_ms = (self.duration.max(0.) * 1000.).round() as i64;
        p.state.volume = (self.volume.unwrap_or(80.) / 100.).clamp(0., 1.);
        p.state.muted = self.is_muted;
        p.state.repeat_mode = self.repeat_mode;
        p.state.shuffled = self.is_shuffled;
        if self.is_shuffled {
            p.rebuild_order();
        }
        p.state.wants_play = self.was_playing;
        Ok(p)
    }
}

fn field<T: DeserializeOwned + Default>(obj: &Value, key: &str) -> Result<T> {
    match obj.get(key) {
        Some(Value::String(s)) => Ok(serde_json::from_str(s)?),
        Some(v) => Ok(serde_json::from_value(v.clone())?),
        None => Ok(T::default()),
    }
}
fn playlists(mut input: Value) -> Result<Vec<Playlist>> {
    let values = input.as_array_mut().ok_or(Error::Invalid("没有歌单列表"))?;
    crate::sync::v1_playlist_names(values);
    for value in values {
        // Android 1.1 accepts compact documents without a tracks field. Only a manual,
        // additive import may infer an empty list. A sync merge may replace
        // existing tracks, so it still requires an explicit array.
        if value.get("tracks").is_none()
            && value["name"]
                .as_str()
                .is_some_and(|name| !name.trim().is_empty())
            && value["id"].as_str().is_some_and(|id| !id.trim().is_empty())
        {
            value["tracks"] = Value::Array(Vec::new());
        }
        if value
            .get("id")
            .and_then(Value::as_str)
            .is_none_or(str::is_empty)
        {
            let id = uuid::Uuid::new_v5(&uuid::Uuid::NAMESPACE_OID, &serde_json::to_vec(value)?);
            let obj = value
                .as_object_mut()
                .ok_or(Error::Invalid("歌单格式无效"))?;
            obj.insert("id".into(), Value::String(id.to_string()));
        }
    }
    Ok(serde_json::from_value(input)?)
}

impl Store {
    /// If a legacy preference import fails midway, neither data nor the receipt is committed.
    /// Existing local settings and an active player always take precedence on repeated migrations.
    pub fn import(&self, text: &str) -> Result<bool> {
        self.import_document(text, false)
    }
    /// Only startup adapters can supply machine-local preferences. Pasted
    /// exports cannot grant directory access or change a sync device identity.
    pub(crate) fn import_preferences(&self, text: &str) -> Result<bool> {
        self.import_document(text, true)
    }
    fn import_document(&self, text: &str, local: bool) -> Result<bool> {
        if text.len() > 64 * 1024 * 1024 {
            return Err(Error::Invalid("导入文件过大"));
        }
        let value: Value = serde_json::from_str(text.trim_start_matches('\u{feff}'))?;
        let digest = format!("{:x}", Sha256::digest(serde_json::to_vec(&value)?));
        let tx = self.db.unchecked_transaction()?;
        if tx
            .prepare_cached("SELECT 1 FROM imports WHERE digest=?1")?
            .exists([&digest])?
        {
            return Ok(false);
        }
        let mut lib = self.library()?;
        if local {
            if let Some(device) = value["bilimusic_device_id"].as_str().filter(|s| {
                !s.is_empty()
                    && s.len() <= 128
                    && s.bytes()
                        .all(|c| c.is_ascii_alphanumeric() || b"-_:.".contains(&c))
            }) {
                if self.read::<String>("device")?.is_empty() {
                    self.save("device", &device)?;
                }
            }
            if let Some(stamp) = value["bilimusic_last_sync"]
                .as_str()
                .filter(|s| chrono::DateTime::parse_from_rfc3339(s).is_ok())
            {
                if self.read::<Option<String>>("last_sync")?.is_none() {
                    self.save("last_sync", &stamp)?;
                }
            }
        }
        let device = self.device_id()?;
        let mut incoming = Payload::new(&device, vec![], vec![], vec![], vec![]);
        let mut export = false;
        if value["type"] == "sync" {
            incoming = Payload::parse(text.as_bytes())?;
        } else if value.is_array() || value.get("playlists").is_some() {
            if value.get("version").is_some_and(|v| v != 1)
                || value.get("type").is_some_and(|v| v != "playlists")
                || value.get("app").is_some_and(|v| v != "biliMusic")
            {
                return Err(Error::Invalid("不支持的导出文件"));
            }
            incoming.playlists = playlists(if value.is_array() {
                value.clone()
            } else {
                value["playlists"].clone()
            })?;
            export = true;
        } else if [
            "playlists",
            "favorites",
            "player_state",
            "volume",
            "muted",
            "device_id",
            "last_sync",
            "lyrics_v2",
            "settings",
            "recent",
            "downloads_v1",
            "playlists_deleted",
            "favorites_deleted",
        ]
        .iter()
        .any(|key| value.get(format!("bilimusic_{key}")).is_some())
            || value.get("theme-mode").is_some()
        {
            incoming.playlists = field(&value, "bilimusic_playlists")?;
            incoming.favorites = field(&value, "bilimusic_favorites")?;
            incoming.playlist_tombstones = field(&value, "bilimusic_playlists_deleted")?;
            incoming.favorite_tombstones = field(&value, "bilimusic_favorites_deleted")?;
            let recent: Vec<Track> = field(&value, "bilimusic_recent")?;
            for t in recent {
                validate_track(&t)?;
                if !lib.state.recent.iter().any(|x| x.id == t.id) {
                    lib.state.recent.push(t);
                }
            }
            lib.state.recent.truncate(50);
            if (value.get("bilimusic_player_state").is_some()
                || value.get("bilimusic_muted").is_some()
                || value.get("bilimusic_volume").is_some())
                && self.read::<Option<Player>>("player")?.is_none()
            {
                let mut old: LegacyPlayer = field(&value, "bilimusic_player_state")?;
                if value["bilimusic_origin"] == "ios" {
                    // v1 iOS delegates output volume to the device.
                    old.volume = Some(100.);
                    old.is_muted = false;
                } else if value["bilimusic_origin"] == "macos" {
                    old.volume = field::<Option<f64>>(&value, "bilimusic_volume")?
                        .map(|v| v * 100.)
                        .or(old.volume);
                    old.is_muted =
                        field::<Option<bool>>(&value, "bilimusic_muted")?.unwrap_or(old.is_muted);
                } else if old.volume.is_none() {
                    old.volume = field(&value, "bilimusic_volume")?
                }
                self.save("player", &old.convert()?)?;
            }
            let mut legacy_directory = String::new();
            if (value.get("bilimusic_settings").is_some() || value.get("theme-mode").is_some())
                && self.read::<Option<Settings>>("settings")?.is_none()
            {
                let mut settings: Settings = field(&value, "bilimusic_settings")?;
                if let Some(mode) = value.get("theme-mode") {
                    settings.theme = serde_json::from_value(mode.clone())?;
                }
                let path = Path::new(&settings.download_dir);
                if local
                    && value["bilimusic_origin"] == "macos"
                    && path.is_absolute()
                    && path.symlink_metadata().is_ok_and(|m| m.is_dir())
                {
                    legacy_directory = settings.download_dir.clone();
                } else {
                    settings.download_dir.clear();
                }
                self.save("settings", &settings)?;
            }
            // Optional, discardable v1 cache must never block a valid library.
            if let Ok(Value::Object(entries)) = field::<Value>(&value, "bilimusic_lyrics_v2") {
                let expires = chrono::Utc::now().timestamp() + 14 * 86400;
                for (key, entry) in entries.iter().take(500) {
                    if let Some(state) = lyrics::cache::legacy(key, entry) {
                        tx.execute(
                            "INSERT OR IGNORE INTO lyrics VALUES (?1,?2,?3,0)",
                            params![state.track_id, serde_json::to_string(&state)?, expires],
                        )?;
                    }
                }
            }
            let downloads: Vec<Download> = field(&value, "bilimusic_downloads_v1")?;
            for mut d in downloads {
                validate_track(&d.track)?;
                if !crate::download::safe_name(&d.file_name) {
                    return Err(Error::Invalid("离线文件名无效"));
                }
                d.directory.clone_from(&legacy_directory);
                d.status = Transfer::Complete;
                d.progress = 1.;
                tx.execute(
                    "INSERT OR IGNORE INTO downloads(id,body) VALUES (?1,?2)",
                    params![d.track.id, serde_json::to_string(&d)?],
                )?;
            }
        } else {
            return Err(Error::Invalid("未识别的旧版数据"));
        }
        incoming.validate()?;
        if export {
            // A manual import is additive. A colliding ID cannot replace local edits.
            for mut p in incoming.playlists {
                if lib.state.playlists.contains(&p) {
                    continue;
                }
                if lib.state.playlists.iter().any(|old| old.id == p.id)
                    || lib.playlist_tombs.iter().any(|t| t.id == p.id)
                {
                    p.id = uuid::Uuid::new_v4().to_string();
                }
                if lib.state.playlists.iter().any(|old| old.name == p.name) {
                    p.name.push_str(" 导入");
                }
                if p.created_at.is_empty() {
                    p.created_at = now();
                }
                if p.updated_at.is_empty() {
                    p.updated_at = p.created_at.clone();
                }
                lib.state.playlists.push(p);
            }
        } else {
            lib.replace(lib.payload(&device).merge(&incoming)?);
        }
        self.write_library(&lib)?;
        tx.execute("INSERT INTO imports VALUES (?1,?2)", params![digest, now()])?;
        tx.commit()?;
        Ok(true)
    }
}
