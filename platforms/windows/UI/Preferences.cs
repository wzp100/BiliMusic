using BiliMusic.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.Storage;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace BiliMusic;

internal sealed partial class MainWindow
{
    private string username = "", country = "86", code = "";
    private string? endpoint, davUser;
    private bool showImport;
    private string importText = "";

    private StackPanel Preferences()
    {
        var view = Stack(14, Text("设置", 32, true));
        view.MaxWidth = 780;
        view.HorizontalAlignment = HorizontalAlignment.Left;
        if (client.Preferences is not { } s) return view;
        void Save(Settings value) => Send(new Command.SaveSettings(value));
        void Group(string title)
        {
            var label = Text(title, 19, true);
            label.Margin = new Thickness(0, 14, 0, 0);
            view.Children.Add(label);
        }
        void Option(string id, string label, bool current, Action<bool> change)
        {
            var toggle = Mark(new ToggleSwitch { IsOn = current, OnContent = "开启", OffContent = "关闭" }, id, label);
            toggle.Toggled += (_, _) => change(toggle.IsOn);
            view.Children.Add(Strip(0, Text(label, 15), toggle));
        }
        void Choices(string id, Quality current, Action<Quality> change) =>
            view.Children.Add(Chips(Pill(id + ".standard", "标准", () => change(Quality.Standard), current == Quality.Standard),
                Pill(id + ".high", "高品质", () => change(Quality.High), current == Quality.High),
                Pill(id, "无损", () => change(Quality.Lossless), current == Quality.Lossless)));

        Group("外观");
        view.Children.Add(Chips(
            Pill("settings.theme.system", "系统", () => Save(s with { Theme = Theme.System }), s.Theme == Theme.System),
            Pill("settings.theme.light", "浅色", () => Save(s with { Theme = Theme.Light }), s.Theme == Theme.Light),
            Pill("settings.theme", "深色", () => Save(s with { Theme = Theme.Dark }), s.Theme == Theme.Dark)));
        view.Children.Add(Text("宽屏侧栏", 14, true));
        view.Children.Add(Chips(
            Pill("sidebar.auto", "自动", () => Save(s with { SidebarState = Sidebar.Auto }), s.SidebarState == Sidebar.Auto),
            Pill("sidebar.expanded", "展开", () => Save(s with { SidebarState = Sidebar.Expanded }), s.SidebarState == Sidebar.Expanded),
            Pill("settings.sidebar", "折叠", () => Save(s with { SidebarState = Sidebar.Collapsed }), s.SidebarState == Sidebar.Collapsed)));
        Group("播放音质");
        Choices("settings.quality", s.PlayQuality, q => Save(s with { PlayQuality = q }));
        Option("settings.autoplay", "启动时继续播放", s.AutoPlay, value => Save(s with { AutoPlay = value }));
        Option("settings.lyrics", "显示歌词", s.ShowLyrics, value => Save(s with { ShowLyrics = value }));
        Group("下载音质与目录");
        Choices("settings.download", s.DownloadQuality, q => Save(s with { DownloadQuality = q }));
        view.Children.Add(Mark(Text(s.DownloadDir.Length == 0 ? "应用存储 · Downloads" : s.DownloadDir, subtle: true), "dir.value"));
        view.Children.Add(Chips(Pill("dir.default", "默认目录", () => Save(s with { DownloadDir = "" }), s.DownloadDir.Length == 0),
            Pill("download.directory", "离线音乐", () => Send(new Command.UseMusicFolder()), s.DownloadDir.EndsWith("OfflineMusic")),
            Pill("dir.external", "选择目录", () => _ = ChooseDirectory())));
        view.Children.Add(Pill("download.move", "迁移已有下载到当前目录", () =>
            _ = Confirm("将本应用下载的音频迁移到当前目录？不会改动旧版文件。", () => Send(new Command.MoveDownloads()))));
        Group("资料库");
        view.Children.Add(Chips(Pill("library.playlist.import", "导入 JSON", () => { showImport = !showImport; Refresh(); }),
            Pill("library.playlist.export", "导出歌单", () => Send(new Command.ExportPlaylists()))));
        if (showImport)
        {
            view.Children.Add(Field("import.text", "粘贴 JSON 或选择文件", importText, value => importText = value, true));
            view.Children.Add(Chips(Pill("import.apply", "导入", () =>
            {
                Send(new Command.ImportLibrary(importText));
                showImport = false;
                importText = "";
                Refresh();
            }), Pill("import.open", "选择文件", () => _ = OpenLibrary())));
        }
        if (client.Exported is { } json)
        {
            var document = Mark(new TextBox { IsReadOnly = true, AcceptsReturn = true,
                MaxHeight = 160, TextWrapping = TextWrapping.Wrap, Text = json }, "export.text");
            view.Children.Add(document);
            view.Children.Add(Chips(Pill("export.save", "存储文件", () => _ = SaveLibrary(json)),
                                   Pill("export.cancel", "关闭", () => { client.Exported = null; Refresh(); })));
        }
        Group("B 站账号");
        Account(view);
        Group("WebDAV 同步");
        endpoint ??= client.Sync?.Endpoint;
        davUser ??= client.Sync?.Username;
        view.Children.Add(Field("dav.url", "HTTPS 目录地址", endpoint ?? "", value => endpoint = value));
        view.Children.Add(Field("dav.username", "用户名", davUser ?? "", value => davUser = value));
        var secret = Secret("dav.password", "应用密码");
        view.Children.Add(secret);
        var actions = Row(Pill("sync.configure", "保存配置", () =>
        {
            Send(new Command.ConfigureDav(endpoint ?? "", davUser ?? "", secret.Password));
            secret.Password = "";
        }));
        if (client.Sync?.Configured == true)
        {
            actions.Children.Add(Pill("sync.test", "测试连接", () => Send(new Command.Synchronize(SyncMode.Test))));
            actions.Children.Add(Pill("sync.clear", "断开", () =>
            {
                davUser = endpoint = "";
                Send(new Command.ConfigureDav("", "", ""));
            }));
        }
        view.Children.Add(Chips(actions));
        Option("settings.autosync", "自动同步", s.AutoSync, value => Save(s with { AutoSync = value }));
        if (client.Sync is { Configured: true } sync)
        {
            view.Children.Add(Mark(Text(sync.Message + "  " + sync.LastSync), "sync.message"));
            view.Children.Add(Chips(
                Pill("sync.webdav", "双向合并", () => Send(new Command.Synchronize(SyncMode.Merge))),
                Pill("sync.upload", "上传", () => _ = Confirm("用本地数据覆盖云端？", () => Send(new Command.Synchronize(SyncMode.Upload)))),
                Pill("sync.download", "下载", () => _ = Confirm("用云端数据覆盖本地？", () => Send(new Command.Synchronize(SyncMode.Download))))));
        }
        if (client.VersionInfo is { } info)
        {
            Group("关于 BiliMusic");
            view.Children.Add(Mark(Text("当前版本  v" + info.Installed), "version.installed"));
            view.Children.Add(Chips(
                Pill("settings.update", "检查更新", () => Send(new Command.CheckRelease())),
                Pill("version.project", "关于项目", () => _ = OpenPublicPage(info.Project)),
                Pill("version.releases", "发行说明", () => _ = OpenPublicPage(info.Releases))));
            if (info.Latest != null)
                view.Children.Add(Mark(Text((info.UpdateAvailable ? "发现新版本  v" : "最新发布  v") + info.Latest), "version.latest"));
        }
        return view;
    }

    private async Task OpenPublicPage(string url)
    {
        try { if (!await Windows.System.Launcher.LaunchUriAsync(new Uri(url))) Notify("无法打开浏览器"); }
        catch { Notify("无法打开浏览器"); }
    }

    private async Task ChooseDirectory()
    {
        try
        {
            var picker = new FolderPicker { SuggestedStartLocation = PickerLocationId.MusicLibrary };
            picker.FileTypeFilter.Add("*");
            InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(this));
            var folder = await picker.PickSingleFolderAsync();
            if (folder != null && client.Preferences is { } value)
                Send(new Command.SaveSettings(value with { DownloadDir = folder.Path }));
        }
        catch { Notify("无法访问此目录"); }
    }

    private async Task OpenLibrary()
    {
        try
        {
            var picker = new FileOpenPicker();
            picker.FileTypeFilter.Add(".json");
            InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(this));
            var file = await picker.PickSingleFileAsync();
            if (file == null) return;
            if ((await file.GetBasicPropertiesAsync()).Size > 64 * 1024 * 1024) { Notify("导入文件过大"); return; }
            Send(new Command.ImportLibrary(await FileIO.ReadTextAsync(file)));
            showImport = false;
            Refresh();
        }
        catch { Notify("无法读取文件"); }
    }

    private async Task SaveLibrary(string json)
    {
        try
        {
            var picker = new FileSavePicker { SuggestedFileName = "BiliMusic" };
            picker.FileTypeChoices.Add("JSON", new List<string> { ".json" });
            InitializeWithWindow.Initialize(picker, WindowNative.GetWindowHandle(this));
            var file = await picker.PickSaveFileAsync();
            if (file == null) return;
            await FileIO.WriteTextAsync(file, json);
            client.Exported = null;
            Refresh();
            Notify("导出成功");
        }
        catch { Notify("无法写入文件"); }
    }
}
