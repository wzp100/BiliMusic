using BiliMusic.Core;
using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Windows.System;

namespace BiliMusic;

internal sealed partial class MainWindow
{
    private string? commentQuery;
    private long? openingComments;
    private Catalog? CurrentComments => panel == PanelMode.Comments && openingComments == null
        && client.CommentPage is { Feed: Feed.Comments } data && data.Query == commentQuery ? data : null;

    private static bool OnlineLibrary(Feed? feed) => feed is Feed.Folders or Feed.FolderTracks or Feed.History;

    private void Browse(Feed feed, string search = "")
    {
        // A new main catalog invalidates the online shelf even if the user
        // navigates back before the next Results event reaches WinUI.
        if (shelf == Shelf.Online && !OnlineLibrary(feed))
        {
            shelf = Shelf.Playlists;
            folderTrack = null;
        }
        Send(new Command.Browse(feed, search));
    }

    private void WatchCatalogScroll(ScrollViewer viewport)
    {
        double lastOffset = 0;
        Catalog? prefetched = null;
        viewport.ViewChanged += (_, _) =>
        {
            var previous = lastOffset;
            lastOffset = viewport.VerticalOffset;
            if (!ready || closed || !viewport.IsLoaded || lastOffset <= previous ||
                viewport.ScrollableHeight - lastOffset > 140) return;
            var data = viewport == panelScroll ? CurrentComments :
                panel == PanelMode.None && displaysCatalog ? client.Page : null;
            if (data is not { HasMore: true } || ReferenceEquals(data, prefetched)) return;
            prefetched = data;
            More(data);
        };
    }

    private void More(Catalog data)
    {
        if (ReferenceEquals(data, CurrentComments)) Send(new Command.CommentPage(data.Query, true));
        else if (panel == PanelMode.None && displaysCatalog && ReferenceEquals(data, client.Page))
            Send(new Command.LoadMore());
    }

    private StackPanel Discover()
    {
        Button Tab(string id, string title, Feed feed) =>
            Pill(id, title, () => Browse(feed), client.Page?.Feed == feed);
        var home = Stack(18, Strip(0, Text("发现", 32, true),
            Icon("discover.refresh", "\uE72C", "刷新", () => Send(new Command.RefreshCatalog()))),
            Chips(Tab("discover.ranking", "排行榜", Feed.Ranking), Tab("discover.channel", "推荐", Feed.Channel),
                  Tab("discover.hot", "热歌榜", Feed.Hot), Tab("discover.new", "新歌速递", Feed.NewSongs),
                  Tab("discover.categories", "分类", Feed.Category), Tab("podcasts.following", "关注动态", Feed.Following)));
        if (client.Page?.Feed is null or Feed.Ranking or Feed.Channel or Feed.Hot or Feed.NewSongs
            or Feed.Category or Feed.Following or Feed.Parts) Results(home, true);
        return home;
    }

    private StackPanel Search()
    {
        var search = Field("search.query", "歌曲、歌手或 UP 主", query, value => query = value);
        search.KeyDown += (_, e) => { if (e.Key == VirtualKey.Enter) Browse(Feed.Videos, query); };
        var actions = new List<UIElement>
        {
            Pill("search.video", "视频", () => Browse(Feed.Videos, query), client.Page?.Feed == Feed.Videos),
            Pill("search.user", "UP 主", () => Browse(Feed.Users, query), client.Page?.Feed == Feed.Users)
        };
        if (client.Library?.Searches is { Length: > 0 } terms)
        {
            actions.Add(Icon("search.history", "\uE74D", "清除搜索历史", () => Send(new Command.ClearSearches())));
            foreach (var term in terms)
                actions.Add(Pill("search.item", term, () => { search.Text = query = term; Browse(Feed.Videos, term); }));
        }
        var view = Stack(16, Text("搜索", 32, true), search, Chips([..actions]));
        if (client.Page?.Feed is Feed.Videos or Feed.Users or Feed.Space or Feed.Parts) Results(view);
        else view.Children.Add(Text("试试搜索喜欢的乐队或 UP 主", 16, subtle: true));
        return view;
    }

    private void Results(StackPanel panel, bool hero = false)
    {
        displaysCatalog = true;
        var data = client.Page;
        Track[] tracks = data?.Tracks ?? [];
        Detail[] details = data?.Details ?? [];
        if (hero)
        {
            var title = data?.Feed switch
            {
                Feed.Hot => "热歌榜", Feed.NewSongs => "新歌速递", Feed.Channel => "音乐推荐",
                Feed.Following => "关注动态", Feed.Category => "探索分类", Feed.Parts => "视频选集",
                _ => "音乐排行榜"
            };
            var name = Text("B I L I    M U S I C", 11, true);
            var headline = Text(title, Wide ? 32 : 24, true);
            name.Foreground = headline.Foreground = new SolidColorBrush(Colors.White);
            var copy = Stack(10, name, headline);
            if (tracks.Length > 0) copy.Children.Add(PlayAll(tracks));
            var banner = Strip(0, copy, Art(tracks.FirstOrDefault()?.CoverUrl, Wide ? 136 : 84));
            banner.CornerRadius = new CornerRadius(Token("RadiusExtraLarge"));
            banner.Padding = new Thickness(Token("SpacingLarge"));
            banner.Background = Gradient("ColorAction", "ColorSecondary");
            panel.Children.Add(banner);
        }
        else if (data?.Feed is Feed.Folders or Feed.FolderTracks or Feed.History)
        {
            var buttons = new List<UIElement>();
            if (data.Feed == Feed.FolderTracks)
            {
                buttons.Add(Pill("folder.back", "返回收藏夹", () => Browse(Feed.Folders)));
                if (tracks.Length != 0)
                {
                    buttons.Add(Pill("playback.folder", "播放全部", () => Send(new Command.PlayFolder(data.Query))));
                    buttons.Add(Pill("folder.import.pick", "导入到歌单", () => _ = ChoosePlaylist(null, data.Query)));
                }
            }
            buttons.Add(Icon("library.refresh", "\uE72C", "刷新列表", () => Send(new Command.RefreshCatalog())));
            panel.Children.Add(Chips([..buttons]));
        }
        else if (tracks.Length != 0) panel.Children.Add(PlayAll(tracks));

        foreach (var detail in details)
        {
            string tag = data?.Feed switch
            {
                Feed.Users => "search.space",
                Feed.Folders => folderTrack == null ? "library.folder" : "library.folder.add",
                _ => "category.select"
            };
            var label = Caption(detail.Title, detail.Subtitle);
            panel.Children.Add(Click(tag, string.IsNullOrEmpty(detail.Image) ? label : Strip(1, Art(detail.Image), label),
                detail.Title, () =>
                {
                    if (data?.Feed == Feed.Users) Browse(Feed.Space, detail.Id);
                    else if (data?.Feed == Feed.Category) Browse(Feed.Category, detail.Id);
                    else if (data?.Feed == Feed.Folders)
                    {
                        if (folderTrack == null) Browse(Feed.FolderTracks, detail.Id);
                        else
                        {
                            Send(new Command.AddToFolder(detail.Id, folderTrack));
                            folderTrack = null;
                        }
                    }
                }, true));
        }
        Songs(panel, tracks);
        if (tracks.Length == 0 && details.Length == 0)
        {
            panel.Children.Add(Text("暂无内容", 16, subtle: true));
            panel.Children.Add(Pill("catalog.retry", "重新加载", () => Browse(data?.Feed ?? Feed.Ranking, data?.Query ?? "")));
        }
        if (data?.HasMore == true) panel.Children.Add(Pill("search.more", "加载更多", () => More(data)));
    }

    private Button PlayAll(Track[] tracks)
    {
        var play = Pill("playback.all", "▶  播放全部", () => Send(new Command.PlayAll(tracks, 0)));
        play.HorizontalAlignment = HorizontalAlignment.Left;
        play.IsEnabled = tracks.Length != 0;
        return play;
    }

    private Button Favorite(Track track)
    {
        var liked = client.Library?.Favorites.Any(t => t.Id == track.Id) == true;
        return Icon("library.favorite", liked ? "\uEB52" : "\uEB51", liked ? "取消喜欢" : "喜欢",
            () => Send(new Command.Favorite(track)), liked);
    }

    private void Songs(StackPanel panel, Track[] tracks, Action<string>? toggle = null)
    {
        if (tracks.Length == 0) return;
        var list = new ItemsRepeater
        {
            ItemsSource = tracks, ItemTemplate = new SongFactory(this, toggle),
            Layout = new StackLayout { Spacing = 4 }
        };
        panel.Children.Add(list);
    }

    private sealed partial class SongFactory(MainWindow owner, Action<string>? toggle) : IElementFactory
    {
        public UIElement GetElement(ElementFactoryGetArgs args) => owner.SongRow((Track)args.Data, toggle);
        public void RecycleElement(ElementFactoryRecycleArgs args) { }
    }

    private FrameworkElement SongRow(Track track, Action<string>? toggle)
    {
        string Label() => toggle == null ? track.Title :
            (playlistSelection.Contains(track.Id) ? "☑  " : "☐  ") + track.Title;
        var title = Single(Label(), 16, true);
        var caption = Stack(4, title, Single(track.Artist, 13, subtle: true));
        var play = Click("playback.play", Strip(1, Art(track.CoverUrl), caption), title.Text, () =>
        {
            if (toggle == null) Send(new Command.Play(track));
            else toggle(track.Id);
        }, true);
        // Keep the focused ItemsRepeater element and its UIA peer alive
        // while its Invoke/Click callback is running.
        if (toggle != null) play.Click += (_, _) =>
        {
            title.Text = Label();
            AutomationProperties.SetName(play, title.Text);
        };
        return Strip(0, play, Favorite(track), Icon("track.more", "\uE712", "更多操作", () => _ = TrackActions(track)));
    }

    private async Task TrackActions(Track track)
    {
        var actions = Stack(6);
        var dialog = new ContentDialog
        {
            Title = track.Title, CloseButtonText = "关闭", Content = actions,
            XamlRoot = root.XamlRoot, RequestedTheme = root.ActualTheme
        };
        Action? then = null;
        void Item(string id, string title, Action action) =>
            actions.Children.Add(Click(id, title, title, () => { then = action; dialog.Hide(); }));
        Item("playback.queue.next", "下一首播放", () => Send(new Command.PlayNext(track)));
        Item("playback.queue.add", "加到队列", () => Send(new Command.Enqueue(track)));
        Item("playlist.pick", "加入歌单", () => _ = ChoosePlaylist(track));
        Item("download.start", "下载", () => Send(new Command.DownloadTrack(track)));
        Item("playback.parts", "视频选集", () =>
        {
            page = PageMode.Discover;
            panel = PanelMode.None;
            SetPlaylist(null);
            Browse(Feed.Parts, track.Bvid);
            Refresh(true);
        });
        Item("playback.comments", "查看评论", () => OpenComments(track));
        Item("folder.pick", "加入 B 站收藏夹", () =>
        {
            Navigate(PageMode.Library);
            folderTrack = track;
            shelf = Shelf.Online;
            Browse(Feed.Folders);
            Refresh(true);
        });
        await dialog.ShowAsync();
        then?.Invoke();
    }

    private void OpenComments(Track track)
    {
        commentQuery = (track.Aid ?? track.Bvid).Trim();
        openingComments = client.Send(new Command.CommentPage(commentQuery, false));
        ShowPanel(PanelMode.Comments);
    }

    private StackPanel Comments()
    {
        var target = Stack(12, ClosePanel("评论"));
        if (commentQuery is not { } query) return target;
        // Rust publishes the terminal page or error before clearing Busy.
        // A previous request for this same track may still be in the UI queue.
        if (openingComments != null)
        {
            target.Children.Add(Text("正在加载评论…", 16, subtle: true));
            return target;
        }
        var data = CurrentComments;
        foreach (var detail in data?.Details ?? [])
            target.Children.Add(Stack(6, Text(detail.Title, 15, true), Mark(Text(detail.Subtitle, 15), "comment.body")));
        if (data == null || data.Details.Length == 0)
        {
            target.Children.Add(Text("暂无评论", 16, subtle: true));
            target.Children.Add(Pill("catalog.retry", "重新加载", () =>
            {
                if (panel != PanelMode.Comments || commentQuery != query || openingComments != null) return;
                openingComments = client.Send(new Command.CommentPage(query, false));
                Refresh(true);
            }));
        }
        if (data?.HasMore == true) target.Children.Add(Pill("search.more", "加载更多", () => More(data)));
        return target;
    }
}
