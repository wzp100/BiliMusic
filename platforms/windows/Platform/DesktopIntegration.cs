using System.Runtime.InteropServices;
using BiliMusic.Core;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Windows.Graphics;
using WinRT.Interop;

namespace BiliMusic;

internal sealed partial class MainWindow
{
    private OverlappedPresenter? beforeFullScreen;

    private bool LeaveFullScreen()
    {
        if (AppWindow.Presenter.Kind != AppWindowPresenterKind.FullScreen) return false;
        if (beforeFullScreen != null) AppWindow.SetPresenter(beforeFullScreen);
        else AppWindow.SetPresenter(AppWindowPresenterKind.Overlapped);
        beforeFullScreen = null;
        return true;
    }

    private void ToggleFullScreen()
    {
        if (LeaveFullScreen()) return;
        beforeFullScreen = AppWindow.Presenter as OverlappedPresenter;
        AppWindow.SetPresenter(AppWindowPresenterKind.FullScreen);
    }

    private void Minimize()
    {
        LeaveFullScreen();
        (AppWindow.Presenter as OverlappedPresenter)?.Minimize();
    }

    private void ToggleMaximize()
    {
        LeaveFullScreen();
        if (AppWindow.Presenter is not OverlappedPresenter presenter) return;
        if (presenter.State == OverlappedPresenterState.Maximized) presenter.Restore();
        else presenter.Maximize();
    }

    private FrameworkElement DesktopButtons(bool horizontal, bool playerControls = false)
    {
        var floating = Icon("lyrics.desktop", "\uE8BD", "桌面歌词", () => desktop?.ToggleLyrics());
        bool fullscreen = AppWindow.Presenter.Kind == AppWindowPresenterKind.FullScreen;
        var full = Icon("playback.fullscreen", fullscreen ? "\uE73F" : "\uE740",
            fullscreen ? "退出全屏" : "全屏", ToggleFullScreen);
        var tray = Icon("playback.tray", "\uE8B7", "收到托盘", HideToTray);
        if (playerControls)
        {
            bool maximized = (AppWindow.Presenter as OverlappedPresenter)?.State == OverlappedPresenterState.Maximized;
            return Row(floating, full,
                Icon("playback.minimize", "\uE921", "最小化", Minimize),
                Icon("playback.maximize", maximized ? "\uE923" : "\uE922",
                    maximized ? "还原窗口" : "最大化", ToggleMaximize), tray);
        }
        return horizontal ? Row(floating, full, tray) : Stack(8, floating, full, tray);
    }

    private void HideToTray()
    {
        if (desktop?.TrayAvailable == true)
        {
            LeaveFullScreen();
            Send(new Command.Background());
            AppWindow.Hide();
        }
        else Notify("系统托盘不可用，请最小化窗口");
    }

    private void Quit()
    {
        quitting = true;
        Close();
    }
}

/// The native shell icon restores a hidden window and forwards all transport
/// actions to the same command stream as the main window.
internal sealed class DesktopIntegration : IDisposable
{
    private const uint TrayMessage = 0x8000 + 78;
    private const uint Add = 0, Modify = 1, Delete = 2;
    private readonly Window owner;
    private readonly Action<Command> send;
    private readonly Action quit;
    private readonly SubclassProc callback;
    private readonly uint shellRestarted;
    private readonly uint taskbarCreated;
    private readonly TaskbarPlayer taskbar;
    private IconData icon;
    private Window? overlay;
    private TextBlock? line;
    private ScrollViewer? captionView;
    private string caption = "BiliMusic";
    private ElementTheme theme = ElementTheme.Default;
    private bool playing;
    public bool TrayAvailable { get; private set; }

    public DesktopIntegration(Window owner, Action<Command> send, Action quit)
    {
        this.owner = owner;
        this.send = send;
        this.quit = quit;
        var hwnd = WindowNative.GetWindowHandle(owner);
        string path = Path.Combine(AppContext.BaseDirectory, "Assets", "BiliMusic.ico");
        if (File.Exists(path)) owner.AppWindow.SetIcon(path);
        icon = new IconData
        {
            Size = (uint)Marshal.SizeOf<IconData>(), Id = 1, Window = hwnd, Flags = 7,
            Message = TrayMessage, Tip = "BiliMusic", Icon = LoadImageW(0, path, 1, 32, 32, 0x10)
        };
        shellRestarted = RegisterWindowMessageW("TaskbarCreated");
        taskbarCreated = RegisterWindowMessageW("TaskbarButtonCreated");
        taskbar = new TaskbarPlayer(hwnd, send);
        callback = OnMessage;
        if (SetWindowSubclass(hwnd, callback, 1, 0) && icon.Icon != 0)
            TrayAvailable = Shell_NotifyIconW(Add, ref icon);
    }

    // AppWindow sizes are in physical pixels. Keep the intended logical size
    // on a high-DPI display without opening beyond a small monitor's work area.
    public static void Resize(Window window, int width, int height)
    {
        double scale = GetDpiForWindow(WindowNative.GetWindowHandle(window)) / 96d;
        if (scale <= 0) scale = 1;
        var work = DisplayArea.GetFromWindowId(window.AppWindow.Id, DisplayAreaFallback.Nearest).WorkArea;
        window.AppWindow.Resize(new SizeInt32(Math.Min(work.Width, (int)Math.Round(width * scale)),
            Math.Min(work.Height, (int)Math.Round(height * scale))));
    }

    public void ApplyTheme(ElementTheme value)
    {
        theme = value;
        var resources = Application.Current.Resources;
        var surface = (SolidColorBrush)resources[value == ElementTheme.Dark ? "ColorDark" : "ColorLight"];
        var ink = (SolidColorBrush)resources[value == ElementTheme.Dark ? "ColorLight" : "ColorInk"];
        if (overlay?.Content is Grid frame)
        {
            frame.RequestedTheme = value;
            frame.Background = surface;
        }
        if (!AppWindowTitleBar.IsCustomizationSupported()) return;
        void Style(Window window)
        {
            var bar = window.AppWindow.TitleBar;
            bar.BackgroundColor = bar.ButtonBackgroundColor = surface.Color;
            bar.ForegroundColor = bar.ButtonForegroundColor = ink.Color;
        }
        Style(owner);
        if (overlay != null) Style(overlay);
    }

    public void Update(PlaybackState? state)
    {
        playing = state?.WantsPlay == true;
        taskbar.Update(state);
        string title = state?.Current?.Track.Title ?? "BiliMusic";
        icon.Tip = title.Length > 120 ? title[..120] : title;
        if (TrayAvailable) Shell_NotifyIconW(Modify, ref icon);
    }

    public void ToggleLyrics()
    {
        if (overlay?.Visible == true) { overlay.AppWindow.Hide(); return; }
        if (overlay == null)
        {
            line = new TextBlock
            {
                Text = caption,
                FontSize = (double)Application.Current.Resources["LyricsActiveFontSize"],
                FontWeight = Microsoft.UI.Text.FontWeights.SemiBold, TextAlignment = TextAlignment.Center,
                TextWrapping = TextWrapping.Wrap,
                VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(10)
            };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetAutomationId(line, "desktop.line");
            var frame = new Grid();
            captionView = new ScrollViewer
            {
                Content = line, VerticalContentAlignment = VerticalAlignment.Center,
                VerticalScrollBarVisibility = ScrollBarVisibility.Auto
            };
            frame.Children.Add(captionView);
            overlay = new Window { Title = "BiliMusic · 桌面歌词", Content = frame };
            Resize(overlay, 580, 128);
            ApplyTheme(theme);
            if (overlay.AppWindow.Presenter is OverlappedPresenter presenter)
            {
                presenter.IsAlwaysOnTop = true;
                presenter.IsMaximizable = false;
                presenter.IsMinimizable = false;
            }
            overlay.Closed += (_, _) => { captionView = null; line = null; overlay = null; };
        }
        overlay.Activate();
    }

    public void SetLine(string text)
    {
        // The tray can create a window without a new lyric event or UI render.
        caption = text;
        if (line != null && line.Text != text)
        {
            line.Text = text;
            captionView?.ChangeView(null, 0, null, true);
        }
    }

    private void Restore()
    {
        owner.AppWindow.Show();
        if (owner.AppWindow.Presenter is OverlappedPresenter { State: OverlappedPresenterState.Minimized } presenter)
            presenter.Restore();
        owner.Activate();
        SetForegroundWindow(icon.Window);
    }

    private nint OnMessage(nint hwnd, uint message, nuint wparam, nint lparam, nuint id, nuint data)
    {
        if (message == taskbarCreated && taskbarCreated != 0) taskbar.Attach();
        if (message == 0x0111 && (wparam >> 16) == 0x1800 && taskbar.Invoke((uint)(wparam & 0xffff))) return 0;
        if (message == shellRestarted && shellRestarted != 0 && icon.Icon != 0)
        {
            TrayAvailable = Shell_NotifyIconW(Add, ref icon);
            if (!TrayAvailable) Restore();
        }
        if (message == TrayMessage)
        {
            if (lparam == 0x0202) Restore();
            if (lparam == 0x0205) Menu();
            return 0;
        }
        if (message == 0x0082) RemoveWindowSubclass(hwnd, callback, id);
        return DefSubclassProc(hwnd, message, wparam, lparam);
    }

    private void Menu()
    {
        var menu = CreatePopupMenu();
        try
        {
            AppendMenuW(menu, 0, 1, "打开主窗口");
            AppendMenuW(menu, 0, 2, playing ? "暂停" : "播放");
            AppendMenuW(menu, 0, 3, "上一首");
            AppendMenuW(menu, 0, 4, "下一首");
            AppendMenuW(menu, 0, 5, "桌面歌词");
            AppendMenuW(menu, 0x800, 0, "");
            AppendMenuW(menu, 0, 6, "退出 BiliMusic");
            GetCursorPos(out var point);
            SetForegroundWindow(icon.Window);
            var selected = TrackPopupMenu(menu, 0x0102, point.X, point.Y, 0, icon.Window, 0);
            switch (selected)
            {
                case 1: Restore(); break;
                case 2: send(playing ? new Command.Pause() : new Command.Resume()); break;
                case 3: send(new Command.Previous()); break;
                case 4: send(new Command.Next()); break;
                case 5: ToggleLyrics(); break;
                case 6: owner.DispatcherQueue.TryEnqueue(() => quit()); break;
            }
        }
        finally { DestroyMenu(menu); }
    }

    public void Dispose()
    {
        taskbar.Dispose();
        overlay?.Close();
        if (TrayAvailable) Shell_NotifyIconW(Delete, ref icon);
        RemoveWindowSubclass(icon.Window, callback, 1);
        if (icon.Icon != 0) DestroyIcon(icon.Icon);
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct IconData
    {
        public uint Size;
        public nint Window;
        public uint Id, Flags, Message;
        public nint Icon;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 128)] public string Tip;
        public uint State, StateMask;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 256)] public string? Info;
        public uint Version;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 64)] public string? InfoTitle;
        public uint Options;
        public Guid Guid;
        public nint Balloon;
    }

    private delegate nint SubclassProc(nint hwnd, uint message, nuint wparam, nint lparam, nuint id, nuint data);
    [DllImport("user32.dll")] private static extern uint GetDpiForWindow(nint window);
    [DllImport("comctl32.dll")] private static extern bool SetWindowSubclass(nint hwnd, SubclassProc callback, nuint id, nuint data);
    [DllImport("comctl32.dll")] private static extern bool RemoveWindowSubclass(nint hwnd, SubclassProc callback, nuint id);
    [DllImport("comctl32.dll")] private static extern nint DefSubclassProc(nint hwnd, uint message, nuint wparam, nint lparam);
    [DllImport("user32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)] private static extern uint RegisterWindowMessageW(string name);
    [DllImport("shell32.dll", ExactSpelling = true)] private static extern bool Shell_NotifyIconW(uint action, ref IconData data);
    [DllImport("user32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)] private static extern nint LoadImageW(nint module, string path, uint type, int cx, int cy, uint flags);
    [DllImport("user32.dll")] private static extern bool DestroyIcon(nint icon);
    [DllImport("user32.dll")] private static extern bool SetForegroundWindow(nint hwnd);
    [DllImport("user32.dll")] private static extern bool GetCursorPos(out PointInt32 point);
    [DllImport("user32.dll")] private static extern nint CreatePopupMenu();
    [DllImport("user32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)] private static extern bool AppendMenuW(nint menu, uint flags, nuint id, string label);
    [DllImport("user32.dll")] private static extern uint TrackPopupMenu(nint menu, uint flags, int x, int y, int reserved, nint hwnd, nint rect);
    [DllImport("user32.dll")] private static extern bool DestroyMenu(nint menu);
}
