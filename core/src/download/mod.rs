pub(crate) mod relocate;
use crate::{library::now, network::Api, *};
use std::{
    path::{Path, PathBuf},
    time::{Duration, Instant},
};
use tokio::{fs, io::AsyncWriteExt};
use uuid::Uuid;

pub fn safe_name(name: &str) -> bool {
    !name.is_empty()
        && !matches!(name, "." | "..")
        && !name.contains(['/', '\\', ':', '\0'])
        && Path::new(name).file_name().is_some()
        && !name.starts_with('.')
}

pub fn path(item: &Download, root: &Path) -> Option<PathBuf> {
    if !safe_name(&item.file_name) {
        return None;
    }
    let directory = if item.directory.is_empty() {
        root.join("Downloads")
    } else {
        PathBuf::from(&item.directory)
    };
    Some(directory.join(&item.file_name))
}

pub fn offline(item: &Download, root: &Path) -> Option<String> {
    let path = path(item, root)?;
    let meta = path.symlink_metadata().ok()?;
    if item.status != Transfer::Complete
        || !meta.is_file()
        || meta.len() == 0
        || (item.file_size > 0 && meta.len() != item.file_size as u64)
    {
        return None;
    }
    url::Url::from_file_path(path).ok().map(String::from)
}

/// A cancellation drops this guard even if the future is aborted between two chunks.
struct Partial(PathBuf);
impl Drop for Partial {
    fn drop(&mut self) {
        let _ = std::fs::remove_file(&self.0);
    }
}

pub async fn fetch(
    api: Api,
    track: Track,
    quality: Quality,
    dir: PathBuf,
    progress: impl Fn(f64),
) -> Result<Download> {
    let src = api.resolve(track, quality).await?;
    let mut body = api.audio(&src.url).await?;
    let length = body.content_length();
    if let Some(mime) = body
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
    {
        if mime.starts_with("text/") || mime.contains("json") {
            return Err(Error::Response);
        }
    }
    fs::create_dir_all(&dir).await?;
    let id = Uuid::new_v4();
    let name = format!(
        "bm-{id}.{}",
        if src.mime.contains("flac") {
            "flac"
        } else {
            "m4a"
        }
    );
    let temp = Partial(dir.join(format!(".{id}.part")));
    let mut file = fs::File::create_new(&temp.0).await?;
    let mut size = 0u64;
    let mut last = Instant::now();
    while let Some(chunk) = body.chunk().await? {
        file.write_all(&chunk).await?;
        size += chunk.len() as u64;
        if let Some(total) = length.filter(|n| *n > 0) {
            if last.elapsed() >= Duration::from_millis(250) {
                progress((size as f64 / total as f64).min(1.));
                last = Instant::now();
            }
        }
    }
    if size == 0 || length.is_some_and(|n| n != size) {
        return Err(Error::Response);
    }
    file.sync_all().await?;
    drop(file);
    fs::rename(&temp.0, dir.join(&name)).await?;
    Ok(Download {
        track: src.track,
        file_name: name,
        file_size: size as i64,
        downloaded_at: now(),
        audio_mime_type: src.mime,
        status: Transfer::Complete,
        progress: 1.,
        directory: dir.to_string_lossy().into_owned(),
    })
}
