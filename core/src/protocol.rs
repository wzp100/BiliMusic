//! Feature contracts live beside the actions they govern. No separate list of platforms in UI code.
use crate::model::*;
use serde::{Deserialize, Serialize};

#[derive(Clone, Serialize, Deserialize, uniffi::Enum)]
#[serde(tag = "kind", rename_all_fields = "camelCase")]
pub enum Command {
    /// Request current module snapshots (e.g. a recreated window).
    Snapshot,
    Cancel {
        request: i64,
    },
    /// @feature playback.play
    /// @feature playback.album all via=playback.play
    /// @feature playback.metadata all via=playback.play
    Play {
        track: Track,
    },
    /// @feature playback.all
    PlayAll {
        tracks: Vec<Track>,
        index: i32,
    },
    /// @feature playback.pause
    Pause,
    /// @feature playback.resume
    Resume,
    /// @feature playback.next
    /// @feature playback.rapid_switch all via=playback.next,playback.next
    Next,
    /// @feature playback.previous
    Previous,
    /// @feature playback.seek
    Seek {
        position_ms: i64,
    },
    /// @feature playback.shuffle
    ToggleShuffle,
    /// @feature playback.repeat
    CycleRepeat,
    /// @feature playback.volume
    SetVolume {
        volume: f64,
    },
    /// @feature playback.mute
    ToggleMute,
    /// @feature playback.queue.add
    Enqueue {
        track: Track,
    },
    /// @feature playback.queue.next
    PlayNext {
        track: Track,
    },
    /// @feature playback.queue.select
    SelectItem {
        key: i64,
    },
    /// @feature playback.queue.move
    MoveItem {
        key: i64,
        to: i32,
    },
    /// @feature queue.remove.selected
    /// @feature playback.queue.remove
    RemoveItems {
        keys: Vec<i64>,
    },
    /// @feature playback.queue.clear
    ClearQueue,
    Feedback {
        instance: i64,
        signal: AudioSignal,
        value: i64,
    },

    /// @feature lyrics.search
    SearchLyrics {
        query: String,
    },
    /// @feature lyrics.select
    SelectLyrics {
        id: String,
    },
    /// @feature lyrics.subtitle
    Subtitles,
    /// @feature lyrics.offset
    SetOffset {
        offset_ms: i64,
    },
    /// @feature lyrics.retry
    RetryLyrics,
    /// @feature lyrics.seek
    SeekLine {
        index: i32,
    },
    /// @feature lyrics.import
    ImportLyrics {
        text: String,
    },

    /// @feature playback.artist
    /// @feature playback.mini.artist
    Browse {
        feed: Feed,
        query: String,
    },
    /// @feature library.refresh
    RefreshCatalog,
    /// @feature search.more
    LoadMore,
    /// @feature search.history
    ClearSearches,
    /// @feature library.favorite
    Favorite {
        track: Track,
    },
    /// @feature library.recent
    ClearRecent,
    /// @feature library.playlist.create
    CreatePlaylist {
        name: String,
        description: String,
    },
    /// @feature library.playlist.edit
    EditPlaylist {
        id: String,
        name: String,
        description: String,
    },
    /// @feature library.playlist.delete
    DeletePlaylist {
        id: String,
    },
    /// @feature library.playlist.add
    AddTracks {
        id: String,
        tracks: Vec<Track>,
    },
    /// @feature library.playlist.remove
    RemoveTracks {
        id: String,
        ids: Vec<String>,
    },
    /// @feature library.playlist.import
    ImportLibrary {
        json: String,
    },
    /// @feature library.playlist.export
    ExportPlaylists,
    /// @feature library.folder.import
    ImportFolder {
        folder: String,
        playlist: String,
    },
    /// @feature playback.folder
    PlayFolder {
        folder: String,
    },
    /// @feature library.folder.add
    AddToFolder {
        folder: String,
        track: Track,
    },

    /// @feature download.start
    DownloadTrack {
        track: Track,
    },
    /// @feature download.cancel
    CancelDownload {
        id: String,
    },
    /// @feature download.delete
    DeleteDownload {
        id: String,
    },
    /// @feature download.clear
    ClearDownloads,
    /// @feature download.directory
    UseMusicFolder,
    /// @feature download.move
    MoveDownloads,
    /// @feature download.retry
    RetryDownload {
        id: String,
    },

    /// @feature auth.qr
    LoginQr,
    /// @feature auth.captcha
    BeginVerification,
    CompleteVerification {
        challenge: String,
        validate: String,
        seccode: String,
    },
    /// @feature auth.sms
    SendSms {
        country: String,
        phone: String,
    },
    LoginSms {
        code: String,
    },
    /// @feature auth.password
    LoginPassword {
        username: String,
        password: String,
    },
    /// @feature auth.refresh
    RefreshSession,
    /// @feature auth.logout
    Logout,

    /// @feature sync.configure
    ConfigureDav {
        endpoint: String,
        username: String,
        password: String,
    },
    /// @feature sync.test
    /// @feature sync.upload
    /// @feature sync.download
    /// @feature sync.webdav
    Synchronize {
        mode: SyncMode,
    },
    /// @feature settings.theme
    /// @feature settings.sidebar
    /// @feature settings.quality
    /// @feature settings.autoplay
    /// @feature settings.lyrics
    /// @feature settings.download
    /// @feature settings.autosync
    SaveSettings {
        settings: Settings,
    },
    /// @feature settings.update
    CheckRelease,
    /// Visibility hint from a native catalog view, including tab changes.
    CatalogVisibility {
        visible: bool,
    },
    /// Save lifecycle boundaries without a periodic background timer.
    Background,
    Foreground,
    /// Report failure to persist an opaque value to system secure storage.
    VaultFailed,
    /// @feature playback.comments.return all via=playback.comments,panel.close
    CommentPage {
        query: String,
        append: bool,
    },
}

#[derive(Clone, PartialEq, Serialize, Deserialize, uniffi::Enum)]
#[serde(tag = "kind", rename_all_fields = "camelCase")]
pub enum CoreEvent {
    /// @feature playback.restore
    Playback {
        state: PlaybackState,
    },
    Queue {
        items: Vec<QueueItem>,
    },
    Position {
        instance: i64,
        position_ms: i64,
        duration_ms: i64,
    },
    Audio {
        action: AudioAction,
    },
    /// @feature lyrics.display
    Lyrics {
        state: LyricsState,
    },
    Line {
        instance: i64,
        index: Option<i32>,
    },
    Offset {
        offset_ms: i64,
    },
    Candidates {
        items: Vec<Candidate>,
    },
    Library {
        state: LibraryState,
    },
    Downloads {
        items: Vec<Download>,
    },
    DownloadProgress {
        id: String,
        progress: f64,
    },
    Results {
        page: Catalog,
    },
    Auth {
        state: AuthState,
    },
    /// Sensitive. Pass to the platform vault immediately. Never log this event.
    Vault {
        value: String,
    },
    /// @feature sync.conflict.merge core
    Sync {
        state: SyncState,
    },
    Preferences {
        settings: Settings,
    },
    Version {
        info: ReleaseInfo,
    },
    Exported {
        json: String,
    },
    Busy {
        request: i64,
        active: bool,
    },
    Notice {
        message: String,
    },
    Failed {
        request: i64,
        error: Failure,
    },
    /// Emitted once before handing a resolved source to the decoder.
    SourceResolved {
        instance: i64,
        timing: ResolutionTiming,
    },
    CommentResults {
        page: Catalog,
    },
    /// The initial snapshot is complete, including empty sections. Emitted once
    /// per installation. A later Snapshot request never reopens the UI.
    Initialized,
}

// Payloads may contain vault secrets, signed URLs and private listening history.
impl std::fmt::Debug for CoreEvent {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(match self {
            Self::Playback { .. } => "Playback",
            Self::Queue { .. } => "Queue",
            Self::Position { .. } => "Position",
            Self::Audio { .. } => "Audio",
            Self::Lyrics { .. } => "Lyrics",
            Self::Line { .. } => "Line",
            Self::Offset { .. } => "Offset",
            Self::Candidates { .. } => "Candidates",
            Self::Library { .. } => "Library",
            Self::Downloads { .. } => "Downloads",
            Self::DownloadProgress { .. } => "DownloadProgress",
            Self::Results { .. } => "Results",
            Self::Auth { .. } => "Auth",
            Self::Vault { .. } => "Vault",
            Self::Sync { .. } => "Sync",
            Self::Preferences { .. } => "Preferences",
            Self::Version { .. } => "Version",
            Self::Exported { .. } => "Exported",
            Self::Busy { .. } => "Busy",
            Self::Notice { .. } => "Notice",
            Self::Failed { .. } => "Failed",
            Self::SourceResolved { .. } => "SourceResolved",
            Self::CommentResults { .. } => "CommentResults",
            Self::Initialized => "Initialized",
        })
    }
}
