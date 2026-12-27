# 从旧版 BiliMusic 迁移

行为基准为 `d0547c0392c3645e97330940222c96a224d5b327`。可用 `git show d0547c0:README.md`、`git show d0547c0:apple/README.md` 和 `git ls-tree -r d0547c0` 查看当时的产品说明、源码和测试。原有实现保留在 Git 历史，当前应用只链接新核心。

## 升级前

1. 先在旧版导出歌单，保留旧安装及其数据目录。使用 WebDAV 时，额外备份服务器的 `bilimusic/sync.json`。歌单导出不包含登录、下载音频、我喜欢及播放进度。
2. 退出旧版，包括托盘和菜单栏进程。不要清除应用数据。移动端更换签名卸载重装会丢失沙盒，测试包应使用独立设备或独立标识。
3. 首次启动后核对喜欢、歌单曲数、下载及播放进度。在不同步的副本上先试导入。需要单独导入时，从设置选择 JSON 或粘贴文本。
4. 连接 WebDAV 前检查账号和目录。启用自动同步后，启动、回到前台和资料库变更可能触发双向合并。仅在确认要整份覆盖时使用单向上传或下载。

## Android 1.1.0

已发布的 Android 源码见 `v1.1.0`（`c957f12`）。该标签来自旧的 Android 分支，晚于本次重构的主线基准。旧版使用 `com.hanversion.bilimusic.android`。本次 2.0 预览版使用 `com.hanversion.bilimusic.preview`，桌面显示为“BiliMusic 预览版”。两版可并存，请勿先卸载旧版。预览版仅支持 Android 8.0 及以上的 64 位系统。仅支持 32 位应用的设备请继续使用旧版。

1. 在旧版“设置”中选择“导出歌单”，把 `bilimusic-playlists.json` 保存到下载目录等应用以外的位置。它只包含歌单。若未使用 WebDAV，可把要保留的喜欢曲目加入一张本地歌单一并导出，以便在新版重新标记。
2. 使用 WebDAV 时，先备份服务器上的 `bilimusic/sync.json`。在旧版完成最后一次同步并核对结果，关闭旧版自动同步，再保留最新的同步文件。避免两版同时写入同一目录。旧客户端比较时间字符串时可能把同一秒内刚删除的条目恢复。
3. 在预览版选择“设置”→“导入 JSON”→“选择文件”。仅需歌单时使用导出的歌单文件。要保留歌单、喜欢和删除记录时，在空资料库导入备份的 `sync.json` 即可，不需再导入歌单文件。
4. 在“资料库”检查歌单、曲序和喜欢，重启后再次核对。新安装默认关闭 WebDAV 自动同步。若需继续同步，请先配置 HTTPS 地址，测试连接并选择“双向合并”，再按需启用自动同步。没有强 ETag 的服务器可先通过备份文件迁移。避免用空资料库覆盖上传。
5. 原有登录、下载音频、最近播放、播放队列和设置仍保存在旧应用的私有目录。预览版需要重新登录、配置和下载。目录迁移只能移动本应用管理的下载。回退时打开旧应用，核对云端备份再决定是否恢复同步。

## 数据入口

| 来源 | 读取与转换 | 边界 |
|---|---|---|
| 旧桌面版 | Windows 漫游应用数据或 Mac Application Support 下的 `BiliMusic/Local Storage/leveldb`。只读复制当前清单、数据块和日志到内存，读取本应用 `app://local` 的指定键。兼容 Latin-1 与 UTF-16LE。 | 处理前后比较文件清单。上限 128 MiB、4096 个文件。遇到写入冲突、软链接或损坏则保留原件，可退出旧版后重试。其他来源、开发服务器数据、Chromium Cookie 和账号缓存不在导入范围。 |
| 旧持久化快照 | 识别 `renderer-persistent-store.json` 及其键值格式。Windows 也探测应用目录下的该文件。旧 HarmonyOS 通过此方式保留了部分设置。 | 普通桌面安装主要依赖上面的 Web Storage。只有快照时，可用设置中的 JSON 导入。 |
| 旧 Apple 原生版 | 沿用 iOS `com.hanversion.bilimusic.ios` 和 macOS `com.hanversion.bilimusic`。平台读取本应用 UserDefaults，Rust 解析歌单、喜欢、最近、墓碑、播放状态、音量、下载、设置和同步标识。 | 要求相同应用容器和系统权限。iOS 尊重设备音量，macOS 保留旧应用的音量和静音值。不会删除 UserDefaults。 |
| JSON 歌单 | 支持旧歌单数组及 `app=biliMusic`、`type=playlists`、`version=1` 的导出文件。兼容数字或字符串形式的 aid、cid。 | 完全相同的文件只导入一次。缺失歌单 ID 时生成确定性 ID，冲突时另存，避免覆盖本地修改。手动导入不授予文件系统路径访问权限。 |
| WebDAV v1 | `bilimusic/sync.json` 的 `app`、`type`、`version` 依次为 `biliMusic`、`sync`、`1`。保留 `deviceId`、`syncedAt`、`playlists`、`favorites`、`playlistTombstones` 和 `favoriteTombstones`。 | 同步不传音频、凭据、搜索及播放历史。默认使用 HTTPS。测试允许回环 HTTP。拒绝凭据写入 URL 和跨站重定向。 |
| 下载 | 旧 Apple `bilimusic_downloads_v1` 索引映射到应用支持目录下的 `BiliMusic/Downloads`，旧 Mac 自选目录仅在本机验证后采用。 | 文件名必须安全。缺失文件显示为可重试。旧文件不标为本应用创建，移除记录和清空均保留原件。迁移目录先复制、核对再切换记录。 |
| 登录和 WebDAV 密码 | Android Keystore、Apple Keychain、Windows 当前用户 DPAPI 保存新会话。Apple 首次启动可读取相同权限下的 B 站系统 Cookie 与旧 WebDAV 钥匙串项。 | 原 Electron 的浏览器会话和 `webdav.json` 原样保留，在新版重新登录并填写 WebDAV 凭据。移动端和桌面端的凭据不跨设备同步。 |

在 Android 的设置中选择“导入 JSON”，可以粘贴文本或点“选择文件”。部分旧版系统无法识别 `.json` 的媒体类型，选择器会显示所有文件。请选择 BiliMusic 的 UTF-8 歌单文件，大小不超过 64 MiB。应用只读取选中的文件，读取失败或内容不符合格式时保留原数据。

### 事务与回退

- `core/src/storage/` 在 SQLite 中保存 `user_version`。新建和升级在事务里执行。拒绝打开比当前程序更新的库。导入限制为 64 MiB，先校验数据，在同一事务里提交数据和内容摘要。失败时可重试。已存在的播放和设置优先。
- `core/src/sync/` 按歌单或歌曲标识合并。解析有时区的时间戳，使用较新版本。删除与更新同一时刻时删除优先，同刻的两个编辑按序列化结果稳定决胜。覆盖上传和下载在客户端有单独确认。
- 首次创建同步文件使用 `If-None-Match: *`。双向合并已有文件要求强 ETag 和 `If-Match`，遇到 412 重新读取，最多三次。远端格式错误、缺少强 ETag 或合并期间本地发生冲突时保护本地数据。部分 WebDAV 服务无法提供强 ETag，需要先用测试目录验证。
- 回退前退出新版，复制整个应用数据目录，包括 `bilimusic.sqlite3` 及可能存在的 `-wal`、`-shm` 文件。旧版仍读原存储。新版新建或修改的歌单可通过 JSON 转回，跨设备数据用备份核对。回退应用不会自动回退云端或删除新文件。

## R01 功能对照

此表将历史界面和行为关联到契约，便于回查旧实现。是否通过取决于当前源码的自动化报告。`cargo xtask status` 会生成逐项矩阵。

| 原有入口或行为 | 契约 ID |
|---|---|
| 账号、刷新会话、扫码、验证码、短信、密码、退出 | `auth.refresh` · `auth.qr` · `auth.captcha` · `auth.sms` · `auth.password` · `auth.logout` |
| 首页排行榜、推荐与兜底、热歌、新歌、分类、关注动态 | `discover.ranking` · `discover.channel` · `discover.hot` · `discover.new` · `discover.categories` · `podcasts.following` |
| 搜索视频、用户、UP 空间、搜索历史、去重和分页 | `search.video` · `search.user` · `search.space` · `search.history` · `search.more` |
| 曲目、播放全部、多 P 选集与专辑、元数据、作者入口、评论、返回原列表 | `playback.play` · `playback.all` · `playback.parts` · `playback.album` · `playback.metadata` · `playback.artist` · `playback.mini.artist` · `playback.comments` · `playback.comments.return` |
| 迷你与展开播放器、收起面板、状态恢复、暂停和继续、前后切换、拖动进度 | `playback.expanded` · `panel.close` · `playback.restore` · `playback.pause` · `playback.resume` · `playback.previous` · `playback.next` · `playback.rapid_switch` · `playback.seek` |
| 播放顺序、随机、循环、静音、音量 | `playback.shuffle` · `playback.repeat` · `playback.mute` · `playback.volume` |
| 当前项、入队、下一首插入、排序、单删、多选删除、清空 | `playback.queue.select` · `playback.queue.add` · `playback.queue.next` · `playback.queue.move` · `playback.queue.remove` · `queue.remove.selected` · `playback.queue.clear` |
| 后台、系统媒体键与锁屏、桌面全屏、Windows 播放页的最小化及最大化、托盘或菜单栏、Windows 缩略图 | `playback.background` · `playback.system` · `playback.fullscreen` · `playback.minimize` · `playback.maximize` · `playback.tray` · `playback.taskbar` |
| 官方字幕、多语言、QQ 歌词、手工匹配、缓存重试、LRC、偏移、跳转、悬浮窗 | `lyrics.display` · `lyrics.subtitle` · `lyrics.search` · `lyrics.select` · `lyrics.retry` · `lyrics.import` · `lyrics.offset` · `lyrics.seek` · `lyrics.desktop` |
| 我喜欢、最近、B 站历史、收藏夹、内容和刷新 | `library.favorite` · `library.recent` · `library.history` · `library.folders` · `library.folder` · `library.refresh` |
| 选本地或云端、收藏夹全量导入或播放 | `library.playlist.add` · `library.folder.add` · `library.folder.import` · `playback.folder` |
| 桌面侧栏快速创建和打开歌单 | `library.sidebar.open` · `library.sidebar.create` |
| 歌单新建、修改、删除、单首或批量移出、导入导出 | `library.playlist.create` · `library.playlist.edit` · `library.playlist.delete` · `library.playlist.remove` · `library.playlist.import` · `library.playlist.export` |
| 下载、进度、取消、重试、清理、离线优先、目录选择与迁移 | `download.start` · `download.cancel` · `download.retry` · `download.delete` · `download.clear` · `download.directory` · `download.move` |
| WebDAV 配置、连接测试、合并、上传下载、墓碑与冲突、自动同步 | `sync.configure` · `sync.test` · `sync.webdav` · `sync.upload` · `sync.download` · `sync.conflict.merge` · `settings.autosync` |
| 主题、侧栏、音质、启动播放、歌词开关、下载音质、版本 | `settings.theme` · `settings.sidebar` · `settings.quality` · `settings.autoplay` · `settings.lyrics` · `settings.download` · `settings.update` |

### 平台范围变更

- 迷你播放器和展开页都可以从作者名进入 UP 主搜索，再打开空间。Windows 迷你栏的长标题支持悬停滚动。展开页使用封面背景，播放时转动唱片，窗口隐藏、系统关闭动画或播放暂停时停止。
- Windows 使用 WinUI 3 和 MSIX。桌面更新入口检查本仓库的公开发布版本，安装走原生分发渠道。旧渲染层热更新、Electron 安装器及 HAP 资源同步退出构建。
- Apple 共用同一 XcodeGen 工程。根据窗口尺寸与设备能力使用系统材质、导航、菜单及媒体控件。iPhone 与 iPad 共用安装包，测试单列。原生布局、动画和窗口按钮不要求复刻旧版像素。
- 本次目标平台为 Android、iOS、iPadOS、macOS 和 Windows。Linux 用于开发与验证。HarmonyOS 的 ArkTS 客户端留给后续平台接入。
- 兼容样本放在 `tests/fixtures/`。`tests/compatibility/` 包括旧格式、回滚、重复导入、WebDAV 条件写入和本地冲突。另有内存 LevelDB 副本测试。禁止拿真实用户目录直接跑破坏性测试。
