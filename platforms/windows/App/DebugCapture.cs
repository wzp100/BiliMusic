#if DEBUG
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.Storage.Streams;

namespace BiliMusic;

internal sealed partial class MainWindow
{
    // Only the separately launched, isolated UI-test application enables
    // captures. Render the WinUI root alone, never the user's desktop.
    private void EnableCaptures(Installation installation)
    {
        if (!installation.Isolated || Environment.GetEnvironmentVariable("BILIMUSIC_CAPTURE") != "1") return;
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
#endif
