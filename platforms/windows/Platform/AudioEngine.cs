using BiliMusic.Core;
using Microsoft.UI.Dispatching;
using Windows.Media;
using Windows.Media.Audio;
using Windows.Media.Core;
using Windows.Media.Playback;
using Windows.Storage;
using Windows.Storage.Streams;

namespace BiliMusic;

internal sealed partial class AudioEngine(DispatcherQueue ui, Action<Command> send, Action<string> notify) : IDisposable
{
    private MediaPlayer? player;
    private MediaSource? source;
    private IRandomAccessStream? input;
    private DecoderStream? decoder;
    private Action? detachPlayer;
    private Action? detachFocus;
    private Action? detachControls;
    private SystemMediaTransportControls? controls;
    private Track? published;
    private bool mediaWarning;
    private long instance;
    private PlaybackState? latest;

    // Compiled out of the production app. Only the isolated debug UI runner
    // enables reporting, and only operation names and HRESULTs are recorded.
    static partial void Report(string operation, int error = 0);

    public void Execute(AudioAction action)
    {
        if (action.Op != AudioOp.Load && action.Instance != instance) return;
        try
        {
            switch (action.Op)
            {
                case AudioOp.Load:
                    Retire();
                    Load(action);
                    break;
                case AudioOp.Play: player?.Play(); break;
                case AudioOp.Pause:
                    player?.Pause();
                    send(new Command.Feedback(action.Instance, AudioSignal.Paused, 0));
                    break;
                case AudioOp.Stop: Retire(); break;
                case AudioOp.Volume:
                    if (player != null) player.Volume = action.Volume;
                    break;
                case AudioOp.Seek:
                    if (player != null) player.PlaybackSession.Position = TimeSpan.FromMilliseconds(action.PositionMs);
                    break;
            }
        }
        catch (Exception error)
        {
            Report(action.Op.ToString(), error.HResult);
            send(new Command.Feedback(action.Instance, AudioSignal.Failed, 0));
        }
    }

    private async void Load(AudioAction action)
    {
        long id = action.Instance;
        void Feedback(AudioSignal signal, long value = 0) => send(new Command.Feedback(id, signal, value));
        try
        {
            instance = id;
            Report("Loading");
            var native = new MediaPlayer { AutoPlay = false, Volume = action.Volume, AudioCategory = MediaPlayerAudioCategory.Media };
            player = native;
            AttachControls(native, id);
            AttachFocus(native, id);
            var session = native.PlaybackSession;
            var timer = ui.CreateTimer();
            timer.Interval = TimeSpan.FromMilliseconds(250);
            void Tick(DispatcherQueueTimer sender, object args)
            {
                if (native == player) Feedback(AudioSignal.Position, (long)session.Position.TotalMilliseconds);
            }
            void Opened(MediaPlayer sender, object args) => ui.TryEnqueue(() =>
            {
                if (native != player) return;
                Feedback(AudioSignal.Duration, (long)session.NaturalDuration.TotalMilliseconds);
                Report("Opened");
                Feedback(AudioSignal.Ready);
            });
            void Ended(MediaPlayer sender, object args) => Feedback(AudioSignal.Ended);
            void Failed(MediaPlayer sender, MediaPlayerFailedEventArgs args)
            {
                if (Volatile.Read(ref instance) != id) return;
                Report($"MediaFailed.{args.Error}", args.ExtendedErrorCode?.HResult ?? 0);
                Feedback(AudioSignal.Failed);
            }
            void DurationChanged(MediaPlaybackSession sender, object args) => ui.TryEnqueue(() =>
            {
                if (native == player) Feedback(AudioSignal.Duration, (long)session.NaturalDuration.TotalMilliseconds);
            });
            void StateChanged(MediaPlaybackSession sender, object args) => ui.TryEnqueue(() =>
            {
                if (native != player) return;
                var state = session.PlaybackState;
                Report($"State.{state}");
                if (state == MediaPlaybackState.Playing)
                {
                    timer.Start();
                    Feedback(AudioSignal.Playing);
                }
                else
                {
                    timer.Stop();
                    if (state == MediaPlaybackState.Buffering) Feedback(AudioSignal.Buffering);
                    // Media Foundation can transition to Paused just before
                    // MediaEnded. Only an explicit pause or focus loss changes
                    // the user's playback intent.
                }
            });
            // WinRT event sources can retain a delegate and its captured
            // MediaPlayer even after a fast replacement or failed load.
            detachPlayer = () =>
            {
                timer.Stop();
                timer.Tick -= Tick;
                native.MediaOpened -= Opened;
                native.MediaEnded -= Ended;
                native.MediaFailed -= Failed;
                session.NaturalDurationChanged -= DurationChanged;
                session.PlaybackStateChanged -= StateChanged;
            };
            timer.Tick += Tick;
            native.MediaOpened += Opened;
            native.MediaEnded += Ended;
            native.MediaFailed += Failed;
            session.NaturalDurationChanged += DurationChanged;
            session.PlaybackStateChanged += StateChanged;
            if (latest != null) Update(latest);

            var url = new Uri(action.Source);
            if (url.IsFile)
            {
                var file = await StorageFile.GetFileFromPathAsync(url.LocalPath);
                if (native != player) return;
                source = MediaSource.CreateFromStorageFile(file);
            }
            else
            {
                var stream = new DecoderStream(action.Source);
                decoder = stream;
                await Task.Run(stream.Prepare);
                if (native != player) return;
                input = stream.AsRandomAccessStream();
                source = MediaSource.CreateFromStream(input, action.Mime);
            }
            native.Source = source;
        }
        catch (Exception error)
        {
            if (instance != id) return;
            Report("Load", error.HResult);
            Retire();
            Feedback(AudioSignal.Failed);
        }
    }

    private void AttachFocus(MediaPlayer native, long id)
    {
        void FocusChanged(AudioStateMonitor sender, object args)
        {
            if (id != Volatile.Read(ref instance)) return;
            SoundLevel level;
            try { level = sender.SoundLevel; }
            catch (Exception error) { Report("FocusRead", error.HResult); return; }
            // Low means system ducking. Only Muted should interrupt playback.
            send(new Command.Feedback(id,
                level == SoundLevel.Muted ? AudioSignal.Interrupted : AudioSignal.ResumeAllowed, 0));
        }

        // An unavailable system monitor should not prevent decoding.
        try
        {
            var focus = native.AudioStateMonitor;
            if (focus == null) return;
            focus.SoundLevelChanged += FocusChanged;
            detachFocus = () => focus.SoundLevelChanged -= FocusChanged;
        }
        catch (Exception error) { Report("FocusAttach", error.HResult); }
    }

    private void AttachControls(MediaPlayer native, long id)
    {
        // Commands from a retired session must not change the next song.
        void Dispatch(Command command) => ui.TryEnqueue(() =>
        {
            if (native == player && latest?.Instance == id) send(command);
        });
        void Pressed(SystemMediaTransportControls sender, SystemMediaTransportControlsButtonPressedEventArgs args)
        {
            switch (args.Button)
            {
                case SystemMediaTransportControlsButton.Play: Dispatch(new Command.Resume()); break;
                case SystemMediaTransportControlsButton.Pause: Dispatch(new Command.Pause()); break;
                case SystemMediaTransportControlsButton.Next: Dispatch(new Command.Next()); break;
                case SystemMediaTransportControlsButton.Previous: Dispatch(new Command.Previous()); break;
            }
        }
        void Requested(SystemMediaTransportControls sender, PlaybackPositionChangeRequestedEventArgs args)
            => Dispatch(new Command.Seek((long)args.RequestedPlaybackPosition.TotalMilliseconds));
        try
        {
            native.CommandManager.IsEnabled = false;
            var system = native.SystemMediaTransportControls;
            system.ButtonPressed += Pressed;
            detachControls = () => system.ButtonPressed -= Pressed;
            system.PlaybackPositionChangeRequested += Requested;
            detachControls += () => system.PlaybackPositionChangeRequested -= Requested;
            detachControls += () => system.IsEnabled = false;
            system.IsPlayEnabled = system.IsPauseEnabled = system.IsNextEnabled = system.IsPreviousEnabled = true;
            system.IsEnabled = true;
            controls = system;
        }
        catch (Exception error) { MediaUnavailable(error); }
    }

    private void MediaUnavailable(Exception error)
    {
        // A shell/SMTC failure must not be reported as a decoder failure,
        // which would reload the source and interrupt otherwise playable audio.
        System.Diagnostics.Debug.WriteLine($"Media controls unavailable (0x{error.HResult:X8})");
        if (mediaWarning) return;
        mediaWarning = true;
        notify("系统媒体控件暂不可用，可继续在应用内播放");
    }

    public void Update(PlaybackState state)
    {
        latest = state;
        if (controls == null || state.Instance != instance || state.Current == null) return;
        try
        {
            controls.PlaybackStatus = state.Phase switch
            {
                Phase.Playing => MediaPlaybackStatus.Playing,
                Phase.Loading or Phase.Buffering => MediaPlaybackStatus.Changing,
                Phase.Paused or Phase.Ready => MediaPlaybackStatus.Paused,
                _ => MediaPlaybackStatus.Stopped
            };
            if (state.DurationMs > 0)
            {
                var end = TimeSpan.FromMilliseconds(state.DurationMs);
                controls.UpdateTimelineProperties(new SystemMediaTransportControlsTimelineProperties
                {
                    StartTime = TimeSpan.Zero, MinSeekTime = TimeSpan.Zero,
                    EndTime = end, MaxSeekTime = end,
                    Position = TimeSpan.FromMilliseconds(Math.Clamp(state.PositionMs, 0, state.DurationMs))
                });
            }
            var track = state.Current.Track;
            if (track == published) return;
            var metadata = controls.DisplayUpdater;
            metadata.Type = MediaPlaybackType.Music;
            metadata.MusicProperties.Title = track.Title;
            metadata.MusicProperties.Artist = track.Artist;
            metadata.MusicProperties.AlbumTitle = track.AlbumTitle ?? "";
            metadata.Thumbnail = Uri.TryCreate(track.CoverUrl, UriKind.Absolute, out var cover) && cover.Scheme == "https"
                ? RandomAccessStreamReference.CreateFromUri(cover) : null;
            metadata.Update();
            published = track;
        }
        catch (Exception error) { MediaUnavailable(error); }
    }

    // Release each resource independently. An expired WinRT object can
    // throw on unsubscribe, even when the next player is perfectly usable.
    private static void Release(Action? release)
    {
        if (release == null) return;
        foreach (Action action in release.GetInvocationList())
        {
            try { action(); }
            catch (Exception error)
            {
                System.Diagnostics.Debug.WriteLine($"Media cleanup failed (0x{error.HResult:X8})");
            }
        }
    }

    private void Retire()
    {
        var old = player;
        player = null;
        instance = 0;
        published = null;
        controls = null;
        Release(detachFocus);
        Release(detachControls);
        Release(detachPlayer);
        detachFocus = detachControls = detachPlayer = null;
        if (decoder != null) Release(decoder.Dispose);
        decoder = null;
        if (old != null)
        {
            Release(() => old.Source = null);
            Release(old.Dispose);
        }
        if (source != null) Release(source.Dispose);
        if (input != null) Release(input.Dispose);
        source = null;
        input = null;
    }

    public void Dispose() => Retire();
}
