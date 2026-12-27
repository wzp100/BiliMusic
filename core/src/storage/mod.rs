//! Only the actor owns the SQLite connection. Network tasks receive snapshots.
use crate::{library::Library, playback::Player, *};
use rusqlite::{params, Connection, OptionalExtension};
use serde::{de::DeserializeOwned, Serialize};
use std::path::Path;
#[cfg(any(test, target_os = "windows", target_os = "macos"))]
mod electron;
pub mod legacy;

pub struct Store {
    db: Connection,
}

impl Store {
    pub fn open(dir: &Path) -> Result<Self> {
        std::fs::create_dir_all(dir)?;
        let mut db = Connection::open(dir.join("bilimusic.sqlite3"))?;
        db.busy_timeout(std::time::Duration::from_secs(5))?;
        db.pragma_update(None, "foreign_keys", "ON")?;
        db.pragma_update(None, "journal_mode", "WAL")?;
        let version: i64 = db.pragma_query_value(None, "user_version", |r| r.get(0))?;
        if version > 3 {
            return Err(Error::Invalid("数据库由更新版本创建，请升级应用"));
        }
        let tx = db.transaction()?;
        if version < 1 {
            tx.execute_batch("
            CREATE TABLE data (key TEXT PRIMARY KEY, body TEXT NOT NULL);
            CREATE TABLE library (kind TEXT NOT NULL, id TEXT NOT NULL, rank INTEGER NOT NULL, body TEXT NOT NULL, PRIMARY KEY(kind,id));
            CREATE INDEX library_order ON library(kind,rank);
            CREATE TABLE lyrics (id TEXT PRIMARY KEY, body TEXT NOT NULL, expires INTEGER NOT NULL, manual INTEGER NOT NULL);
            CREATE TABLE imports (digest TEXT PRIMARY KEY, imported TEXT NOT NULL);
            PRAGMA user_version = 1;
        ")?;
        }
        if version < 2 {
            tx.execute_batch(
                "
            CREATE TABLE offsets (id TEXT PRIMARY KEY, ms INTEGER NOT NULL);
            CREATE TABLE downloads (id TEXT PRIMARY KEY, body TEXT NOT NULL);
            PRAGMA user_version = 2;
        ",
            )?;
        }
        if version < 3 {
            tx.execute_batch(
                "
                ALTER TABLE downloads ADD COLUMN managed INTEGER NOT NULL DEFAULT 0;
                PRAGMA user_version = 3;
            ",
            )?;
        }
        tx.commit()?;
        Ok(Self { db })
    }
    pub fn read<T: DeserializeOwned + Default>(&self, key: &str) -> Result<T> {
        let value: Option<String> = self
            .db
            .query_row("SELECT body FROM data WHERE key=?1", [key], |r| r.get(0))
            .optional()?;
        Ok(match value {
            Some(s) => serde_json::from_str(&s)?,
            None => T::default(),
        })
    }
    pub fn save(&self, key: &str, value: &impl Serialize) -> Result<()> {
        self.db.execute(
            "INSERT OR REPLACE INTO data VALUES (?1,?2)",
            params![key, serde_json::to_string(value)?],
        )?;
        Ok(())
    }
    pub fn player(&self) -> Result<Player> {
        let mut p: Player = self.read("player")?;
        if let Some(latest) = self.read::<Option<PlaybackState>>("transport")? {
            p.state = latest;
        }
        let checkpoint: Option<(i64, i64)> = self.read("checkpoint")?;
        if let Some((id, position)) = checkpoint {
            if id == p.state.instance {
                p.state.position_ms = position;
            }
        }
        Ok(p)
    }
    pub fn save_player(&self, p: &Player) -> Result<()> {
        let tx = self.db.unchecked_transaction()?;
        self.save("player", p)?;
        self.db
            .execute("DELETE FROM data WHERE key='transport'", [])?;
        self.db
            .execute("DELETE FROM data WHERE key='checkpoint'", [])?;
        tx.commit()?;
        Ok(())
    }
    /// Persist transport changes without serializing every queue item at each
    /// pause, seek or decoder state transition. Queue and order edits use save_player.
    pub fn save_transport(&self, state: &PlaybackState) -> Result<()> {
        let tx = self.db.unchecked_transaction()?;
        self.save("transport", state)?;
        self.db
            .execute("DELETE FROM data WHERE key='checkpoint'", [])?;
        tx.commit()?;
        Ok(())
    }
    pub fn device_id(&self) -> Result<String> {
        let mut device: String = self.read("device")?;
        if device.is_empty() {
            device = uuid::Uuid::new_v4().to_string();
            self.save("device", &device)?;
        }
        Ok(device)
    }
    fn list<T: DeserializeOwned>(&self, kind: &str) -> Result<Vec<T>> {
        let mut stmt = self
            .db
            .prepare_cached("SELECT body FROM library WHERE kind=?1 ORDER BY rank")?;
        let rows = stmt.query_map([kind], |r| r.get::<_, String>(0))?;
        rows.map(|s| Ok(serde_json::from_str(&s?)?)).collect()
    }
    pub fn library(&self) -> Result<Library> {
        Ok(Library {
            state: LibraryState {
                playlists: self.list("playlist")?,
                favorites: self.list("favorite")?,
                recent: self.read("recent")?,
                searches: self.read("searches")?,
            },
            playlist_tombs: self.list("playlist_tomb")?,
            favorite_tombs: self.list("favorite_tomb")?,
        })
    }
    fn write_rows<T: Serialize>(&self, kind: &str, items: &[T], id: fn(&T) -> &str) -> Result<()> {
        self.db
            .execute("DELETE FROM library WHERE kind=?1", [kind])?;
        let mut insert = self
            .db
            .prepare_cached("INSERT INTO library VALUES (?1,?2,?3,?4)")?;
        for (rank, item) in items.iter().enumerate() {
            insert.execute(params![kind, id(item), rank, serde_json::to_string(item)?])?;
        }
        Ok(())
    }
    fn write_library(&self, lib: &Library) -> Result<()> {
        self.write_rows("playlist", &lib.state.playlists, |p| &p.id)?;
        self.write_rows("favorite", &lib.state.favorites, |t| &t.id)?;
        self.write_rows("playlist_tomb", &lib.playlist_tombs, |t| &t.id)?;
        self.write_rows("favorite_tomb", &lib.favorite_tombs, |t| &t.id)?;
        self.save("recent", &lib.state.recent)?;
        self.save("searches", &lib.state.searches)
    }
    pub fn save_library(&self, lib: &Library, sync: Option<&str>) -> Result<()> {
        let tx = self.db.unchecked_transaction()?;
        self.write_library(lib)?;
        if let Some(s) = sync {
            self.save("last_sync", &s)?;
        }
        tx.commit()?;
        Ok(())
    }
    pub fn downloads(&self) -> Result<Vec<Download>> {
        let mut stmt = self
            .db
            .prepare_cached("SELECT body FROM downloads ORDER BY rowid DESC")?;
        let rows = stmt.query_map([], |r| r.get::<_, String>(0))?;
        rows.map(|s| Ok(serde_json::from_str(&s?)?)).collect()
    }
    pub fn save_download(&self, d: &Download) -> Result<()> {
        self.db.execute(
            "INSERT OR REPLACE INTO downloads(id,body,managed) VALUES (?1,?2,?3)",
            params![
                d.track.id,
                serde_json::to_string(d)?,
                d.status == Transfer::Complete
            ],
        )?;
        Ok(())
    }
    pub(crate) fn managed_download(&self, id: &str) -> Result<bool> {
        Ok(self
            .db
            .prepare_cached("SELECT 1 FROM downloads WHERE id=?1 AND managed=1")?
            .exists([id])?)
    }
    pub(crate) fn commit_moves<'a>(&self, items: impl Iterator<Item = &'a Download>) -> Result<()> {
        let tx = self.db.unchecked_transaction()?;
        for item in items {
            let rows = tx.execute(
                "UPDATE downloads SET body=?1 WHERE id=?2 AND managed=1",
                params![serde_json::to_string(item)?, item.track.id],
            )?;
            if rows != 1 {
                return Err(Error::Conflict);
            }
        }
        tx.commit()?;
        Ok(())
    }
    pub fn remove_download(&self, id: &str) -> Result<()> {
        self.db.execute("DELETE FROM downloads WHERE id=?1", [id])?;
        Ok(())
    }
    pub fn offset(&self, id: &str) -> Result<i64> {
        Ok(self
            .db
            .query_row("SELECT ms FROM offsets WHERE id=?1", [id], |r| r.get(0))
            .optional()?
            .unwrap_or(0))
    }
    pub fn set_offset(&self, id: &str, ms: i64) -> Result<()> {
        self.db.execute(
            "INSERT OR REPLACE INTO offsets VALUES (?1,?2)",
            params![id, ms],
        )?;
        Ok(())
    }
    pub fn save_lyrics(&self, l: &LyricsState, manual: bool, now: i64) -> Result<()> {
        let ttl = if l.status == LyricsStatus::Missing {
            900
        } else {
            86400 * 14
        };
        self.db.execute(
            "INSERT OR REPLACE INTO lyrics VALUES (?1,?2,?3,?4)",
            params![l.track_id, serde_json::to_string(l)?, now + ttl, manual],
        )?;
        self.db.execute("DELETE FROM lyrics WHERE manual=0 AND (expires<=?1 OR id IN (SELECT id FROM lyrics WHERE manual=0 ORDER BY expires DESC LIMIT -1 OFFSET 500))",[now])?;
        Ok(())
    }
    pub fn lyrics(&self, id: &str, now: i64) -> Result<Option<LyricsState>> {
        let row: Option<String> = self
            .db
            .query_row(
                "SELECT body FROM lyrics WHERE id=?1 AND (manual=1 OR expires>?2)",
                params![id, now],
                |r| r.get(0),
            )
            .optional()?;
        row.map(|s| Ok(serde_json::from_str(&s)?)).transpose()
    }
}
