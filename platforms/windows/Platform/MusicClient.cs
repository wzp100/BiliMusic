using BiliMusic.Core;
using Microsoft.UI.Dispatching;

namespace BiliMusic;

/// Single owner of the native handle and reader. Only module projections live in
/// the client. Deliver one event at a time so sleeping windows cannot pile up work.
internal sealed class MusicClient : IDisposable
{
    private readonly Client core;
    private readonly Installation install;
    private readonly DispatcherQueue ui;
    private readonly AudioEngine engine;
    private volatile bool ready, closed;
    private bool started;
    private string? workerFailure;
    public bool IsReady => ready && !closed;
    public string? TerminalError { get; private set; }
    public event Action<CoreEvent>? Changed;
    public event Action<string>? Notice;
    public event Action<string>? Stopped;
    public PlaybackState? Player { get; private set; }
    public ResolutionTiming? Resolution { get; private set; }
    public long Position { get; private set; }
    public long Duration { get; private set; }
    public QueueItem[] Queue { get; private set; } = [];
    public LibraryState? Library { get; private set; }
    public LyricsState? Lyrics { get; private set; }
    public int? Line { get; private set; }
    public long Offset { get; private set; }
    public Candidate[] Candidates { get; private set; } = [];
    public AuthState? Auth { get; private set; }
    public SyncState? Sync { get; private set; }
    public Settings? Preferences { get; private set; }
    public Catalog? Page { get; private set; }
    public Catalog? CommentPage { get; private set; }
    public Download[] Downloads { get; private set; } = [];
    public Dictionary<string, double> Progress { get; } = new();
    public HashSet<long> Pending { get; } = [];
    public ReleaseInfo? VersionInfo { get; private set; }
    public string? Exported { get; set; }

    public MusicClient(DispatcherQueue dispatcher, Installation installation)
    {
        ui = dispatcher;
        install = installation;
        core = new Client(install.Root, install.Vault, install.Legacy);
        engine = new AudioEngine(ui, command => Dispatch(command), message => Notice?.Invoke(message));
    }

    public void Start()
    {
        if (closed || started) return;
        started = true;
        _ = Task.Run(Consume);
    }

    public long? Send(Command command) => IsReady ? Dispatch(command) : null;

    private long? Dispatch(Command command)
    {
        if (closed) return null;
        try { return core.Send(command); }
        catch (ObjectDisposedException) when (closed) { }
        catch (InvalidOperationException)
        {
            ui.TryEnqueue(() => { if (!closed) Notice?.Invoke("操作未送达，请稍后重试"); });
        }
        return null;
    }

    private async Task Consume()
    {
        try
        {
            while (!closed && core.Read() is { } update)
            {
                if (update is CoreEvent.Vault vault)
                {
                    try { install.Persist(vault.Value); }
                    catch { Dispatch(new Command.VaultFailed()); }
                    continue;
                }
                var done = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
                if (!ui.TryEnqueue(() =>
                {
                    try { if (!closed) Apply(update); }
                    finally { done.TrySetResult(); }
                })) return;
                await done.Task.ConfigureAwait(false);
            }
            if (!closed) ui.TryEnqueue(() => StopUnexpectedly("共享核心已停止运行"));
        }
        catch (Exception)
        {
            if (!closed) ui.TryEnqueue(() => StopUnexpectedly("无法读取共享核心的状态"));
        }
    }

    private void StopUnexpectedly(string reason)
    {
        // Dispose can win the race with an already queued end-of-stream.
        if (closed) return;
        TerminalError = workerFailure ?? reason;
        try { Dispose(); }
        finally { Stopped?.Invoke(TerminalError); }
    }

    private void Apply(CoreEvent update)
    {
        if (ready) workerFailure = null;
        switch (update)
        {
            case CoreEvent.Playback(var state):
                if (Player?.Instance != state.Instance) Resolution = null;
                Player = state;
                Position = state.PositionMs;
                Duration = state.DurationMs;
                engine.Update(state);
                break;
            case CoreEvent.SourceResolved(var instance, var timing):
                if (instance == Player?.Instance) Resolution = timing;
                return;
            case CoreEvent.Audio(var action): engine.Execute(action); return;
            case CoreEvent.Position(var instance, var position, var duration):
                if (instance != Player?.Instance) return;
                Position = position;
                Duration = duration;
                break;
            case CoreEvent.Queue(var items): Queue = items; break;
            case CoreEvent.Library(var value): Library = value; break;
            case CoreEvent.Lyrics(var value):
                Lyrics = value;
                Line = value.ActiveIndex;
                Offset = value.OffsetMs;
                break;
            case CoreEvent.Line(var instance, var index):
                if (instance != Player?.Instance) return;
                Line = index;
                break;
            case CoreEvent.Offset(var ms): Offset = ms; break;
            case CoreEvent.Candidates(var values): Candidates = values; break;
            case CoreEvent.Downloads(var values):
                Downloads = values;
                Progress.Clear();
                foreach (var item in values) Progress[item.Track.Id] = item.Progress;
                break;
            case CoreEvent.DownloadProgress(var id, var progress): Progress[id] = progress; break;
            case CoreEvent.Results(var page): Page = page; break;
            case CoreEvent.CommentResults(var page): CommentPage = page; break;
            case CoreEvent.Auth(var value): Auth = value; break;
            case CoreEvent.Sync(var value): Sync = value; break;
            case CoreEvent.Preferences(var settings): Preferences = settings; break;
            case CoreEvent.Version(var info): VersionInfo = info; break;
            case CoreEvent.Exported(var json): Exported = json; break;
            case CoreEvent.Notice(var message): Notice?.Invoke(message); return;
            case CoreEvent.Failed(var request, var failure):
                // Request zero can be a recoverable migration warning or the
                // final error of the core worker. A warning precedes a snapshot.
                if (request == 0) workerFailure = failure.Message;
                if (ready || request != 0) Notice?.Invoke(failure.Message);
                return;
            case CoreEvent.Busy(var request, var active):
                if (active) Pending.Add(request); else Pending.Remove(request);
                break;
        }
        if (!ready)
        {
            // Consume projections immediately, but only Rust knows when the
            // initial snapshot is complete, including a brand new library.
            if (update is not CoreEvent.Initialized) return;
            ready = true;
            if (!install.Isolated) Send(new Command.Browse(Feed.Ranking, ""));
            var warning = install.Warning;
            if (workerFailure != null)
                warning = (warning == null ? "" : warning + "\n") + "旧版数据未完全导入，原文件已保留。" + workerFailure;
            workerFailure = null;
            if (warning != null) Notice?.Invoke(warning);
        }
        Changed?.Invoke(update);
    }

    public void Dispose()
    {
        if (closed) return;
        closed = true;
        try { engine.Dispose(); }
        finally { core.Dispose(); }
    }
}
