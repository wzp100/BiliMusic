using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Runtime.InteropServices;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Windows.Automation;
using Microsoft.VisualStudio.TestTools.UnitTesting;

namespace BiliMusic.Tests;

// Drive the unpackaged debug application through public Windows accessibility
// interfaces. No command dispatch, access to its database, or in-process model.
[DoNotParallelize]
public abstract partial class ScenarioTest
{
    private static string Env(string key) => Environment.GetEnvironmentVariable(key)
        ?? throw new InvalidOperationException($"Run through cargo xtask test windows ({key} missing)");
    private readonly string installation = Guid.NewGuid().ToString();
    private Process app = null!;
    private nint handle;
    private string DataDirectory => Path.Combine(Path.GetTempPath(), "BiliMusicTests", installation);
    private static string TestRoot => Env("BILIMUSIC_TEST_ROOT");

    protected void Scenario(string id)
    {
        using var actions = JsonDocument.Parse(File.ReadAllBytes(Path.Combine(TestRoot, "assets", "ui.json")));
        string source = Path.Combine(TestRoot, "fixtures");
        try
        {
            foreach (string path in Directory.EnumerateFiles(source, "*", SearchOption.AllDirectories))
            {
                string dest = Path.Combine(DataDirectory, Path.GetRelativePath(source, path));
                Directory.CreateDirectory(Path.GetDirectoryName(dest)!);
                File.Copy(path, dest);
            }
            Start();
            int index = 0;
            foreach (var step in actions.RootElement.GetProperty(id).EnumerateArray())
            {
                ++index;
                try
                {
                    Perform(step);
                    if (id == "playback.expanded" && index == 3)
                    {
                        CheckOrder("player.title", "playback.seek");
                        Capture("player");
                        VerifyCompactPlayer();
                    }
                }
                catch (Exception e)
                {
                    // Step values can contain credentials or an imported document.
                    string action = step.EnumerateObject().First().Name;
                    throw new AssertFailedException($"{id}, step {index} ({action}), " +
                        $"{e.GetType().Name} 0x{e.HResult:X8}, {FailureDetails()}");
                }
            }
            Assert.IsTrue(index >= 2);
            if (id is "lyrics.display" or "settings.theme" or "library.playlist.edit")
                Capture(id, expectDark: id == "settings.theme");
            if (id == "library.sidebar.create") VerifySidebarSelection();
            if (id == "lyrics.desktop") VerifyDesktopLyrics();
            if (id == "settings.theme")
            {
                Tap("settings.theme.light");
                Until("light preference", () => Find("settings.theme.light") is { } theme && Selected(theme) == true);
                Capture("settings.theme.light", expectLight: true);
            }
            if (id == "playback.system")
            {
                Operate("playback.system");
                Until("system key resumes the paused session",
                    () => Find("player.playing") != null && Find("playback.pause") != null);
                // A native Paused notification may arrive just before
                // MediaEnded. Exercise the final seconds of the real fixture.
                var slider = Target("playback.seek", 0);
                var range = (RangeValuePattern)slider.GetCurrentPattern(RangeValuePattern.Pattern);
                Assert.IsTrue(range.Current.Maximum > 2000);
                range.SetValue(range.Current.Maximum - 1500);
                Until("natural end advances the playing queue", () =>
                    Find("player.title") is { } next && Content(next).Contains("春风") && Find("player.playing") != null);
            }
        }
        finally
        {
            Stop();
            if (Directory.Exists(DataDirectory)) Directory.Delete(DataDirectory, true);
        }
    }

    private string FailureDetails()
    {
        var details = new List<string>();
        const string audio = @"\Aoutput=(present|missing|query-error-0x[0-9A-F]{8}) media=[A-Za-z.]{1,64} hr=0x[0-9A-F]{8}\z";
        void Read(string name, string pattern)
        {
            try
            {
                var path = Path.Combine(DataDirectory, name);
                if (!File.Exists(path)) return;
                string value = File.ReadAllText(path);
                if (Regex.IsMatch(value, pattern) && !details.Contains(value)) details.Add(value);
            }
            catch (IOException) { /* A diagnostic update may still be in progress. */ }
        }
        Read("ui.status", @"\Aunhandled=0x[0-9A-F]{8}\z");
        Read("audio.error", audio);
        Read("audio.status", audio);
        try
        {
            if (app.HasExited) details.Add($"exit=0x{app.ExitCode:X8}");
            else foreach (string id in new[] { "player.failed", "player.buffering", "player.playing", "export.text" })
                if (Find(id) != null) details.Add(id);
        }
        catch (Exception) { /* Preserve the original failed assertion. */ }
        return string.Join(", ", details);
    }

    private void Start()
    {
        Launch();
        Element("nav.library");
        Element("playback.restore");
    }

    private void Launch()
    {
        string executable = Env("BILIMUSIC_TEST_APP");
        var config = new ProcessStartInfo(executable)
        {
            UseShellExecute = false, WorkingDirectory = Path.GetDirectoryName(executable)!
        };
        config.Environment["BILIMUSIC_UI_TEST"] = installation;
        config.Environment["BILIMUSIC_CAPTURE"] = "1";
        app = Process.Start(config) ?? throw new InvalidOperationException("Could not start BiliMusic");
        Until("main window", () => { app.Refresh(); handle = app.MainWindowHandle; return handle != 0; });
    }

    private void Stop()
    {
        if (app == null) return;
        // Forced restart deliberately tests the durable checkpoint without a
        // clean shutdown. Only this case's child process can be terminated.
        if (!app.HasExited)
        {
            app.Kill(entireProcessTree: true);
            Assert.IsTrue(app.WaitForExit(10000), "Test process did not exit");
        }
        app.Dispose();
        app = null!;
    }

    private void Until(string description, Func<bool> ready)
    {
        var elapsed = Stopwatch.StartNew();
        do
        {
            if (app.HasExited) Assert.Fail($"Application exited ({app.ExitCode}) waiting for {description}");
            try { if (ready()) return; }
            catch (ElementNotAvailableException) { /* a re-render replaced the element */ }
            catch (COMException) { /* a window is being opened or closed */ }
            Thread.Sleep(100);
        } while (elapsed.Elapsed < TimeSpan.FromSeconds(30));
        Assert.Fail($"Timed out waiting for {description}");
    }

    private IEnumerable<AutomationElement> All(Condition match)
    {
        var process = new PropertyCondition(AutomationElement.ProcessIdProperty, app.Id);
        var windows = AutomationElement.RootElement.FindAll(TreeScope.Children, process);
        foreach (AutomationElement window in windows)
            foreach (AutomationElement e in window.FindAll(TreeScope.Subtree, match))
                yield return e;
    }

    private static Condition ById(string id) => new PropertyCondition(AutomationElement.AutomationIdProperty, id);
    private AutomationElement? Find(string id, int index = 0)
    {
        var target = All(ById(id)).ElementAtOrDefault(index);
        // WinUI owns the primary button peer and may replace its generated ID.
        if (target == null && id == "confirm")
            return All(new AndCondition(new PropertyCondition(AutomationElement.NameProperty, "确定"),
                new PropertyCondition(AutomationElement.ControlTypeProperty, ControlType.Button))).FirstOrDefault();
        return target;
    }

    private AutomationElement Element(string id, int index = 0)
    {
        AutomationElement? target = null;
        Until(id, () => (target = Find(id, index)) != null);
        return target!;
    }

    private static string Content(AutomationElement e)
    {
        var parts = new List<string> { e.Current.Name, e.Current.ItemStatus };
        if (!e.Current.IsPassword && e.TryGetCurrentPattern(ValuePattern.Pattern, out object value))
            parts.Add(((ValuePattern)value).Current.Value);
        // A multiline export can expose its full document through TextPattern alone.
        if (!e.Current.IsPassword && e.Current.AutomationId == "export.text" &&
            e.TryGetCurrentPattern(TextPattern.Pattern, out object text))
            parts.Add(((TextPattern)text).DocumentRange.GetText(-1));
        foreach (AutomationElement inner in e.FindAll(TreeScope.Descendants,
                     new PropertyCondition(AutomationElement.ControlTypeProperty, ControlType.Text)))
            parts.Add(inner.Current.Name);
        return string.Join(" ", parts).Trim();
    }

    private static bool? Selected(AutomationElement e)
    {
        if (e.TryGetCurrentPattern(TogglePattern.Pattern, out object toggle))
            return ((TogglePattern)toggle).Current.ToggleState == ToggleState.On;
        return e.Current.ItemStatus switch { "on" => true, "off" => false, _ => null };
    }

    private static double Numeric(AutomationElement e)
    {
        var text = e.Current.Name.Trim().TrimEnd('%');
        double answer = 0;
        foreach (var part in text.Split(':'))
        {
            if (!double.TryParse(part, NumberStyles.Float, CultureInfo.InvariantCulture, out double n)) return double.NaN;
            answer = answer * 60 + n;
        }
        return answer;
    }

    private AutomationElement Target(string id, int index)
    {
        AutomationElement? element = null;
        Until($"enabled {id}", () => (element = Find(id, index))?.Current.IsEnabled == true);
        if (element!.TryGetCurrentPattern(ScrollItemPattern.Pattern, out object scroll))
            ((ScrollItemPattern)scroll).ScrollIntoView();
        return element;
    }

    private void Tap(string id, int index = 0)
    {
        var e = Target(id, index);
        if (e.TryGetCurrentPattern(InvokePattern.Pattern, out object invoke)) ((InvokePattern)invoke).Invoke();
        else if (e.TryGetCurrentPattern(TogglePattern.Pattern, out object toggle)) ((TogglePattern)toggle).Toggle();
        else if (e.TryGetCurrentPattern(SelectionItemPattern.Pattern, out object item)) ((SelectionItemPattern)item).Select();
        else Assert.Fail($"No interactive automation pattern for {id}");
    }

    private void VerifySidebarSelection()
    {
        // The shared scenario created an empty Ocean playlist beside the
        // fixture playlist. Switch directly between sidebar shortcuts.
        void Open(string name)
        {
            int index = -1;
            Until($"sidebar entry {name}", () => Find("playlist.save") == null &&
                (index = All(ById("library.sidebar.open")).ToList().FindIndex(e => e.Current.Name == name)) >= 0);
            Tap("library.sidebar.open", index);
            Until($"new selection context for {name}", () =>
                Find("playlist.title") is { } title && title.Current.Name == name &&
                Find("playlist.select") is { } select && Selected(select) == false &&
                Find("library.playlist.remove") == null);
        }

        Open("春日现场");
        Tap("playlist.select");
        Until("playlist selection enabled", () => Find("playlist.select") is { } select && Selected(select) == true);
        Tap("playback.play", 1);
        Until("one song selected", () => Find("library.playlist.remove") is { } remove && Content(remove).Contains("(1)"));
        Until("selected song has a checkmark", () => Find("playback.play", 1)?.Current.Name == "☑  春风");
        Tap("playback.play", 1);
        Until("deselection clears the count", () => Find("playback.play", 1)?.Current.Name == "☐  春风" &&
            Find("library.playlist.remove") == null);
        Tap("playback.play", 1);
        Until("song can be reselected", () => Find("library.playlist.remove") is { } count && Content(count).Contains("(1)"));
        Open("Ocean");
        Assert.IsNull(Find("playback.play"), "The new playlist should be empty");
        Open("春日现场");
        Until("original song is intact and unselected",
            () => Find("playback.play", 1) is { } song && song.Current.Name == "春风");
    }

    private void Perform(JsonElement step)
    {
        int index = step.TryGetProperty("index", out var at) ? at.GetInt32() : 0;
        if (step.TryGetProperty("tap", out var tap))
        {
            Tap(tap.GetString()!, index);
        }
        else if (step.TryGetProperty("input", out var edit))
        {
            var e = Target(edit.GetString()!, index);
            ((ValuePattern)e.GetCurrentPattern(ValuePattern.Pattern)).SetValue(step.GetProperty("value").GetString());
        }
        else if (step.TryGetProperty("adjust", out var slider))
        {
            var e = Target(slider.GetString()!, index);
            var range = (RangeValuePattern)e.GetCurrentPattern(RangeValuePattern.Pattern);
            range.SetValue(range.Current.Minimum + (range.Current.Maximum - range.Current.Minimum)
                * step.GetProperty("fraction").GetDouble());
            // Allow the native keyboard/automation debounce to commit to Rust.
            Thread.Sleep(300);
        }
        else if (step.TryGetProperty("on", out var id))
        {
            Until(step.ToString(), () =>
            {
                var e = Find(id.GetString()!, index);
                if (e == null) return false;
                if (step.TryGetProperty("selected", out var selected)) return Selected(e) == selected.GetBoolean();
                if (step.TryGetProperty("number", out var number))
                    return Math.Abs(Numeric(e) - number.GetDouble()) <= step.GetProperty("tolerance").GetDouble();
                return Content(e).Contains(step.GetProperty("text").GetString()!, StringComparison.Ordinal);
            });
        }
        else if (step.TryGetProperty("platform", out var operation)) Operate(operation.GetString()!);
        else if (step.TryGetProperty("window", out var expected))
        {
            Until(expected.GetString()!, () => expected.GetString() switch
            {
                "hidden" => !IsWindowVisible(handle),
                "fullscreen" => FullScreen(),
                "minimized" => IsIconic(handle),
                "maximized" => IsZoomed(handle) && !FullScreen(),
                "normal" => IsWindowVisible(handle) && !IsIconic(handle) && !IsZoomed(handle) && !FullScreen(),
                _ => throw new ArgumentException("Unexpected window state")
            });
        }
        else
        {
            bool positive = step.TryGetProperty("expect", out var result);
            string value = (positive ? result : step.GetProperty("absent")).GetString()!;
            var selector = new OrCondition(ById(value), new PropertyCondition(AutomationElement.NameProperty, value));
            Until(step.ToString(), () => All(selector).Any() == positive);
        }
    }

    private void Operate(string id)
    {
        switch (id)
        {
            case "playback.restore":
                Stop();
                Start();
                break;
            case "playback.background":
                double position = Numeric(Element("player.position"));
                Assert.IsTrue(double.IsFinite(position));
                ShowWindow(handle, 6); // SW_MINIMIZE
                Until("minimized player", () => IsIconic(handle));
                Thread.Sleep(2500);
                ShowWindow(handle, 9); // SW_RESTORE
                Until("audio advanced in background", () => Find("player.position") is { } timer && Numeric(timer) >= position + 2);
                break;
            case "playback.taskbar":
                ClickThumbnailNext();
                break;
            case "playback.system":
                // The runner has an interactive desktop dedicated to playback.
                keybd_event(0xB3, 0, 1, 0);
                keybd_event(0xB3, 0, 3, 0);
                break;
            default: throw new ArgumentException(id);
        }
    }

    // Exercise the real Explorer thumbnail. A synthetic WM_COMMAND would
    // skip the registration, accessible name, hit testing and icon creation.
    private void ClickThumbnailNext()
    {
        var shell = AutomationElement.FromHandle(FindWindowW("Shell_TrayWnd", null));
        Assert.IsNotNull(shell, "An interactive session with Explorer is required");
        var button = new PropertyCondition(AutomationElement.ControlTypeProperty, ControlType.Button);
        GetCursorPos(out var previous);
        try
        {
            Until("taskbar button for BiliMusic", () =>
            {
                // Both the tray icon and the taskbar entry are named BiliMusic.
                // Prefer the task list button when Explorer exposes its class.
                AutomationElement? fallback = null;
                foreach (AutomationElement entry in shell.FindAll(TreeScope.Descendants, button))
                {
                    if (!entry.Current.Name.Contains("BiliMusic", StringComparison.OrdinalIgnoreCase)) continue;
                    var r = entry.Current.BoundingRectangle;
                    if (r.IsEmpty || r.Width < 1 || entry.Current.IsOffscreen) continue;
                    fallback ??= entry;
                    if (entry.Current.ClassName.Contains("TaskListButton", StringComparison.OrdinalIgnoreCase))
                    {
                        fallback = entry;
                        break;
                    }
                }
                if (fallback == null) return false;
                var bounds = fallback.Current.BoundingRectangle;
                return SetCursorPos((int)(bounds.X + bounds.Width / 2), (int)(bounds.Y + bounds.Height / 2));
            });
            AutomationElement? next = null;
            Until("Explorer thumbnail for 下一首", () =>
            {
                var explorer = new PropertyCondition(AutomationElement.ProcessIdProperty, shell.Current.ProcessId);
                // Different shell versions expose the THUMBBUTTON tip through
                // either Name or HelpText. Keep matching the exact app action.
                const string label = "下一首 · BiliMusic";
                var matches = new OrCondition(new PropertyCondition(AutomationElement.NameProperty, label),
                    new PropertyCondition(AutomationElement.HelpTextProperty, label));
                foreach (AutomationElement window in AutomationElement.RootElement.FindAll(TreeScope.Children, explorer))
                {
                    next = window.FindFirst(TreeScope.Descendants, matches);
                    if (next != null && next.Current.IsEnabled && !next.Current.IsOffscreen) return true;
                }
                return false;
            });
            if (next!.TryGetCurrentPattern(InvokePattern.Pattern, out object invoke))
                ((InvokePattern)invoke).Invoke();
            else
            {
                var p = next.GetClickablePoint();
                Assert.IsTrue(SetCursorPos((int)p.X, (int)p.Y));
                mouse_event(2, 0, 0, 0, 0);
                mouse_event(4, 0, 0, 0, 0);
            }
        }
        finally { SetCursorPos(previous.X, previous.Y); }
    }

    [StructLayout(LayoutKind.Sequential)] private struct CursorPoint { public int X, Y; }
    [DllImport("user32.dll", CharSet=CharSet.Unicode, ExactSpelling=true)] private static extern nint FindWindowW(string name, string? title);
    [DllImport("user32.dll")] private static extern bool SetCursorPos(int x, int y);
    [DllImport("user32.dll")] private static extern bool GetCursorPos(out CursorPoint p);
    [DllImport("user32.dll")] private static extern void mouse_event(uint flags, int x, int y, uint data, nuint extra);

    private bool FullScreen()
    {
        if (!GetWindowRect(handle, out var r)) return false;
        var monitor = new MonitorInfo { Size = Marshal.SizeOf<MonitorInfo>() };
        if (!GetMonitorInfoW(MonitorFromWindow(handle, 2), ref monitor)) return false;
        var screen = monitor.Bounds;
        return Math.Abs(r.Left - screen.Left) <= 1 && Math.Abs(r.Top - screen.Top) <= 1 &&
            Math.Abs(r.Right - screen.Right) <= 1 && Math.Abs(r.Bottom - screen.Bottom) <= 1;
    }

    [StructLayout(LayoutKind.Sequential)] private struct Rect { public int Left, Top, Right, Bottom; }
    [DllImport("user32.dll")] private static extern bool GetWindowRect(nint hwnd, out Rect rect);
    [StructLayout(LayoutKind.Sequential)] private struct MonitorInfo { public int Size; public Rect Bounds, Work; public uint Flags; }
    [DllImport("user32.dll")] private static extern nint MonitorFromWindow(nint hwnd, uint flags);
    [DllImport("user32.dll", ExactSpelling = true)] private static extern bool GetMonitorInfoW(nint monitor, ref MonitorInfo info);
    [DllImport("user32.dll")] private static extern bool IsWindowVisible(nint hwnd);
    [DllImport("user32.dll")] private static extern bool IsIconic(nint hwnd);
    [DllImport("user32.dll")] private static extern bool IsZoomed(nint hwnd);
    [DllImport("user32.dll")] private static extern bool ShowWindow(nint hwnd, int mode);
    [DllImport("user32.dll")] private static extern void keybd_event(byte key, byte scan, uint flags, nuint extra);
}
