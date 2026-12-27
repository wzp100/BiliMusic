//! One-time migration of our own v1 desktop app's Web Storage. LevelDB may
//! recover, compact or delete obsolete logs on open, so we open a bounded
//! in-memory copy, never a writable database in the user profile.
use super::*;
use rusty_leveldb::{in_memory, Options, DB};
use std::{
    collections::BTreeMap,
    fs,
    io::Read,
    panic::{catch_unwind, AssertUnwindSafe},
    time::SystemTime,
};

const MAX_BYTES: u64 = 128 * 1024 * 1024;
const FAILURE: &str = "无法迁移旧版本地资料库，请退出旧版后重试，原数据已保留";
const KEYS: &[&str] = &[
    "bilimusic_favorites",
    "bilimusic_playlists",
    "bilimusic_recent",
    "bilimusic_player_state",
    "bilimusic_favorites_deleted",
    "bilimusic_playlists_deleted",
    "bilimusic_settings",
    "bilimusic_volume",
    "bilimusic_device_id",
    "bilimusic_last_sync",
    "bilimusic_lyrics_v2",
    "theme-mode",
];
type Files = BTreeMap<String, (u64, SystemTime)>;

fn manifest(dir: &Path) -> Result<Files> {
    let mut names = Files::new();
    let mut total = 0;
    for entry in fs::read_dir(dir)? {
        let item = entry?;
        let Some(name) = item.file_name().to_str().map(str::to_owned) else {
            continue;
        };
        let numeric = |s: &str| !s.is_empty() && s.bytes().all(|b| b.is_ascii_digit());
        if name != "CURRENT"
            && !name.strip_prefix("MANIFEST-").is_some_and(numeric)
            && !name
                .split_once('.')
                .is_some_and(|(n, ext)| numeric(n) && matches!(ext, "ldb" | "sst" | "log"))
        {
            continue;
        }
        if !item.file_type()?.is_file() {
            return Err(Error::Invalid(FAILURE));
        }
        let info = item.metadata()?;
        if info.len() > MAX_BYTES - total || names.len() >= 4096 {
            return Err(Error::Invalid(FAILURE));
        }
        total += info.len();
        names.insert(name, (info.len(), info.modified()?));
    }
    Ok(names)
}

fn decode(bytes: &[u8]) -> Result<String> {
    match bytes.split_first() {
        Some((1, text)) => Ok(text.iter().map(|b| char::from(*b)).collect()),
        Some((0, text)) if text.len() % 2 == 0 => {
            let words = text
                .chunks_exact(2)
                .map(|v| u16::from_le_bytes([v[0], v[1]]))
                .collect::<Vec<_>>();
            String::from_utf16(&words).map_err(|_| Error::Invalid(FAILURE))
        }
        _ => Err(Error::Invalid(FAILURE)),
    }
}

fn snapshot(dir: &Path) -> Result<Option<String>> {
    let mem = Options {
        create_if_missing: false,
        paranoid_checks: true,
        ..in_memory()
    };
    let name = uuid::Uuid::new_v4().to_string();
    let copy = Path::new(&name);
    let files = manifest(dir)?;
    if files.is_empty() {
        return Ok(None);
    }
    for (file, (length, _)) in &files {
        let mut output = mem
            .env
            .open_writable_file(&copy.join(file))
            .map_err(|_| Error::Invalid(FAILURE))?;
        let mut input = fs::File::open(dir.join(file))?.take(length + 1);
        if std::io::copy(&mut input, &mut output)? != *length {
            return Err(Error::Conflict);
        }
    }
    if manifest(dir)? != files {
        return Err(Error::Conflict);
    }
    let mut db = DB::open(copy, mem).map_err(|_| Error::Invalid(FAILURE))?;
    let generation = db.get_snapshot();
    let mut fields = BTreeMap::new();
    for key in KEYS {
        // v1 registers the secure app://local scheme. The two encoding
        // markers are Chromium's one-byte Latin-1 and UTF-16LE strings.
        let name = format!("_app://local\0\x01{key}");
        if let Some(bytes) = db
            .get_at(&generation, name.as_bytes())
            .map_err(|_| Error::Invalid(FAILURE))?
        {
            fields.insert(*key, decode(&bytes)?);
        }
    }
    if fields.is_empty() {
        return Ok(None);
    }
    Ok(Some(serde_json::to_string(&fields)?))
}

impl Store {
    pub(crate) fn migrate_desktop(&self, root: &Path) -> Result<()> {
        let folder = root.join("Local Storage");
        let path = folder.join("leveldb");
        if self.read::<bool>("migrated_desktop_v1")? || !path.try_exists()? {
            return Ok(());
        }
        if !folder.symlink_metadata()?.is_dir() || !path.symlink_metadata()?.is_dir() {
            return Err(Error::Invalid(FAILURE));
        }
        // Invalid/truncated legacy pages must not prevent a fresh player from
        // starting. No transaction or migration receipt exists until decoding succeeds.
        let doc = catch_unwind(AssertUnwindSafe(|| snapshot(&path)))
            .map_err(|_| Error::Invalid(FAILURE))??;
        if let Some(text) = doc {
            self.import_preferences(&text)?;
            // A failure here is harmless: import also persists a content digest.
            self.save("migrated_desktop_v1", &true)?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn utf16(text: &str) -> Vec<u8> {
        std::iter::once(0)
            .chain(text.encode_utf16().flat_map(u16::to_le_bytes))
            .collect()
    }
    fn disk(root: &Path) -> DB {
        let path = root.join("Local Storage/leveldb");
        fs::create_dir_all(&path).unwrap();
        DB::open(path, Options::default()).unwrap()
    }

    #[test]
    fn migrate_desktop_local_storage_on_copy_with_original_open() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path();
        let mut old = disk(root);
        old.put(
            b"_app://local\0\x01bilimusic_playlists",
            &utf16(&json!([{"id":"one","name":"歌单 💿","tracks":[]}]).to_string()),
        )
        .unwrap();
        old.put(b"_app://local\0\x01bilimusic_volume", b"\x0137")
            .unwrap();
        old.put(b"_app://local\0\x01theme-mode", b"\x01dark")
            .unwrap();
        old.put(
            b"_app://local\0\x01bilimusic_user",
            b"malformed unrelated data",
        )
        .unwrap();
        old.put(
            b"_https://example.invalid\0\x01bilimusic_favorites",
            b"unrelated",
        )
        .unwrap();
        old.flush().unwrap();
        let path = root.join("Local Storage/leveldb");
        let before = manifest(&path).unwrap();
        let db = Store::open(root).unwrap();
        db.migrate_desktop(root).unwrap();
        let library = db.library().unwrap();
        assert_eq!(library.state.playlists[0].name, "歌单 💿");
        assert!(library.state.favorites.is_empty());
        assert_eq!(db.player().unwrap().state.volume, 0.37);
        assert_eq!(db.read::<Settings>("settings").unwrap().theme, Theme::Dark);
        db.migrate_desktop(root).unwrap();
        assert_eq!(db.library().unwrap().state.playlists.len(), 1);
        assert_eq!(manifest(&path).unwrap(), before);
        assert_eq!(
            old.get(b"_app://local\0\x01theme-mode").unwrap().as_ref(),
            b"\x01dark"
        );
        assert_eq!(decode(b"\x01caf\xe9").unwrap(), "café");
    }
    #[test]
    fn migration_retries_after_bad_text_without_writing_a_receipt() {
        let dir = tempfile::tempdir().unwrap();
        let root = dir.path();
        let mut old = disk(root);
        old.put(
            b"_app://local\0\x01bilimusic_recent",
            &utf16(r#"[{"id":"a","title":"旧版"}]"#),
        )
        .unwrap();
        let key = b"_app://local\0\x01bilimusic_playlists";
        old.put(key, b"\x00\xab").unwrap();
        old.flush().unwrap();
        let db = Store::open(root).unwrap();
        assert!(db.migrate_desktop(root).is_err());
        assert!(db.library().unwrap().state.recent.is_empty());
        assert!(!db.read::<bool>("migrated_desktop_v1").unwrap());
        old.put(key, b"\x01[]").unwrap();
        old.flush().unwrap();
        db.migrate_desktop(root).unwrap();
        assert_eq!(db.library().unwrap().state.recent[0].title, "旧版");
    }
}
