using BiliMusic.Core;
using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Windows.System;

namespace BiliMusic;

internal sealed partial class MainWindow : Window
{
    private enum PageMode { Discover, Search, Library, Settings }
    private enum PanelMode { None, Player, Queue, Lyrics, Comments }
    private enum Shelf { Playlists, Favorites, Recent, Downloads, Online }
    private PageMode page;
    private PanelMode panel;
    private Shelf shelf;
    private string? playlist;
    private Track? folderTrack;
    private string query = "";
    private string lyricQuery = "";
    private string pastedLyrics = "";
    private readonly HashSet<long> queueSelection = [];
    private readonly HashSet<string> playlistSelection = [];
    private bool choosing, editing, reading;
    private bool ready, closed, quitting;
    private readonly Grid root = new();
    private readonly Grid navigation = new();
    private readonly Grid body = new();
    private readonly Grid footer = new();
    private readonly ProgressBar busy = new() { Height = 3, Visibility = Visibility.Collapsed };
    private readonly InfoBar info = new()
    {
        VerticalAlignment = VerticalAlignment.Bottom, HorizontalAlignment = HorizontalAlignment.Center,
        Margin = new Thickness(12), IsClosable = true, Severity = InfoBarSeverity.Informational
    };
    private bool displaysCatalog;
    private readonly ScrollViewer scroll = new() { VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
    private readonly ScrollViewer panelScroll = new() { VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
    private readonly Microsoft.UI.Dispatching.DispatcherQueueTimer dismiss;
    private MusicClient client = null!;
    private DesktopIntegration? desktop;
    private bool Wide => root.ActualWidth >= Token("LayoutCompact");
    private bool Extended => client.Preferences?.SidebarState == Sidebar.Expanded ||
        (client.Preferences?.SidebarState != Sidebar.Collapsed && root.ActualWidth >= Token("LayoutWide"));

    public MainWindow()
    {
        Title = "BiliMusic";
        DesktopIntegration.Resize(this, 1100, 780);
        dismiss = DispatcherQueue.CreateTimer();
        dismiss.Interval = TimeSpan.FromSeconds(5);
        dismiss.IsRepeating = false;
        dismiss.Tick += (_, _) => info.IsOpen = false;
        root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        root.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
        root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        root.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        root.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        Grid.SetColumnSpan(busy, 2);
        Grid.SetRow(navigation, 1);
        Grid.SetRow(body, 1);
        Grid.SetColumn(body, 1);
        Grid.SetRow(footer, 2);
        Grid.SetColumnSpan(footer, 2);
        Grid.SetRow(info, 1);
        Grid.SetColumnSpan(info, 2);
        foreach (var view in new UIElement[] { busy, navigation, body, footer, info }) root.Children.Add(view);
        var loading = Stack(12, new ProgressRing { IsActive = true, Width = 36, Height = 36 },
            Mark(Text("正在加载资料库…", 16), "startup.loading"));
        loading.HorizontalAlignment = HorizontalAlignment.Center;
        body.Children.Add(loading);
        WatchCatalogScroll(scroll);
        WatchCatalogScroll(panelScroll);
        root.SizeChanged += (_, change) =>
        {
            if (ready && (panel == PanelMode.Player || Breakpoint(change.NewSize.Width) != Breakpoint(change.PreviousSize.Width)))
                Refresh();
        };
        root.ActualThemeChanged += (_, _) =>
        {
            if (!ready || closed) return;
            desktop?.ApplyTheme(root.ActualTheme);
            QueueRefresh();
        };
        AppWindow.Changed += (_, change) =>
        {
            if (ready && !closed && change.DidPresenterChange) QueueRefresh();
        };
        root.KeyDown += (_, e) =>
        {
            if (e.Key == VirtualKey.Escape && LeaveFullScreen())
            {
                e.Handled = true;
                return;
            }
            if (e.Key == VirtualKey.Escape && panel != PanelMode.None)
            {
                e.Handled = true;
                ShowPanel(PanelMode.None);
            }
        };
        Content = root;
        AppWindow.Closing += (_, e) =>
        {
            if (ready && !quitting && desktop?.TrayAvailable == true)
            {
                e.Cancel = true;
                HideToTray();
            }
        };
        Activated += (_, e) =>
        {
            if (ready && !closed)
                Send(e.WindowActivationState == WindowActivationState.Deactivated ? new Command.Background() : new Command.Foreground());
        };
        Closed += (_, _) =>
        {
            closed = true;
            dismiss.Stop();
            EndSession();
        };
    }

    public async Task StartAsync()
    {
        try
        {
            var install = await Task.Run(() => new Installation());
            if (closed) return;
#if DEBUG
            EnableCaptures(install);
#endif
            client = new MusicClient(DispatcherQueue, install);
            client.Changed += Changed;
            client.Notice += Notify;
            client.Stopped += ShowFailure;
            client.Start();
        }
        catch (Exception) { ShowFailure("无法打开应用数据目录或加载核心组件。"); }
    }

    private void EndSession()
    {
        ready = false;
        client?.Dispose();
        desktop?.Dispose();
        desktop = null;
    }

    private void ShowFailure(string reason)
    {
        if (closed) return;
        var title = ready ? "BiliMusic 已停止运行" : "无法启动 BiliMusic";
        EndSession();
        dismiss.Stop();
        info.IsOpen = false;
        busy.IsIndeterminate = false;
        busy.Visibility = Visibility.Collapsed;
        navigation.Children.Clear();
        footer.Children.Clear();
        body.Children.Clear();
        scroll.Content = panelScroll.Content = null;
        var message = Stack(16, Text(title, 24, true), Mark(Text(reason, 16), "startup.error"),
            Text("请检查应用数据目录的读写权限和磁盘空间，然后退出并重新打开应用。若问题仍然存在，请保留原数据并检查安装文件。"),
            Pill("startup.quit", "退出 BiliMusic", Quit));
        message.MaxWidth = 460;
        message.Margin = new Thickness(24);
        body.Children.Add(new ScrollViewer { Content = message, VerticalContentAlignment = VerticalAlignment.Center });
        // A failed worker also retires the tray icon. Keep a hidden main
        // window reachable so the user can read the error and exit normally.
        if (!Visible) AppWindow.Show();
    }

    private static int Breakpoint(double width) => width < Token("LayoutCompact") ? 0 : width < Token("LayoutWide") ? 1 : 2;
    private void Send(Command command) => client.Send(command);
    private void Notify(string message)
    {
        if (closed || client?.IsReady != true) return;
        Mark(info, "app.notice", message);
        info.Message = message;
        info.IsOpen = true;
        dismiss.Stop();
        // A recoverable installation warning remains dismissible while the
        // user verifies their library. Normal in-session notices time out.
        if (ready) dismiss.Start();
    }

    private void Changed(CoreEvent update)
    {
        if (closed || !client.IsReady) return;
        if (!ready)
        {
            try
            {
                ApplyPreferences();
                desktop = new DesktopIntegration(this, Send, Quit);
                desktop.ApplyTheme(root.ActualTheme);
                desktop.Update(client.Player);
                ready = true;
                Refresh();
            }
            catch (Exception) { ShowFailure("无法初始化桌面界面。"); }
            return;
        }
        switch (update)
        {
            case CoreEvent.Position: UpdateTimeline(); return;
            case CoreEvent.Line: Highlight(); return;
            case CoreEvent.DownloadProgress(var id, var progress):
                if (downloadBars.TryGetValue(id, out var bar)) bar.Value = progress;
                return;
            case CoreEvent.Busy(var request, var active):
                busy.IsIndeterminate = client.Pending.Count > 0;
                busy.Visibility = busy.IsIndeterminate ? Visibility.Visible : Visibility.Collapsed;
                if (!active && request == openingComments)
                {
                    openingComments = null;
                    if (panel == PanelMode.Comments) QueueRefresh();
                }
                return;
            // Play publishes the queue before the playback state. Rebuilding
            // Search here detaches its focused ItemsRepeater row during UIA
            // invocation. Only QueueView renders the updated list of items.
            case CoreEvent.Queue when panel != PanelMode.Queue: return;
            case CoreEvent.Playback:
                desktop?.Update(client.Player);
                UpdateDesktopLine();
                if (panel is PanelMode.Player or PanelMode.Queue) QueueRefresh();
                else RefreshFooter();
                return;
            case CoreEvent.Lyrics:
                Highlight();
                if (panel != PanelMode.Player && panel != PanelMode.Lyrics) return;
                break;
            case CoreEvent.Preferences:
                ApplyPreferences();
                break;
            case CoreEvent.Library when page == PageMode.Settings && panel == PanelMode.None: return;
            case CoreEvent.Results when panel != PanelMode.None: return;
            case CoreEvent.CommentResults when CurrentComments == null: return;
            case CoreEvent.Candidates when panel != PanelMode.Lyrics: return;
            case CoreEvent.Downloads when page != PageMode.Library: return;
            case CoreEvent.Auth or CoreEvent.Sync when page != PageMode.Settings: return;
        }
        QueueRefresh();
    }

    private void ApplyPreferences()
    {
        root.RequestedTheme = client.Preferences?.Theme switch
        {
            Theme.Light => ElementTheme.Light, Theme.Dark => ElementTheme.Dark, _ => ElementTheme.Default
        };
    }

    private bool pendingRefresh;
    private void QueueRefresh()
    {
        if (pendingRefresh) return;
        pendingRefresh = true;
        DispatcherQueue.TryEnqueue(() =>
        {
            pendingRefresh = false;
            if (!closed) Refresh();
        });
    }

    private void Navigate(PageMode destination)
    {
        if (panel != PanelMode.None) LeaveFullScreen();
        page = destination;
        panel = PanelMode.None;
        SetPlaylist(null);
        folderTrack = null;
        if (page == PageMode.Library && shelf == Shelf.Online && !OnlineLibrary(client.Page?.Feed))
            shelf = Shelf.Playlists;
        if (page == PageMode.Discover && client.Page?.Feed != Feed.Ranking) Browse(Feed.Ranking);
        Refresh(true);
    }

    private void ShowPanel(PanelMode destination)
    {
        if (destination == PanelMode.None) LeaveFullScreen();
        panel = destination;
        if (destination != PanelMode.Comments)
        {
            commentQuery = null;
            openingComments = null;
        }
        if (destination == PanelMode.Lyrics) lyricQuery = client.Player?.Current?.Track.Title ?? "";
        if (destination == PanelMode.Queue) { editing = false; queueSelection.Clear(); }
        // Closing a panel returns to the main list at its previous offset.
        Refresh(destination != PanelMode.None);
    }

    private void Refresh(bool reset = false)
    {
        if (!ready || closed) return;
        root.Background = Paint(root.ActualTheme == ElementTheme.Dark ? "ColorDark" : "ColorLight");
        navigation.Children.Clear();
        if (Wide && panel == PanelMode.None) navigation.Children.Add(NavigationBar(false));
        ResetPlayerViews();
        downloadBars.Clear();
        var wasVisible = displaysCatalog;
        displaysCatalog = false;
        if (panel is PanelMode.None or PanelMode.Player) panelScroll.Content = null;
        if (panel == PanelMode.Player)
        {
            body.Children.Clear();
            body.Children.Add(ExpandedPlayer());
        }
        else
        {
            var content = panel switch
            {
                PanelMode.Queue => QueueView(),
                PanelMode.Lyrics => LyricTools(),
                PanelMode.Comments => Comments(),
                _ => page switch
                {
                    PageMode.Discover => Discover(),
                    PageMode.Search => Search(),
                    PageMode.Library => LibraryView(),
                    _ => Preferences()
                }
            };
            content.VerticalAlignment = VerticalAlignment.Top;
            content.Margin = new Thickness(Wide ? Token("SpacingLarge") : Token("SpacingMedium"));
            var viewport = panel == PanelMode.None ? scroll : panelScroll;
            viewport.Content = content;
            // Keep the current viewer attached while Rust appends a page.
            // Reparenting the same WinUI element can also discard its offset.
            if (!body.Children.Contains(viewport))
            {
                body.Children.Clear();
                body.Children.Add(viewport);
            }
            if (reset) viewport.ChangeView(null, 0, null, true);
        }
        if (wasVisible != displaysCatalog) Send(new Command.CatalogVisibility(displaysCatalog));
        RefreshFooter();
        UpdateTimeline();
        Highlight();
    }

    private void RefreshFooter()
    {
        footer.Children.Clear();
        if (panel == PanelMode.None)
        {
            var view = Stack(2, MiniPlayer());
            if (!Wide) view.Children.Add(NavigationBar(true));
            footer.Children.Add(view);
        }
    }

    private FrameworkElement NavigationBar(bool bottom)
    {
        bool full = !bottom && Extended;
        var list = NavigationItems();
        if (bottom)
        {
            var bar = new Grid { Padding = new Thickness(6) };
            foreach (var (mode, label, glyph, id) in list)
            {
                bar.ColumnDefinitions.Add(new ColumnDefinition());
                var item = Add(mode, label, glyph, id);
                Grid.SetColumn(item, bar.ColumnDefinitions.Count - 1);
                bar.Children.Add(item);
            }
            return bar;
        }
        var sidebar = Stack(12, Text(full ? "BiliMusic" : "BM", 22, true));
        sidebar.Width = full ? Token("LayoutSidebar") : 76;
        sidebar.Padding = new Thickness(12, 26, 12, 18);
        sidebar.VerticalAlignment = VerticalAlignment.Top;
        foreach (var (mode, label, glyph, id) in list) sidebar.Children.Add(Add(mode, label, glyph, id));
        sidebar.Children.Add(DesktopButtons(full));
        var create = Icon("library.sidebar.create", "\uE710", "新建歌单", () =>
        {
            shelf = Shelf.Playlists;
            Navigate(PageMode.Library);
            _ = EditPlaylist(null);
        });
        sidebar.Children.Add(full ? Strip(0, Text("我的歌单", 13, true, true), create) : create);
        foreach (var entry in client.Library?.Playlists ?? [])
        {
            var cover = Art(string.IsNullOrWhiteSpace(entry.CoverUrl)
                ? entry.Tracks.FirstOrDefault()?.CoverUrl : entry.CoverUrl, 34);
            var shortcut = Click("library.sidebar.open",
                full ? Strip(1, cover, Single(entry.Name, 14, false)) : cover, entry.Name, () =>
                {
                    page = PageMode.Library;
                    shelf = Shelf.Playlists;
                    SetPlaylist(entry.Id);
                    folderTrack = null;
                    Refresh(true);
                }, true);
            ToolTipService.SetToolTip(shortcut, entry.Name);
            if (entry.Id == playlist && page == PageMode.Library) shortcut.Foreground = Accent;
            sidebar.Children.Add(shortcut);
        }
        return new ScrollViewer { Content = sidebar, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };

        Button Add(PageMode mode, string label, string glyph, string id)
        {
            var action = Icon(id, glyph, label, () => Navigate(mode), mode == page);
            if (full)
            {
                action.Content = Row(new FontIcon { Glyph = glyph, FontSize = 18 }, Text("  " + label, 16, true));
                if (mode == page) action.Foreground = Accent;
            }
            if (mode == page) action.Background = new SolidColorBrush(Paint("ColorPrimary").Color) { Opacity = .13 };
            return action;
        }
    }

    private static (PageMode Mode, string Label, string Glyph, string Id)[] NavigationItems() =>
    [
        (PageMode.Discover, "发现", "\uE80F", "nav.discover"),
        (PageMode.Search, "搜索", "\uE721", "nav.search"),
        (PageMode.Library, "资料库", "\uE8F1", "nav.library"),
        (PageMode.Settings, "设置", "\uE713", "nav.settings")
    ];
}
