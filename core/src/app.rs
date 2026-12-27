//! Single-writer actor. Native calls only enqueue commands. Consumers block
//! on a condition variable and do not need to poll while the device is idle.
use crate::{
    auth::*,
    library::{now, Library},
    lyrics::{self, providers::OptionData},
    network::Api,
    playback::{Effect, Player},
    search::{Cursor, Page},
    storage::Store,
    sync::{dav::WebDav, Payload},
    *,
};
use std::{
    collections::{HashMap, VecDeque},
    future::Future,
    path::PathBuf,
    sync::{
        atomic::{AtomicBool, AtomicI64, Ordering},
        Arc, Condvar, Mutex,
    },
    time::Duration,
};
use tokio::{
    sync::mpsc::{unbounded_channel, UnboundedReceiver, UnboundedSender},
    task::JoinHandle,
};
mod actions;
mod jobs;
mod player;

#[derive(Default)]
struct Events {
    inner: Mutex<(VecDeque<CoreEvent>, bool)>,
    available: Condvar,
}
impl Events {
    fn send(&self, event: CoreEvent) {
        let mut q = self.inner.lock().unwrap();
        if q.1 {
            return;
        }
        // Coalesce high-frequency updates while a window is suspended.
        match &event {
            CoreEvent::Position { .. } => q.0.retain(|e| !matches!(e, CoreEvent::Position { .. })),
            CoreEvent::Line { .. } => q.0.retain(|e| !matches!(e, CoreEvent::Line { .. })),
            CoreEvent::DownloadProgress { id, .. } => {
                q.0.retain(|e| !matches!(e,CoreEvent::DownloadProgress{id:key,..} if key==id))
            }
            _ => {}
        }
        q.0.push_back(event);
        self.available.notify_one();
    }
    fn recv(&self, timeout: Option<Duration>) -> Option<CoreEvent> {
        let mut q = self.inner.lock().unwrap();
        if let Some(timeout) = timeout {
            q = self
                .available
                .wait_timeout_while(q, timeout, |q| q.0.is_empty() && !q.1)
                .unwrap()
                .0;
        } else {
            q = self
                .available
                .wait_while(q, |q| q.0.is_empty() && !q.1)
                .unwrap();
        }
        q.0.pop_front()
    }
    fn worker_finished(&self, result: Result<()>) {
        if let Err(error) = result {
            self.send(CoreEvent::Failed {
                request: 0,
                error: error.into(),
            });
        }
        self.finish();
    }
    fn finish(&self) {
        self.inner.lock().unwrap().1 = true;
        self.available.notify_all();
    }
}

#[derive(uniffi::Object)]
pub struct MusicCore {
    sender: UnboundedSender<Message>,
    events: Arc<Events>,
    sequence: AtomicI64,
    closed: AtomicBool,
    worker: Mutex<Option<std::thread::JoinHandle<()>>>,
}

#[uniffi::export]
impl MusicCore {
    /// Pass an opaque vault document from system secure storage and an optional
    /// legacy preferences snapshot. Never log either argument.
    #[uniffi::constructor]
    pub fn new(directory: String, vault: String, legacy: String) -> Arc<Self> {
        let (sender, rx) = unbounded_channel();
        let events = Arc::new(Events::default());
        let thread_events = events.clone();
        let tx = sender.clone();
        let worker = std::thread::Builder::new()
            .name("bilimusic-core".into())
            .spawn(move || {
                let run = || -> Result<()> {
                    let runtime = tokio::runtime::Builder::new_current_thread()
                        .enable_all()
                        .build()?;
                    runtime.block_on(async {
                        let mut app = App::open(
                            PathBuf::from(directory),
                            vault,
                            legacy,
                            tx,
                            thread_events.clone(),
                        )?;
                        app.run(rx).await
                    })
                };
                // Never reuse actor state after unwinding. Losing the worker
                // must wake a blocking native subscriber on every exit path.
                let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(run))
                    .unwrap_or(Err(Error::Closed));
                thread_events.worker_finished(result);
            });
        let worker = match worker {
            Ok(handle) => Some(handle),
            Err(error) => {
                events.worker_finished(Err(Error::Io(error)));
                None
            }
        };
        Arc::new(Self {
            sender,
            events,
            sequence: AtomicI64::new(1),
            closed: AtomicBool::new(false),
            worker: Mutex::new(worker),
        })
    }
    /// Positive request ID, or zero after shutdown. Cancel asynchronous work by ID.
    pub fn dispatch(&self, command: Command) -> i64 {
        if self.closed.load(Ordering::Acquire) {
            return 0;
        }
        let id = self.sequence.fetch_add(1, Ordering::Relaxed);
        if self
            .sender
            .send(Message::Command(id, Box::new(command)))
            .is_err()
        {
            0
        } else {
            id
        }
    }
    /// One background reader per handle. Shutdown unblocks the reader.
    pub fn next_event(&self) -> Option<CoreEvent> {
        self.events.recv(None)
    }
    pub fn shutdown(&self) {
        if !self.closed.swap(true, Ordering::AcqRel) {
            let _ = self.sender.send(Message::Shutdown);
            if let Some(worker) = self.worker.lock().unwrap().take() {
                let _ = worker.join();
            }
            self.events.finish();
        }
    }
}
impl MusicCore {
    pub fn receive_timeout(&self, timeout: Duration) -> Option<CoreEvent> {
        self.events.recv(Some(timeout))
    }
}
impl Drop for MusicCore {
    fn drop(&mut self) {
        self.shutdown();
    }
}

#[derive(Clone, Hash, Debug, PartialEq, Eq)]
enum Lane {
    Source,
    Album,
    Metadata,
    FolderRead,
    Relocation,
    Release,
    PlaylistImport,
    Lyrics,
    Candidates,
    Catalog,
    Comments,
    FolderRefresh,
    Login,
    Sync,
    Auto,
    Folder,
    Download(String),
}
impl Lane {
    fn visible(&self) -> bool {
        matches!(
            self,
            Self::Catalog
                | Self::Comments
                | Self::Login
                | Self::FolderRead
                | Self::Relocation
                | Self::Release
                | Self::PlaylistImport
                | Self::Folder
                | Self::Sync
                | Self::Candidates
        )
    }
}
enum Completion {
    Source(playback::source::Source),
    Album(i64, Vec<Track>),
    Metadata(i64, Track),
    Folder(Vec<Track>, Option<String>),
    Moved(download::relocate::Move),
    Version(ReleaseInfo),
    Lyrics(LyricsState, bool),
    Candidates(Vec<OptionData>),
    Catalog(Page, bool),
    Login(Box<Session>),
    Sync(Option<Payload>, SyncMode, u64),
    SyncDue,
    Added,
    Download(Download),
}
enum Progress {
    Auth(AuthState),
    Bytes(f64),
}
enum Message {
    Command(i64, Box<Command>),
    Done(Lane, u64, Box<Result<Completion>>),
    Update(Lane, u64, Progress),
    Boundary(i64, u64, i64),
    Shutdown,
}
struct Job {
    request: i64,
    generation: u64,
    handle: JoinHandle<()>,
}
struct Updates {
    sender: UnboundedSender<Message>,
    lane: Lane,
    generation: u64,
}
impl Updates {
    fn send(&self, progress: Progress) {
        let _ = self.sender.send(Message::Update(
            self.lane.clone(),
            self.generation,
            progress,
        ));
    }
}
#[derive(Default)]
struct CatalogState {
    page: Option<Page>,
    failed_at: Option<tokio::time::Instant>,
}

struct App {
    root: PathBuf,
    db: Store,
    device: String,
    library: Library,
    revision: u64,
    player: Player,
    shuffle_changed: bool,
    checkpoint: i64,
    lyrics: LyricsState,
    candidates: Vec<OptionData>,
    boundary: Option<JoinHandle<()>>,
    timeline_version: u64,
    settings: Settings,
    version: ReleaseInfo,
    session: Session,
    vault: Vault,
    sync: SyncState,
    auto_sync_pending: bool,
    downloads: Vec<Download>,
    catalog: CatalogState,
    comments: CatalogState,
    catalog_visible: bool,
    foreground: bool,
    sender: UnboundedSender<Message>,
    events: Arc<Events>,
    jobs: HashMap<Lane, Job>,
    generation: u64,
}
impl App {
    fn read_downloads(
        db: &Store,
        root: &std::path::Path,
        interrupted: bool,
    ) -> Result<Vec<Download>> {
        let mut downloads = db.downloads()?;
        for d in &mut downloads {
            if (interrupted && matches!(d.status, Transfer::Queued | Transfer::Downloading))
                || d.status == Transfer::Complete && download::offline(d, root).is_none()
            {
                d.status = Transfer::Failed;
            }
        }
        Ok(downloads)
    }
    fn open(
        root: PathBuf,
        vault: String,
        legacy: String,
        sender: UnboundedSender<Message>,
        events: Arc<Events>,
    ) -> Result<Self> {
        if !root.is_absolute() {
            return Err(Error::Invalid("请传入应用数据目录的绝对路径"));
        }
        let db = Store::open(&root)?;
        #[cfg(any(target_os = "macos", target_os = "windows"))]
        if let Err(e) = db.migrate_desktop(&root) {
            events.send(CoreEvent::Failed {
                request: 0,
                error: e.into(),
            });
        }
        if !legacy.trim().is_empty() {
            if let Err(e) = db.import_preferences(&legacy) {
                events.send(CoreEvent::Failed {
                    request: 0,
                    error: e.into(),
                });
            }
        }
        let vault = Vault::open(&vault)?;
        let api = Api::for_app(&vault.cookies, &root)?;
        let sync = SyncState {
            configured: !vault.dav_password.is_empty()
                && WebDav::new(&vault.dav_url, &vault.dav_user, &vault.dav_password).is_ok(),
            endpoint: vault.dav_url.clone(),
            username: vault.dav_user.clone(),
            last_sync: db.read("last_sync")?,
            ..Default::default()
        };
        let downloads = Self::read_downloads(&db, &root, true)?;
        Ok(Self {
            device: db.device_id()?,
            player: db.player()?,
            library: db.library()?,
            settings: db.read("settings")?,
            version: ReleaseInfo::local(),
            db,
            root,
            vault,
            session: Session {
                api,
                login: Login::default(),
            },
            revision: 0,
            sync,
            auto_sync_pending: false,
            downloads,
            catalog: CatalogState::default(),
            comments: CatalogState::default(),
            catalog_visible: false,
            foreground: true,
            checkpoint: 0,
            shuffle_changed: false,
            lyrics: Default::default(),
            candidates: vec![],
            boundary: None,
            timeline_version: 0,
            sender,
            events,
            jobs: HashMap::new(),
            generation: 0,
        })
    }
    fn emit(&self, e: CoreEvent) {
        self.events.send(e)
    }
    fn library_changed(&self) {
        self.emit(CoreEvent::Library {
            state: self.library.state.clone(),
        });
    }
    fn downloads_changed(&self) {
        self.emit(CoreEvent::Downloads {
            items: self.downloads.clone(),
        });
    }
    fn sync_changed(&self) {
        self.emit(CoreEvent::Sync {
            state: self.sync.clone(),
        });
    }
    // A comment panel and a regular Browse(Comments) both use Feed::Comments.
    // Route by the originating job so their cursors and results never mix.
    fn catalog_state(&mut self, lane: &Lane) -> &mut CatalogState {
        match lane {
            Lane::Comments => &mut self.comments,
            Lane::Catalog | Lane::FolderRefresh => &mut self.catalog,
            _ => unreachable!("not a catalog job"),
        }
    }
    fn emit_page(&self, lane: &Lane, page: Catalog) {
        self.emit(if *lane == Lane::Comments {
            CoreEvent::CommentResults { page }
        } else {
            CoreEvent::Results { page }
        });
    }
    fn snapshot(&self) {
        self.emit(CoreEvent::Version {
            info: self.version.clone(),
        });
        self.emit(CoreEvent::Preferences {
            settings: self.settings.clone(),
        });
        self.emit(CoreEvent::Auth {
            state: self.session.login.state.clone(),
        });
        self.library_changed();
        self.emit(self.player.queue());
        self.emit(CoreEvent::Playback {
            state: self.player.state.clone(),
        });
        self.emit(CoreEvent::Lyrics {
            state: self.lyrics.clone(),
        });
        self.downloads_changed();
        self.sync_changed();
        if let Some(p) = &self.catalog.page {
            self.emit_page(&Lane::Catalog, p.catalog.clone());
        }
        if let Some(p) = &self.comments.page {
            self.emit_page(&Lane::Comments, p.catalog.clone());
        }
    }
    async fn run(&mut self, mut rx: UnboundedReceiver<Message>) -> Result<()> {
        let effects = self.player.restore(self.settings.auto_play);
        self.snapshot();
        self.emit(CoreEvent::Initialized);
        self.effects(0, effects)?;
        if self.player.current().is_some() && self.lyrics.track_id.is_empty() {
            self.prepare_lyrics(0, false)?;
        }
        if self.session.api.cookie("SESSDATA").is_some() {
            self.command(0, Command::RefreshSession)?;
        }
        self.schedule_sync();
        while let Some(message) = rx.recv().await {
            let (id, result, completed) = match message {
                Message::Shutdown => break,
                Message::Command(id, cmd) => (id, self.command(id, *cmd), None),
                Message::Boundary(instance, version, target) => {
                    if self.timeline_version == version
                        && self.player.state.instance == instance
                        && self.player.state.phase == Phase::Playing
                    {
                        self.line(target);
                    }
                    continue;
                }
                Message::Update(lane, generation, progress) => {
                    if self.current_job(&lane, generation) {
                        self.update(lane, progress);
                    }
                    continue;
                }
                Message::Done(lane, generation, result) => {
                    if !self.current_job(&lane, generation) {
                        continue;
                    }
                    let job = self.jobs.remove(&lane).unwrap();
                    let outcome = self.finish(lane.clone(), job.request, *result);
                    (job.request, outcome, Some(lane))
                }
            };
            if let Err(error) = result {
                self.emit(CoreEvent::Failed {
                    request: id,
                    error: error.into(),
                });
            }
            // Clients can render the terminal data or failure before
            // dismissing their loading indicators.
            if let Some(lane) = completed {
                self.busy(&lane, id, false);
            }
        }
        for (_, job) in self.jobs.drain() {
            job.handle.abort();
        }
        if let Some(timer) = self.boundary.take() {
            timer.abort();
        }
        self.db.save_player(&self.player)?;
        Ok(())
    }
}

#[cfg(all(test, debug_assertions, feature = "test-transport"))]
mod tests {
    use super::*;

    #[tokio::test(start_paused = true)]
    async fn comment_paging_suppresses_reentry_and_throttles_only_its_own_retries() {
        let root = tempfile::tempdir().unwrap();
        std::fs::write(root.path().join("offline.test"), "offline-v1").unwrap();
        let (tx, _rx) = unbounded_channel();
        let mut app = App::open(
            root.path().to_owned(),
            String::new(),
            String::new(),
            tx,
            Arc::default(),
        )
        .unwrap();
        for (lane, feed, query) in [
            (Lane::Catalog, Feed::Videos, "雨"),
            (Lane::Comments, Feed::Comments, "6061"),
        ] {
            let page = app
                .session
                .api
                .browse(feed, query, Cursor::default())
                .await
                .unwrap();
            assert!(page.catalog.has_more);
            app.finish(lane, 0, Ok(Completion::Catalog(page, false)))
                .unwrap();
        }
        let more = Command::CommentPage {
            query: "6061".into(),
            append: true,
        };
        app.command(1, more.clone()).unwrap();
        app.command(2, more.clone()).unwrap();
        let job = app.jobs.remove(&Lane::Comments).unwrap();
        assert_eq!(job.request, 1);
        job.handle.abort();
        assert!(matches!(
            app.finish(Lane::Comments, job.request, Err(Error::Network)),
            Err(Error::Network)
        ));
        app.command(3, more.clone()).unwrap();
        assert!(!app.jobs.contains_key(&Lane::Comments));
        app.command(4, Command::LoadMore).unwrap();
        assert_eq!(app.jobs[&Lane::Catalog].request, 4);
        tokio::time::advance(Duration::from_millis(800)).await;
        app.command(5, more).unwrap();
        let old = app.jobs[&Lane::Comments].generation;
        app.command(
            6,
            Command::CommentPage {
                query: "1000".into(),
                append: false,
            },
        )
        .unwrap();
        assert!(!app.current_job(&Lane::Comments, old));
        assert_eq!(app.jobs[&Lane::Catalog].request, 4);
        app.clear_account_pages();
        assert!(app.catalog.page.is_none() && app.comments.page.is_none());
        assert!(app.jobs.is_empty());
    }

    #[tokio::test(start_paused = true)]
    async fn sync_deferred_work_runs_once_without_retrying_failures() {
        let root = tempfile::tempdir().unwrap();
        let (tx, mut rx) = unbounded_channel();
        let mut app = App::open(
            root.path().to_owned(),
            String::new(),
            String::new(),
            tx,
            Arc::default(),
        )
        .unwrap();
        app.command(
            1,
            Command::ConfigureDav {
                endpoint: "https://sync.bilimusic.invalid/backup".into(),
                username: "listener".into(),
                password: "example".into(),
            },
        )
        .unwrap();
        // Adding a server alone must not write to it on a fresh install.
        assert!(!app.settings.auto_sync);
        assert!(!app.jobs.contains_key(&Lane::Auto));
        tokio::time::advance(Duration::from_secs(5)).await;
        assert!(rx.try_recv().is_err());
        app.command(
            2,
            Command::SaveSettings {
                settings: Settings {
                    auto_sync: true,
                    ..app.settings.clone()
                },
            },
        )
        .unwrap();
        assert!(app.jobs.contains_key(&Lane::Auto));

        let mut complete = async |app: &mut App, expected: Lane, network_failure: bool| {
            let Some(Message::Done(lane, generation, result)) =
                tokio::time::timeout(Duration::from_secs(4), rx.recv())
                    .await
                    .unwrap()
            else {
                panic!("missing job completion")
            };
            assert_eq!(lane, expected);
            assert!(app.current_job(&lane, generation));
            let job = app.jobs.remove(&lane).unwrap();
            if network_failure {
                assert!(matches!(
                    app.finish(lane, job.request, Err(Error::Network)),
                    Err(Error::Network)
                ));
            } else {
                app.finish(lane, job.request, *result).unwrap();
            }
        };

        // A connection test cannot satisfy a pending automatic merge.
        app.synchronize(3, SyncMode::Test).unwrap();
        complete(&mut app, Lane::Sync, false).await;
        complete(&mut app, Lane::Auto, false).await;
        assert!(app.sync.running);
        for (id, name) in [(4, "本地编辑一"), (5, "本地编辑二")] {
            app.command(
                id,
                Command::CreatePlaylist {
                    name: name.into(),
                    description: String::new(),
                },
            )
            .unwrap();
        }
        assert!(!app.jobs.contains_key(&Lane::Auto));
        // Two edits during the request justify a single new merge, even if
        // the first fails. Failure alone must never start a retry loop.
        complete(&mut app, Lane::Sync, true).await;
        complete(&mut app, Lane::Auto, false).await;
        complete(&mut app, Lane::Sync, true).await;
        assert_eq!(app.library.state.playlists.len(), 2);
        assert!(!app.sync.running);
        assert!(app.jobs.is_empty());
        tokio::time::advance(Duration::from_secs(60)).await;
        assert!(rx.try_recv().is_err());
    }

    #[tokio::test(start_paused = true)]
    async fn folder_refresh_only_runs_while_visible() {
        let root = tempfile::tempdir().unwrap();
        std::fs::write(root.path().join("offline.test"), "offline-v1").unwrap();
        let (tx, mut rx) = unbounded_channel();
        let mut app = App::open(
            root.path().to_owned(),
            String::new(),
            String::new(),
            tx,
            Arc::default(),
        )
        .unwrap();
        let page = app
            .session
            .api
            .browse(Feed::Folders, "", Cursor::default())
            .await
            .unwrap();
        assert_eq!(page.catalog.details[0].title, "公开收藏夹");
        app.finish(Lane::Catalog, 1, Ok(Completion::Catalog(page, false)))
            .unwrap();
        assert!(!app.jobs.contains_key(&Lane::FolderRefresh));
        app.command(2, Command::CatalogVisibility { visible: true })
            .unwrap();
        tokio::task::yield_now().await;
        tokio::time::advance(Duration::from_secs(59)).await;
        assert!(rx.try_recv().is_err());
        app.command(3, Command::Background).unwrap();
        tokio::time::advance(Duration::from_secs(180)).await;
        assert!(!app.jobs.contains_key(&Lane::FolderRefresh));
        assert!(rx.try_recv().is_err());
        app.command(4, Command::Foreground).unwrap();
        let Some(Message::Done(lane, generation, result)) = rx.recv().await else {
            panic!("expected auto refresh")
        };
        assert_eq!(lane, Lane::FolderRefresh);
        assert!(app.current_job(&lane, generation));
        app.jobs.remove(&lane);
        app.finish(lane, 0, *result).unwrap();
        assert_eq!(
            app.catalog.page.as_ref().unwrap().catalog.details[0].title,
            "更新后的收藏夹"
        );
        assert!(app.jobs.contains_key(&Lane::FolderRefresh));
        app.command(5, Command::CatalogVisibility { visible: false })
            .unwrap();
        assert!(!app.jobs.contains_key(&Lane::FolderRefresh));
    }

    #[test]
    fn vault_debug_is_redacted() {
        let event = CoreEvent::Vault {
            value: "secret".into(),
        };
        assert_eq!(format!("{event:?}"), "Vault");
    }
}
