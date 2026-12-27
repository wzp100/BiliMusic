using BiliMusic.Core;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Windows.Foundation;

namespace BiliMusic;

internal sealed partial class MainWindow
{
    private FrameworkElement Lines()
    {
        var lyrics = CurrentLyrics;
        if (lyrics == null || lyrics.Lines.Length == 0)
        {
            return Mark(Text(lyrics?.Status switch
            {
                LyricsStatus.Instrumental => "纯音乐", LyricsStatus.Loading => "正在匹配歌词…",
                LyricsStatus.Failed => "匹配失败，请重试", _ => "暂无歌词，可调整匹配或粘贴歌词"
            }, 17, subtle: true), "lyrics.lines");
        }
        var lines = Stack(Token("LyricsLineSpacing"));
        lines.Padding = new Thickness(12, 110, 12, 110);
        for (int i = 0; i < lyrics.Lines.Length; ++i)
        {
            var lyric = lyrics.Lines[i];
            var index = i;
            var label = Text(lyric.Text, Token("LyricsNormalFontSize"), subtle: true);
            var action = Click("lyrics.seek", label, lyric.Text, () =>
            {
                FollowCurrentLine();
                if (lyrics.Synced) Send(new Command.SeekLine(index));
            }, true);
            action.HorizontalContentAlignment = HorizontalAlignment.Left;
            action.IsEnabled = lyrics.Synced;
            AutomationProperties.SetItemStatus(action, "off");
            lyricLines.Add(action);
            lines.Children.Add(action);
        }
        var list = Mark(new ScrollViewer { Content = lines, VerticalScrollBarVisibility = ScrollBarVisibility.Auto }, "lyrics.lines");
        lyricScroll = list;
        var follow = Pill("lyrics.follow", "回到当前行", FollowCurrentLine);
        followLyrics = follow;
        follow.HorizontalAlignment = HorizontalAlignment.Center;
        follow.Visibility = manual && client.Line != null ? Visibility.Visible : Visibility.Collapsed;
        void BrowseLines()
        {
            if (list != lyricScroll || !lyrics.Synced) return;
            manual = true;
            if (client.Line != null) follow.Visibility = Visibility.Visible;
        }
        // ScrollViewer handles the wheel itself before bubbling the event.
        list.AddHandler(UIElement.PointerWheelChangedEvent, new PointerEventHandler((_, _) => BrowseLines()), true);
        list.DirectManipulationStarted += (_, _) => BrowseLines();
        list.Loaded += (_, _) =>
        {
            if (list != lyricScroll) return;
            if (manual) list.ChangeView(null, lyricOffset, null, true);
            else CenterLine();
        };
        var viewport = new Grid();
        viewport.RowDefinitions.Add(new RowDefinition());
        viewport.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        Grid.SetRow(follow, 1);
        viewport.Children.Add(list);
        viewport.Children.Add(follow);
        return viewport;
    }

    private void FollowCurrentLine()
    {
        manual = false;
        if (followLyrics != null) followLyrics.Visibility = Visibility.Collapsed;
        CenterLine();
    }

    private LyricsState? CurrentLyrics => client.Lyrics?.TrackId == client.Player?.Current?.Track.Id
        ? client.Lyrics : null;

    private void UpdateDesktopLine()
    {
        var active = client.Line;
        var lines = CurrentLyrics?.Lines ?? [];
        desktop?.SetLine(active is int index && index >= 0 && index < lines.Length
            ? lines[index].Text : client.Player?.Current?.Track.Title ?? "BiliMusic");
    }

    private void Highlight()
    {
        UpdateDesktopLine();
        var active = CurrentLyrics == null ? null : client.Line;
        if (active == highlighted || lyricScroll == null) return;
        if (followLyrics != null)
            followLyrics.Visibility = manual && active != null ? Visibility.Visible : Visibility.Collapsed;
        void Style(int? row, bool selected)
        {
            if (row is not int n || n < 0 || n >= lyricLines.Count) return;
            var button = lyricLines[n];
            var text = (TextBlock)button.Content;
            text.FontSize = Token(selected ? "LyricsActiveFontSize" : "LyricsNormalFontSize");
            text.FontWeight = selected ? FontWeights.Bold : FontWeights.Normal;
            text.Opacity = selected ? 1 : .72;
            if (selected) text.Foreground = Accent;
            else text.ClearValue(TextBlock.ForegroundProperty);
            AutomationProperties.SetItemStatus(button, selected ? "on" : "off");
        }
        Style(highlighted, false);
        Style(active, true);
        highlighted = active;
        CenterLine();
    }

    private void CenterLine()
    {
        if (manual || lyricScroll == null || !lyricScroll.IsLoaded ||
            highlighted is not int n || n < 0 || n >= lyricLines.Count) return;
        var row = lyricLines[n];
        if (!row.IsLoaded) return;
        double y = row.TransformToVisual(lyricScroll).TransformPoint(new Point(0, 0)).Y;
        lyricScroll.ChangeView(null, Math.Max(0, lyricScroll.VerticalOffset + y -
            (lyricScroll.ViewportHeight - row.ActualHeight) / 2), null, false);
    }

    private StackPanel LyricTools()
    {
        var query = Field("lyrics.query", "歌名或歌手", lyricQuery, value => lyricQuery = value);
        var view = Stack(16, ClosePanel("歌词匹配"), Text("时间偏移", 16, true),
            Row(Icon("lyrics.slower", "\uE738", "延后半秒", () => Send(new Command.SetOffset(client.Offset - 500))),
                Mark(Text($"{client.Offset} ms"), "lyrics.offset.value"),
                Icon("lyrics.offset", "\uE710", "提前半秒", () => Send(new Command.SetOffset(client.Offset + 500))),
                Pill("lyrics.reset", "重置", () => Send(new Command.SetOffset(0)))),
            query, Chips(Pill("lyrics.search", "搜索", () => Send(new Command.SearchLyrics(lyricQuery))),
                         Pill("lyrics.subtitle", "字幕语言", () => Send(new Command.Subtitles())),
                         Pill("lyrics.retry", "重新匹配", () => { Send(new Command.RetryLyrics()); reading = true; ShowPanel(PanelMode.Player); })));
        foreach (var item in client.Candidates)
        {
            var subtitle = string.Join(" · ", new[] { item.Artist, item.Album, item.Language }.Where(x => x.Length > 0));
            view.Children.Add(Click("lyrics.select", Caption(item.Title, subtitle), item.Title, () =>
            {
                Send(new Command.SelectLyrics(item.Id));
                reading = true;
                ShowPanel(PanelMode.Player);
            }, true));
        }
        view.Children.Add(Field("lyrics.text", "粘贴 LRC 或纯文本", pastedLyrics, value => pastedLyrics = value, true));
        view.Children.Add(Pill("lyrics.import", "使用这份歌词", () =>
        {
            Send(new Command.ImportLyrics(pastedLyrics));
            pastedLyrics = "";
            reading = true;
            ShowPanel(PanelMode.Player);
        }));
        return view;
    }

    private StackPanel QueueView()
    {
        var actions = Row(Pill("queue.edit", editing ? "完成" : "批量选择", () =>
        {
            editing = !editing;
            queueSelection.Clear();
            Refresh();
        }));
        if (queueSelection.Count > 0)
        {
            actions.Children.Add(Pill("queue.remove.selected", "移除所选", () =>
            {
                Send(new Command.RemoveItems([..queueSelection]));
                queueSelection.Clear();
            }));
        }
        actions.Children.Add(Pill("playback.queue.clear", "清空队列",
            () => _ = Confirm("清空队列并停止播放？", () => Send(new Command.ClearQueue()))));
        var view = Mark(Stack(8, ClosePanel($"播放队列 · {client.Queue.Length}"), Chips(actions)), "queue.list");
        for (int i = 0; i < client.Queue.Length; ++i)
        {
            int index = i;
            var item = client.Queue[index];
            var title = editing ? (queueSelection.Contains(item.Key) ? "☑  " : "☐  ") + item.Track.Title : item.Track.Title;
            var select = Click("playback.queue.select", Caption(title, item.Track.Artist), title, () =>
            {
                if (editing)
                {
                    if (!queueSelection.Add(item.Key)) queueSelection.Remove(item.Key);
                    Refresh();
                }
                else Send(new Command.SelectItem(item.Key));
            }, true);
            if (item.Key == client.Player?.Current?.Key) select.Foreground = Accent;
            var tools = Row();
            if (i > 0) tools.Children.Add(Icon("playback.queue.move", "\uE74A", "上移",
                () => Send(new Command.MoveItem(item.Key, index - 1))));
            tools.Children.Add(Icon("playlist.pick", "\uE710", "加入歌单", () => _ = ChoosePlaylist(item.Track)));
            tools.Children.Add(Icon("playback.queue.remove", "\uE711", "移除", () => Send(new Command.RemoveItems([item.Key]))));
            view.Children.Add(Strip(0, select, tools));
        }
        return view;
    }
}
