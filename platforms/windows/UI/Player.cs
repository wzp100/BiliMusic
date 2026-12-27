using BiliMusic.Core;
using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Animation;

namespace BiliMusic;

internal sealed partial class MainWindow
{
    private Slider? seek;
    private ProgressBar? miniBar;
    private TextBlock? elapsed, remaining;
    private bool programmatic, preview;
    private ScrollViewer? lyricScroll;
    private Button? followLyrics;
    private bool manual;
    private double lyricOffset;
    private long previousInstance;
    private int? highlighted;
    private readonly List<Button> lyricLines = [];

    private void ResetPlayerViews()
    {
        seek = null;
        miniBar = null;
        elapsed = remaining = null;
        if (previousInstance != client.Player?.Instance || panel != PanelMode.Player) manual = false;
        if (manual && lyricScroll != null) lyricOffset = lyricScroll.VerticalOffset;
        lyricScroll = null;
        followLyrics = null;
        lyricLines.Clear();
        highlighted = null;
        preview = false;
        previousInstance = client.Player?.Instance ?? 0;
    }

    private Button PlayButton(bool large = false)
    {
        bool pause = client.Player?.WantsPlay == true;
        var button = Icon(pause ? "playback.pause" : "playback.resume", pause ? "\uE769" : "\uE768",
            pause ? "暂停" : "播放", () => Send(pause ? new Command.Pause() : new Command.Resume()));
        button.Width = button.Height = large ? 64 : 44;
        button.CornerRadius = new CornerRadius(32);
        button.Background = Paint("ColorAction");
        button.Foreground = new SolidColorBrush(Colors.White);
        return button;
    }

    private Button Next() => Icon("playback.next", "\uE893", "下一首", () => Send(new Command.Next()));
    private Button Previous() => Icon("playback.previous", "\uE892", "上一首", () => Send(new Command.Previous()));
    private Button OpenQueue() => Icon("queue.open", "\uE8D6", "播放队列", () => ShowPanel(PanelMode.Queue));
    private Button Collapse() => Icon("panel.close", "\uE70D", "收起", () => ShowPanel(PanelMode.None));
    private Grid ClosePanel(string title) => Strip(1, Collapse(), Text(title, 24, true));

    private void OpenArtist(string artist)
    {
        query = artist;
        Navigate(PageMode.Search);
        Browse(Feed.Users, query);
    }

    // Let long titles move inside a clipped viewport only on hover. This
    // never changes layout, waits on a timer, or animates after the bar closes.
    private static Grid MiniTitle(string name)
    {
        var motion = new TranslateTransform();
        var label = Single(name, 16, true);
        label.RenderTransform = motion;
        var row = new StackPanel { Orientation = Orientation.Horizontal };
        row.Children.Add(label);
        var viewport = new Grid();
        viewport.Children.Add(row);
        viewport.SizeChanged += (_, args) => viewport.Clip = new RectangleGeometry
        {
            Rect = new Windows.Foundation.Rect(0, 0, args.NewSize.Width, args.NewSize.Height)
        };
        var storyboard = new Storyboard();
        viewport.PointerEntered += (_, _) =>
        {
            var travel = label.ActualWidth - viewport.ActualWidth;
            if (travel < 1 || !new Windows.UI.ViewManagement.UISettings().AnimationsEnabled) return;
            storyboard.Stop();
            storyboard.Children.Clear();
            var shift = new DoubleAnimation
            {
                From = 0, To = -travel, AutoReverse = true, RepeatBehavior = RepeatBehavior.Forever,
                Duration = new Duration(TimeSpan.FromSeconds(Math.Max(2, travel / 34))),
                BeginTime = TimeSpan.FromMilliseconds(350)
            };
            Storyboard.SetTarget(shift, motion);
            Storyboard.SetTargetProperty(shift, "X");
            storyboard.Children.Add(shift);
            storyboard.Begin();
        };
        viewport.PointerExited += (_, _) => storyboard.Stop();
        viewport.Unloaded += (_, _) => storyboard.Stop();
        ToolTipService.SetToolTip(viewport, name);
        return viewport;
    }

    private FrameworkElement MiniPlayer()
    {
        var value = client.Player;
        var track = value?.Current?.Track;
        var name = track?.Title ?? "未在播放";
        void Expand() => ShowPanel(PanelMode.Player);
        var cover = Click("playback.expanded", Art(track?.CoverUrl), "展开播放器", Expand, true);
        var title = Click("player.title", MiniTitle(name), name, Expand, true);
        title.Padding = new Thickness(4, 1, 4, 1);
        title.MinHeight = 24;
        var caption = Stack(0, title);
        if (track != null && !string.IsNullOrWhiteSpace(track.Artist))
        {
            var link = Click("playback.mini.artist", Single(track.Artist, 13, subtle: true), track.Artist,
                () => OpenArtist(track.Artist), true);
            link.MinHeight = 24;
            link.Padding = title.Padding;
            link.HorizontalContentAlignment = HorizontalAlignment.Left;
            ToolTipService.SetToolTip(link, "查找 UP 主");
            caption.Children.Add(link);
        }
        else if (track == null) caption.Children.Add(Single("选择一首歌曲", 13, subtle: true));
        var actions = new List<UIElement> { Strip(1, cover, caption) };
        if (Wide)
        {
            if (track != null) actions.Add(Favorite(track));
            actions.Add(Previous());
        }
        actions.Add(PlayButton());
        actions.Add(Next());
        actions.Add(OpenQueue());
        if (root.ActualWidth >= Token("LayoutWide") && value != null) actions.Add(Volume(value, 220));
        var bar = Strip(0, [..actions]);
        bar.Padding = new Thickness(12, 6, 12, 6);
        miniBar = new ProgressBar { Height = 3, Minimum = 0, Maximum = Math.Max(1, client.Duration),
            Value = Math.Clamp(client.Position, 0, Math.Max(1, client.Duration)) };
        return Mark(Stack(0, miniBar, bar), "playback.restore", name);
    }

    private FrameworkElement ExpandedPlayer()
    {
        var value = client.Player;
        var track = value?.Current?.Track;
        bool split = Wide || (root.ActualWidth > root.ActualHeight && root.ActualWidth >= 560);
        var tools = Row(Icon("lyrics.display", "\uE8BD", "歌词", () => { reading = !reading; if (reading && client.Lyrics?.Status == LyricsStatus.Empty) Send(new Command.RetryLyrics()); Refresh(); }, reading),
            Icon("lyrics.tools", "\uE9E9", "调整歌词", () => ShowPanel(PanelMode.Lyrics)), OpenQueue());
        if (track != null) tools.Children.Add(Icon("playback.comments", "\uE90A", "评论", () => OpenComments(track)));
        var desktopActions = DesktopButtons(true, playerControls: true);
        desktopActions.HorizontalAlignment = HorizontalAlignment.Right;
        if (Wide) tools.Children.Add(desktopActions);
        var top = Strip(1, Collapse(), new Grid(), tools);
        FrameworkElement header = Wide ? top : Stack(0, top, desktopActions);
        var content = new Grid { ColumnSpacing = Token("SpacingLarge") };
        content.ColumnDefinitions.Add(new ColumnDefinition());
        double edge = Math.Min(Token("LayoutArtwork"),
            Math.Min((split ? .34 : .75) * root.ActualWidth, Math.Max(110, root.ActualHeight - 400)));
        var main = Stack(15);
        main.MaxWidth = 490;
        if (!split && reading)
        {
            var lyrics = Lines();
            lyrics.Height = edge;
            main.Children.Add(lyrics);
        }
        else main.Children.Add(Art(track?.CoverUrl, edge));
        var title = track?.Title ?? "未在播放";
        var label = Stack(4, Mark(Text(title, 20, true), "player.title", title));
        if (track != null && !string.IsNullOrWhiteSpace(track.Artist))
        {
            label.Children.Add(Click("playback.artist", track.Artist, track.Artist, () => OpenArtist(track.Artist)));
            if (!string.IsNullOrEmpty(track.AlbumTitle)) label.Children.Add(Text(track.AlbumTitle, 12, subtle: true));
        }
        main.Children.Add(track == null ? label : Strip(0, label, Favorite(track),
            Icon("playlist.pick", "\uE710", "加入歌单", () => _ = ChoosePlaylist(track))));
        if (value != null)
        {
            main.Children.Add(Timeline());
            var buttons = Row(Icon("playback.shuffle", "\uE8B1", "随机播放",
                    () => Send(new Command.ToggleShuffle()), value.Shuffled),
                Previous(), PlayButton(true), Next(),
                Icon("playback.repeat", value.RepeatMode == RepeatMode.One ? "\uE8ED" : "\uE8EE",
                    value.RepeatMode switch { RepeatMode.One => "单曲循环", RepeatMode.All => "列表循环", _ => "顺序播放" },
                    () => Send(new Command.CycleRepeat()), value.RepeatMode != RepeatMode.None));
            buttons.HorizontalAlignment = HorizontalAlignment.Center;
            main.Children.Add(buttons);
            main.Children.Add(Volume(value));
            var state = value.Phase switch
            {
                Phase.Playing => Mark(Text("正在播放", 12, subtle: true), "player.playing"),
                Phase.Loading or Phase.Buffering => Mark(Text("正在缓冲…"), "player.buffering"),
                Phase.Failed => Mark(Text("无法播放，请重试"), "player.failed"),
                _ => Text("")
            };
            main.Children.Add(state);
        }
        content.Children.Add(new ScrollViewer { Content = main, VerticalContentAlignment = VerticalAlignment.Center,
            HorizontalContentAlignment = HorizontalAlignment.Stretch });
        if (split && (client.Preferences?.ShowLyrics != false || reading))
        {
            content.ColumnDefinitions.Add(new ColumnDefinition());
            var lyrics = Lines();
            Grid.SetColumn(lyrics, 1);
            content.Children.Add(lyrics);
        }
        var view = new Grid { Padding = new Thickness(16, 4, 16, 16) };
        view.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        view.RowDefinitions.Add(new RowDefinition());
        Grid.SetRow(content, 1);
        view.Children.Add(PlayerBackdrop(track, value?.Phase == Phase.Playing));
        view.Children.Add(header);
        view.Children.Add(content);
        return view;
    }

    private Slider Adjust(string id, string label, double value, double maximum, Action<double> commit, Action<double> moving)
    {
        var slider = Mark(new Slider { Minimum = 0, Maximum = maximum, Value = Math.Clamp(value, 0, maximum),
            StepFrequency = maximum > 1 ? 100 : .01, HorizontalAlignment = HorizontalAlignment.Stretch }, id, label);
        var timer = DispatcherQueue.CreateTimer();
        timer.IsRepeating = false;
        timer.Interval = TimeSpan.FromMilliseconds(180);
        bool changed = false, pressed = false;
        void Apply()
        {
            if (!changed) return;
            changed = false;
            timer.Stop();
            commit(slider.Value);
        }
        timer.Tick += (_, _) => Apply();
        slider.AddHandler(UIElement.PointerPressedEvent, new PointerEventHandler((_, _) => pressed = true), true);
        slider.AddHandler(UIElement.PointerReleasedEvent, new PointerEventHandler((_, _) => { pressed = false; Apply(); }), true);
        slider.PointerCaptureLost += (_, _) => { pressed = false; Apply(); };
        slider.ValueChanged += (_, _) =>
        {
            if (programmatic) return;
            changed = true;
            moving(slider.Value);
            if (!pressed) { timer.Stop(); timer.Start(); }
        };
        slider.Unloaded += (_, _) => timer.Stop();
        return slider;
    }

    private Grid Volume(PlaybackState state, double width = double.NaN)
    {
        var mute = Icon("playback.mute", state.Muted ? "\uE74F" : "\uE767", state.Muted ? "取消静音" : "静音",
            () => Send(new Command.ToggleMute()), state.Muted);
        var label = Mark(Text($"{state.Volume * 100:0}%", 13), "volume.value");
        var slider = Adjust("playback.volume", "音量", state.Volume, 1, v => Send(new Command.SetVolume(v)),
            v => label.Text = $"{v * 100:0}%");
        var group = Strip(1, mute, slider, label);
        group.Width = width;
        return group;
    }

    private StackPanel Timeline()
    {
        elapsed = Mark(Text("", 12, subtle: true), "player.position");
        remaining = Text("", 12, subtle: true);
        var id = client.Player?.Instance;
        seek = Adjust("playback.seek", "播放进度", client.Position, Math.Max(1, client.Duration), value =>
        {
            preview = false;
            if (id == client.Player?.Instance) Send(new Command.Seek((long)value));
        }, value =>
        {
            preview = true;
            elapsed.Text = TimeLabel((long)value);
            remaining.Text = "-" + TimeLabel(client.Duration - (long)value);
        });
        return Stack(0, seek, Strip(0, elapsed, remaining));
    }

    private void UpdateTimeline()
    {
        var total = Math.Max(1, client.Duration);
        if (miniBar != null) { miniBar.Maximum = total; miniBar.Value = Math.Min(client.Position, total); }
        if (seek == null || preview) return;
        programmatic = true;
        try
        {
            seek.Maximum = total;
            seek.Value = Math.Min(client.Position, total);
            elapsed!.Text = TimeLabel(client.Position);
            remaining!.Text = "-" + TimeLabel(total - client.Position);
        }
        finally { programmatic = false; }
    }
}
