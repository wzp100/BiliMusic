using BiliMusic.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;

namespace BiliMusic;

internal sealed partial class MainWindow
{
    private readonly Dictionary<string, ProgressBar> downloadBars = new();

    private void SetPlaylist(string? id)
    {
        playlist = id;
        choosing = false;
        playlistSelection.Clear();
    }

    private StackPanel LibraryView()
    {
        var library = client.Library;
        if (library?.Playlists.FirstOrDefault(p => p.Id == playlist) is { } current) return PlaylistView(current);
        if (library != null && playlist != null) SetPlaylist(null);
        void Switch(Shelf next, Feed? feed = null)
        {
            shelf = next;
            folderTrack = null;
            if (feed != null) Browse(feed.Value);
            Refresh(true);
        }
        Button Local(string tag, string label, Shelf target) =>
            Pill(tag, label, () => Switch(target), target == shelf);

        var view = Stack(16,
            Strip(0, Text("资料库", 32, true), Icon("library.playlist.create", "\uE710", "新建歌单", () => _ = EditPlaylist(null), true)),
            Chips(Local("library.playlists", "歌单", Shelf.Playlists),
                  Local("library.favorites", "我喜欢", Shelf.Favorites),
                  Local("library.recents", "最近播放", Shelf.Recent),
                  Local("library.downloads", "下载", Shelf.Downloads),
                  Pill("library.folders", "B 站收藏夹", () => Switch(Shelf.Online, Feed.Folders),
                      shelf == Shelf.Online && client.Page?.Feed == Feed.Folders),
                  Pill("library.history", "历史记录", () => Switch(Shelf.Online, Feed.History),
                      shelf == Shelf.Online && client.Page?.Feed == Feed.History)));
        if (library == null) return view;
        switch (shelf)
        {
            case Shelf.Playlists:
                foreach (var item in library.Playlists)
                {
                    var title = Caption(item.Name, $"{item.Tracks.Length} 首  {item.Description}");
                    var banner = Strip(1, Art(item.CoverUrl.Length == 0 ? item.Tracks.FirstOrDefault()?.CoverUrl : item.CoverUrl, 70),
                        title, new FontIcon { Glyph = "\uE76C", FontSize = 14 });
                    view.Children.Add(Click("playlist.open", banner, item.Name, () =>
                    {
                        SetPlaylist(item.Id);
                        Refresh(true);
                    }, true));
                }
                break;
            case Shelf.Recent:
            case Shelf.Favorites:
                var values = shelf == Shelf.Recent ? library.Recent : library.Favorites;
                if (values.Length > 0)
                {
                    var actions = Row(PlayAll(values));
                    if (shelf == Shelf.Recent)
                        actions.Children.Add(Pill("library.recent", "清空记录",
                            () => _ = Confirm("清空最近播放？", () => Send(new Command.ClearRecent()))));
                    view.Children.Add(actions);
                    Songs(view, values);
                }
                break;
            case Shelf.Downloads:
                if (client.Downloads.Length == 0) view.Children.Add(Text("还没有下载", 16, subtle: true));
                else view.Children.Add(Pill("download.clear", "清空下载", () =>
                    _ = Confirm("停止下载并清除本应用下载的文件和记录？旧版原文件会保留。", () => Send(new Command.ClearDownloads()))));
                foreach (var download in client.Downloads) view.Children.Add(DownloadRow(download));
                break;
            case Shelf.Online:
                if (OnlineLibrary(client.Page?.Feed)) Results(view);
                break;
        }
        if (view.Children.Count == 2) view.Children.Add(Text("暂无内容", 16, subtle: true));
        return view;
    }

    private FrameworkElement DownloadRow(Download item)
    {
        var track = item.Track;
        var actions = Row();
        var status = item.Status switch
        {
            Transfer.Complete => $"已下载 · {item.FileSize / 1048576.0:0.0} MB",
            Transfer.Failed => "下载失败", Transfer.Cancelled => "已取消",
            Transfer.Queued => "等待下载", _ => "正在下载"
        };
        var caption = Caption(track.Title, status);
        if (item.Status is Transfer.Downloading or Transfer.Queued)
        {
            var bar = new ProgressBar { Minimum = 0, Maximum = 1, Value = client.Progress.GetValueOrDefault(track.Id) };
            downloadBars[track.Id] = bar;
            caption.Children.Add(bar);
            actions.Children.Add(Icon("download.cancel", "\uE711", "取消下载", () => Send(new Command.CancelDownload(track.Id))));
        }
        if (item.Status is Transfer.Failed or Transfer.Cancelled)
            actions.Children.Add(Icon("download.retry", "\uE72C", "重试下载", () => Send(new Command.RetryDownload(track.Id))));
        actions.Children.Add(Icon("download.delete", "\uE74D", "删除下载",
            () => _ = Confirm("删除下载文件？", () => Send(new Command.DeleteDownload(track.Id)))));
        return Strip(0, Click("download.play", Strip(1, Art(track.CoverUrl), caption), track.Title + " · " + status, () => Send(new Command.Play(track)), true),
                     actions);
    }

    private StackPanel PlaylistView(Playlist current)
    {
        var back = Icon("playlist.back", "\uE72B", "返回", () => { SetPlaylist(null); Refresh(true); });
        var name = Stack(4, Mark(Single(current.Name, 16, true), "playlist.title", current.Name),
            Single(current.Description, 13, subtle: true));
        var edit = Icon("library.playlist.edit", "\uE70F", "编辑歌单", () => _ = EditPlaylist(current));
        var delete = Icon("library.playlist.delete", "\uE74D", "删除歌单", () =>
            _ = Confirm($"删除歌单「{current.Name}」？", () =>
            {
                SetPlaylist(null);
                Send(new Command.DeletePlaylist(current.Id));
            }));
        var actions = Row(PlayAll(current.Tracks), Pill("playlist.select", choosing ? "完成" : "选择歌曲", () =>
        {
            if (playlist != current.Id) return;
            choosing = !choosing;
            playlistSelection.Clear();
            Refresh();
        }, choosing));
        Action<string>? toggle = null;
        if (choosing)
        {
            var remove = Pill("library.playlist.remove", "移除", () =>
            {
                if (!choosing || playlist != current.Id || playlistSelection.Count == 0) return;
                Send(new Command.RemoveTracks(current.Id, [..playlistSelection]));
                playlistSelection.Clear();
                choosing = false;
            });
            void UpdateCount()
            {
                var label = $"移除 ({playlistSelection.Count})";
                remove.Content = label;
                AutomationProperties.SetName(remove, label);
                remove.Visibility = playlistSelection.Count == 0 ? Visibility.Collapsed : Visibility.Visible;
            }
            UpdateCount();
            actions.Children.Add(remove);
            toggle = id =>
            {
                if (!choosing || playlist != current.Id || page != PageMode.Library || panel != PanelMode.None) return;
                if (!playlistSelection.Add(id)) playlistSelection.Remove(id);
                UpdateCount();
            };
        }
        var view = Stack(14, Strip(1, back, name, edit, delete), Chips(actions));
        Songs(view, current.Tracks, toggle);
        return view;
    }

    private async Task EditPlaylist(Playlist? original)
    {
        string name = original?.Name ?? "";
        string description = original?.Description ?? "";
        var dialog = new ContentDialog
        {
            Title = original == null ? "新建歌单" : "编辑歌单",
            CloseButtonText = "取消", XamlRoot = root.XamlRoot, RequestedTheme = root.ActualTheme
        };
        var save = Pill("playlist.save", "保存", () =>
        {
            if (string.IsNullOrWhiteSpace(name)) return;
            Send(original == null ? new Command.CreatePlaylist(name, description)
                : new Command.EditPlaylist(original.Id, name, description));
            dialog.Hide();
        });
        dialog.Content = Stack(12,
            Field("playlist.name", "歌单名称", name, value => name = value),
            Field("playlist.description", "描述", description, value => description = value),
            save);
        await dialog.ShowAsync();
    }

    private async Task ChoosePlaylist(Track? track, string? folder = null)
    {
        bool create = false;
        var list = Stack(8);
        var dialog = new ContentDialog
        {
            Title = folder == null ? "加入歌单" : "导入收藏夹到歌单", Content = new ScrollViewer { Content = list, MaxHeight = 460 }, CloseButtonText = "关闭",
            XamlRoot = root.XamlRoot, RequestedTheme = root.ActualTheme
        };
        foreach (var item in client.Library?.Playlists ?? [])
        {
            list.Children.Add(Click(folder == null ? "library.playlist.add" : "library.folder.import", item.Name, item.Name, () =>
            {
                if (folder != null) Send(new Command.ImportFolder(folder, item.Id));
                else if (track != null) Send(new Command.AddTracks(item.Id, [track]));
                dialog.Hide();
            }));
        }
        list.Children.Add(Pill("playlist.new", "新建歌单", () => { create = true; dialog.Hide(); }));
        await dialog.ShowAsync();
        if (create) await EditPlaylist(null);
    }
}
