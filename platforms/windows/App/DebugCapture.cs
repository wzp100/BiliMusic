#if DEBUG
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.Media.Devices;
using Windows.Storage.Streams;

namespace BiliMusic;

internal sealed partial class MainWindow
{
    // Only the separately launched, isolated UI-test application enables
    // captures. Render the WinUI root alone, never the user's desktop.
    private void EnableCaptures(Installation installation)
    {
        if (!installation.Isolated || Environment.GetEnvironmentVariable("BILIMUSIC_CAPTURE") != "1") return;
        AudioEngine.EnableDiagnostics(installation.Root);
        var dispatcher = DispatcherQueue;
        var destination = Path.Combine(installation.Root, "window.bgra");
        var watcher = new FileSystemWatcher(installation.Root, "capture.request")
        {
            NotifyFilter = NotifyFilters.FileName
        };
        watcher.Created += (_, _) => dispatcher.TryEnqueue(async () =>
        {
            if (closed) return;
            try
            {
                root.UpdateLayout();
                var image = new RenderTargetBitmap();
                await image.RenderAsync(root);
                var buffer = await image.GetPixelsAsync();
                using var reader = DataReader.FromBuffer(buffer);
                var bytes = new byte[checked((int)buffer.Length)];
                reader.ReadBytes(bytes);
                using (var file = new BinaryWriter(File.Create(destination + ".part")))
                {
                    file.Write(image.PixelWidth);
                    file.Write(image.PixelHeight);
                    file.Write(bytes);
                }
                File.Move(destination + ".part", destination, overwrite: true);
            }
            catch (Exception error)
            {
                if (!closed) File.WriteAllText(destination + ".error", error.GetType().Name);
            }
        });
        Closed += (_, _) => watcher.Dispose();
        watcher.EnableRaisingEvents = true;
    }
}
// One application process per isolated UI test. Never store device names,
// file paths, user input, exception messages or stream URLs in diagnostics.
internal sealed partial class AudioEngine
{
    private static string? folder;
    private static string output = "unknown";

    internal static void EnableDiagnostics(string root)
    {
        folder = root;
        try
        {
            var id = MediaDevice.GetDefaultAudioRenderId(AudioDeviceRole.Default);
            output = string.IsNullOrWhiteSpace(id) ? "missing" : "present";
        }
        catch (Exception error) { output = $"query-error-0x{error.HResult:X8}"; }
        Report("None");

        // Observe only. An unhandled exception must still terminate the app.
        Microsoft.UI.Xaml.Application.Current.UnhandledException += (_, args) =>
            Write("ui.status", $"unhandled=0x{args.Exception?.HResult ?? 0:X8}");
    }

    static partial void Report(string operation, int error)
    {
        var status = $"output={output} media={operation} hr=0x{error:X8}";
        Write("audio.status", status);
        if (error != 0 || operation.StartsWith("MediaFailed.", StringComparison.Ordinal))
            Write("audio.error", status);
    }

    private static void Write(string name, string status)
    {
        if (folder == null) return;
        try { File.WriteAllText(Path.Combine(folder, name), status); }
        catch (Exception) { /* Diagnostics must not interfere with playback. */ }
    }
}
#endif
