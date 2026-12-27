using System.IO;
using System.Runtime.InteropServices;
using System.Windows.Automation;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using Microsoft.VisualStudio.TestTools.UnitTesting;

namespace BiliMusic.Tests;

public abstract partial class ScenarioTest
{
    private void CheckOrder(string first, string second)
    {
        Until($"layout of {first}, {second}", () =>
        {
            var title = Find(first)?.Current.BoundingRectangle;
            var progress = Find(second)?.Current.BoundingRectangle;
            return title is { Width: > 0, Height: > 0 } && progress is { Width: > 0, Height: > 0 } &&
                double.IsFinite(title.Value.Bottom) && double.IsFinite(progress.Value.Top) &&
                title.Value.Bottom <= progress.Value.Top;
        });
    }

    private void VerifyCompactPlayer()
    {
        Assert.IsTrue(GetWindowRect(handle, out var bounds));
        const uint noMoveOrActivate = 0x0002 | 0x0004 | 0x0010;
        int height = bounds.Bottom - bounds.Top;
        int width = (int)(480 * GetDpiForWindow(handle) / 96);
        Assert.IsTrue(width > 0);
        try
        {
            Assert.IsTrue(SetWindowPos(handle, 0, 0, 0, width, height, noMoveOrActivate));
            Until("compact desktop buttons below player commands", () =>
            {
                var queue = Find("queue.open");
                if (queue == null || queue.Current.IsOffscreen) return false;
                var top = queue.Current.BoundingRectangle.Bottom;
                foreach (var id in new[] { "lyrics.desktop", "playback.fullscreen", "playback.minimize",
                                           "playback.maximize", "playback.tray" })
                {
                    var button = Find(id);
                    if (button == null || button.Current.IsOffscreen) return false;
                    var frame = button.Current.BoundingRectangle;
                    if (frame.Width <= 0 || frame.Height <= 0 || frame.Top < top - 1) return false;
                }
                return true;
            });
            Capture("player-compact");
        }
        finally
        {
            Assert.IsTrue(SetWindowPos(handle, 0, 0, 0, bounds.Right - bounds.Left, height, noMoveOrActivate));
        }
    }

    private void VerifyDesktopLyrics()
    {
        nint overlay = 0;
        Until("separate topmost lyrics window", () =>
        {
            var own = new PropertyCondition(AutomationElement.ProcessIdProperty, app.Id);
            foreach (AutomationElement window in AutomationElement.RootElement.FindAll(TreeScope.Children, own))
            {
                var hwnd = (nint)window.Current.NativeWindowHandle;
                if (hwnd == handle || hwnd == 0 || !IsWindowVisible(hwnd)) continue;
                if (window.FindFirst(TreeScope.Descendants, ById("desktop.line")) == null) continue;
                overlay = hwnd;
                return (GetWindowLongW(hwnd, -20) & 8) != 0; // GWL_EXSTYLE, WS_EX_TOPMOST
            }
            return false;
        });
        Tap("lyrics.desktop");
        Until("lyrics hidden without hiding the player", () => !IsWindowVisible(overlay) && IsWindowVisible(handle));
        Tap("lyrics.display");
        Tap("lyrics.seek", 1);
        Until("active lyric changed while hidden", () => Find("lyrics.seek", 1) is { } row && Selected(row) == true);
        Tap("lyrics.desktop");
        Until("reopened lyrics follow the seek", () => Find("desktop.line") is { } line &&
            !line.Current.IsOffscreen && Content(line).Contains("山风替你回答"));
        Tap("playback.next");
        Tap("playback.next");
        Until("floating lyrics follow the final track", () => Find("desktop.line") is { } line &&
            Content(line).Contains("月光照亮夜航") && Find("player.title") is { } title && Content(title).Contains("夜航"));
    }

    [DllImport("user32.dll")] private static extern uint GetDpiForWindow(nint window);
    [DllImport("user32.dll", ExactSpelling = true)] private static extern int GetWindowLongW(nint window, int index);
    [DllImport("user32.dll")] private static extern bool SetWindowPos(nint window, nint after, int x, int y, int width, int height, uint flags);

    private void Capture(string name, bool expectDark = false, bool expectLight = false)
    {
        string request = Path.Combine(DataDirectory, "capture.request");
        string image = Path.Combine(DataDirectory, "window.bgra");
        // A second capture needs a fresh FileSystemWatcher.Created event.
        File.Delete(request);
        File.Delete(image);
        File.Delete(image + ".error");
        File.WriteAllBytes(request, []);
        Until("WinUI screenshot", () => File.Exists(image) || File.Exists(image + ".error"));
        if (File.Exists(image + ".error")) Assert.Fail(File.ReadAllText(image + ".error"));
        using var file = new BinaryReader(File.OpenRead(image));
        int width = file.ReadInt32(), height = file.ReadInt32();
        Assert.IsTrue(width is >= 300 and <= 16384 && height is >= 300 and <= 16384);
        int stride = checked(width * 4);
        int bytes = checked(stride * height);
        Assert.AreEqual(8L + bytes, file.BaseStream.Length);
        byte[] pixels = file.ReadBytes(bytes);
        var frame = BitmapSource.Create(width, height, 96, 96, PixelFormats.Pbgra32, null, pixels, stride);
        var encoder = new PngBitmapEncoder();
        encoder.Frames.Add(BitmapFrame.Create(frame));
        string output = Directory.CreateDirectory(Path.GetFullPath(Path.Combine(TestRoot, "..", "screenshots", "windows"))).FullName;
        using (var png = File.Create(Path.Combine(output, name + ".png"))) encoder.Save(png);
        // Font rasterization varies with Windows version and DPI. Require
        // visible foreground/background and the requested dark surface.
        long sum = 0;
        int brightest = 0, darkest = 255, count = 0;
        for (int i = 0; i < pixels.Length; i += 4)
        {
            if (pixels[i + 3] < 230) continue;
            int level = (pixels[i] + 2 * pixels[i + 1] + pixels[i + 2]) / 4;
            brightest = Math.Max(brightest, level);
            darkest = Math.Min(darkest, level);
            sum += level;
            count++;
        }
        Assert.IsTrue(count > width * height / 2, "Mostly transparent window");
        Assert.IsTrue(brightest - darkest >= 80, "Missing text or artwork");
        if (expectDark) Assert.IsTrue(sum < 128L * count, "Dark preference did not recolor the window");
        if (expectLight) Assert.IsTrue(sum > 160L * count, "Light preference did not recolor the window");
    }
}
