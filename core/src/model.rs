//! Public values crossing the native boundary. Keep wire names compatible with v1 JSON.
use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase", default)]
pub struct Track {
    pub id: String,
    pub title: String,
    pub artist: String,
    pub album_title: Option<String>,
    pub cover_url: String,
    /// Seconds in the existing library and WebDAV format. Player events use milliseconds.
    pub duration: f64,
    pub video_url: String,
    pub bvid: String,
    #[serde(deserialize_with = "optional_id")]
    pub aid: Option<String>,
    #[serde(deserialize_with = "optional_id")]
    pub cid: Option<String>,
    pub play_count: i64,
    pub is_liked: bool,
    pub liked_at: Option<String>,
}

fn optional_id<'de, D: serde::Deserializer<'de>>(d: D) -> Result<Option<String>, D::Error> {
    use serde_json::Value;
    match Option::<Value>::deserialize(d)? {
        None => Ok(None),
        Some(Value::String(s)) => Ok((!s.trim().is_empty() && s != "0").then_some(s)),
        Some(Value::Number(n)) if n.is_u64() => Ok((n.as_u64() != Some(0)).then(|| n.to_string())),
        _ => Err(serde::de::Error::custom("invalid media identifier")),
    }
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct Playlist {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub cover_url: String,
    pub tracks: Vec<Track>,
    #[serde(default)]
    pub created_at: String,
    #[serde(default)]
    pub updated_at: String,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct Tombstone {
    pub id: String,
    pub deleted_at: String,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase", default)]
pub struct LibraryState {
    pub playlists: Vec<Playlist>,
    pub favorites: Vec<Track>,
    pub recent: Vec<Track>,
    pub searches: Vec<String>,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq, Serialize, Deserialize, uniffi::Enum)]
#[serde(rename_all = "camelCase")]
pub enum Theme {
    Light,
    Dark,
    #[default]
    System,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq, Serialize, Deserialize, uniffi::Enum)]
#[serde(rename_all = "camelCase")]
pub enum Sidebar {
    Expanded,
    Collapsed,
    #[default]
    Auto,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq, Serialize, Deserialize, uniffi::Enum)]
#[serde(rename_all = "camelCase")]
pub enum Quality {
    #[serde(alias = "标准")]
    Standard,
    #[default]
    #[serde(alias = "高品质")]
    High,
    #[serde(alias = "无损")]
    Lossless,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase", default)]
pub struct Settings {
    pub theme: Theme,
    pub sidebar_state: Sidebar,
    pub play_quality: Quality,
    pub download_quality: Quality,
    pub download_dir: String,
    pub auto_play: bool,
    pub show_lyrics: bool,
    pub auto_sync: bool,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq, Serialize, Deserialize, uniffi::Enum)]
#[serde(rename_all = "camelCase")]
pub enum RepeatMode {
    #[default]
    None,
    One,
    All,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq, Serialize, Deserialize, uniffi::Enum)]
pub enum Phase {
    #[default]
    Idle,
    Loading,
    Ready,
    Playing,
    Paused,
    Buffering,
    Ended,
    Failed,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct QueueItem {
    pub key: i64,
    pub track: Track,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase", default)]
pub struct PlaybackState {
    pub instance: i64,
    pub current: Option<QueueItem>,
    pub phase: Phase,
    pub position_ms: i64,
    pub duration_ms: i64,
    pub volume: f64,
    pub muted: bool,
    pub repeat_mode: RepeatMode,
    pub shuffled: bool,
    pub wants_play: bool,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize, uniffi::Enum)]
pub enum AudioSignal {
    Ready,
    Playing,
    Paused,
    Buffering,
    Position,
    Duration,
    Ended,
    Failed,
    Interrupted,
    ResumeAllowed,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize, uniffi::Enum)]
pub enum AudioOp {
    Load,
    Play,
    Pause,
    Seek,
    Stop,
    Volume,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct AudioAction {
    pub instance: i64,
    pub op: AudioOp,
    pub source: String,
    pub referer: String,
    pub mime: String,
    pub position_ms: i64,
    pub volume: f64,
    pub autoplay: bool,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct LyricLine {
    pub time_ms: i64,
    pub text: String,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize, uniffi::Enum)]
pub enum LyricsSource {
    Subtitle,
    QqMusic,
    Imported,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq, Serialize, Deserialize, uniffi::Enum)]
pub enum LyricsStatus {
    #[default]
    Empty,
    Loading,
    Found,
    Instrumental,
    Missing,
    Failed,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct Candidate {
    pub id: String,
    pub source: LyricsSource,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub duration: f64,
    pub language: String,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase", default)]
pub struct LyricsState {
    pub track_id: String,
    pub status: LyricsStatus,
    pub source: Option<LyricsSource>,
    pub lines: Vec<LyricLine>,
    pub active_index: Option<i32>,
    pub offset_ms: i64,
    pub synced: bool,
    pub selected: Option<String>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum Feed {
    /// @feature discover.ranking
    Ranking,
    /// @feature discover.channel
    Channel,
    /// @feature discover.hot
    Hot,
    /// @feature discover.new
    NewSongs,
    /// @feature discover.categories
    Category,
    /// @feature podcasts.following
    Following,
    /// @feature search.video
    Videos,
    /// @feature search.user
    Users,
    /// @feature search.space
    Space,
    /// @feature playback.parts
    Parts,
    /// @feature playback.comments
    Comments,
    /// @feature library.history
    History,
    /// @feature library.folders
    Folders,
    /// @feature library.folder
    FolderTracks,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct Detail {
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub image: String,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct Catalog {
    pub feed: Feed,
    pub query: String,
    pub tracks: Vec<Track>,
    pub details: Vec<Detail>,
    pub has_more: bool,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq, Serialize, Deserialize, uniffi::Enum)]
pub enum LoginPhase {
    #[default]
    Guest,
    Waiting,
    Scanned,
    Expired,
    Captcha,
    CodeSent,
    SignedIn,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase", default)]
pub struct AuthState {
    pub phase: LoginPhase,
    pub mid: String,
    pub name: String,
    pub face: String,
    pub qr: Vec<String>,
    pub challenge: String,
    pub verification_url: String,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq, Serialize, Deserialize, uniffi::Enum)]
pub enum Transfer {
    #[default]
    Queued,
    Downloading,
    Complete,
    Failed,
    Cancelled,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase", default)]
pub struct Download {
    pub track: Track,
    pub file_name: String,
    pub file_size: i64,
    pub downloaded_at: String,
    pub audio_mime_type: String,
    pub status: Transfer,
    pub progress: f64,
    pub directory: String,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize, uniffi::Enum)]
pub enum SyncMode {
    Merge,
    Upload,
    Download,
    Test,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase", default)]
pub struct SyncState {
    pub configured: bool,
    pub endpoint: String,
    pub username: String,
    pub running: bool,
    pub last_sync: String,
    pub message: String,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize, uniffi::Enum)]
pub enum ErrorKind {
    Invalid,
    Network,
    Access,
    Session,
    Verification,
    RateLimited,
    Remote,
    Storage,
    Conflict,
    Playback,
    Cancelled,
    Closed,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct Failure {
    pub code: ErrorKind,
    pub message: String,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct ReleaseInfo {
    pub installed: String,
    pub latest: Option<String>,
    pub update_available: bool,
    pub project: String,
    pub releases: String,
}

/// Intervals from the monotonic clock. No URL, account or track identifier.
/// Detail is absent when the caller already supplied the part ID.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct ResolutionTiming {
    pub online: bool,
    pub detail_us: Option<i64>,
    pub play_url_us: i64,
    pub selection_us: i64,
}
