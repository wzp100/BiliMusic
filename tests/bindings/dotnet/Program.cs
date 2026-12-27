using BiliMusic.Core;
using System.Text.Json;
using Command = BiliMusic.Core.Command;

var dir = Directory.CreateTempSubdirectory();
try
{
    File.WriteAllText(Path.Combine(dir.FullName, "offline.test"), "offline-v1");
    using var core = new Client(dir.FullName, "", File.ReadAllText("tests/fixtures/library.json"));
    bool initialized = false;
    T Await<T>(Func<T,bool>? accept = null) where T: CoreEvent
    {
        while (core.Read() is {} e)
        {
            if (e is CoreEvent.Failed err) throw new Exception(err.Error.Message);
            if (e is CoreEvent.Initialized)
            {
                if (initialized || typeof(T) != typeof(CoreEvent.Initialized))
                    throw new Exception("Unexpected or repeated initialization");
                initialized = true;
            }
            if (e is T value && (accept == null || accept(value))) return value;
        }
        throw new Exception("Core terminated");
    }
    using var doc = JsonDocument.Parse(File.ReadAllText("tests/scenarios/rapid_switch.json"));
    var scenario = doc.RootElement;
    // A missing initialization event must fail the test rather than leave
    // the only reader blocked on an otherwise idle, healthy core.
    var tracks = await Task.Run(() =>
    {
        var library = Await<CoreEvent.Library>().State;
        _ = Await<CoreEvent.Sync>();
        _ = Await<CoreEvent.Initialized>();
        return library.Playlists.Single(p => p.Id == scenario.GetProperty("playlist").GetString()).Tracks;
    }).WaitAsync(TimeSpan.FromSeconds(30));
    if (tracks[0].Aid != "1000") throw new Exception("Legacy numeric ID");
    Console.WriteLine("C# initial snapshot and initialization passed");
    core.Send(new Command.CommentPage("6061", false));
    var first = Await<CoreEvent.CommentResults>(e => e.Page.Details.Length > 0).Page;
    if (first.Feed != Feed.Comments || first.Query != "6061" || !first.HasMore)
        throw new Exception("Invalid comment thread");
    core.Send(new Command.CommentPage(first.Query, true));
    var second = Await<CoreEvent.CommentResults>().Page;
    if (second.HasMore || !second.Details.Select(d => d.Id).SequenceEqual(new[] { "1241", "1242" }))
        throw new Exception("Invalid comment pagination");
    Console.WriteLine("C# comment pagination passed");
    var instances = new Dictionary<string,long>();
    foreach (var step in scenario.GetProperty("steps").EnumerateArray())
    {
        if (step.TryGetProperty("play",out var key))
        {
            var track = tracks.Single(t => t.Id == key.GetString());
            core.Send(new Command.Play(track));
            instances[track.Id] = Await<CoreEvent.Playback>(p => p.State.Current?.Track.Id == track.Id).State.Instance;
        }
        else if (step.TryGetProperty("feedback",out var previous))
            core.Send(new Command.Feedback(instances[previous.GetString()!],Enum.Parse<AudioSignal>(step.GetProperty("signal").GetString()!),0));
        else if (step.TryGetProperty("text",out var text))
            core.Send(new Command.ImportLyrics(text.GetString()!));
        else throw new Exception("Unknown step");
    }
    var expected = scenario.GetProperty("expect");
    var lyrics = Await<CoreEvent.Lyrics>(e => e.State.Source == LyricsSource.Imported).State;
    if (lyrics.TrackId != expected.GetProperty("lyrics").GetString() || lyrics.Lines.Length != expected.GetProperty("lines").GetInt32()) throw new Exception("Late lyric update");
    core.Send(new Command.Snapshot());
    var state = Await<CoreEvent.Playback>().State;
    if (state.Current?.Track.Id != expected.GetProperty("current").GetString()) throw new Exception("Late audio update");
    core.Send(new Command.SaveSettings(AwaitSettings()));
    Settings AwaitSettings() {
        core.Send(new Command.Snapshot());
        return Await<CoreEvent.Preferences>().Settings with { PlayQuality = Quality.Lossless };
    }
    _ = Await<CoreEvent.Preferences>(e => e.Settings.PlayQuality == Quality.Lossless);
    core.Send(new Command.Play(tracks[0]));
    var sample = Await<CoreEvent.SourceResolved>(e => e.Instance > instances.Values.Max()).Timing;
    if (sample.Online || sample.DetailUs != null || sample.PlayUrlUs < 0 || sample.SelectionUs < 0)
        throw new Exception("Invalid source timing or unexpected online request");
    Console.WriteLine("C# source timing passed");
    core.Dispose();
    if (core.Read() != null) throw new Exception("Read after close");
    Console.WriteLine("C# playback.rapid_switch passed");
}
finally { dir.Delete(true); }
