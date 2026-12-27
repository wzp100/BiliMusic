# BiliMusic for Android

BiliMusic 的 Android 原生客户端，使用 **Kotlin + Jetpack Compose + Material 3** 实现，
功能对齐 [`apple/`](../apple/README.md) 下的 iOS / macOS 原生版。

- 包名：`com.hanversion.bilimusic.android`
- minSdk 26（Android 8.0），targetSdk / compileSdk 36
- 单 Activity + Navigation Compose（类型安全路由）+ Hilt

## 界面形态

手机竖屏使用底部标签栏，横屏和宽屏使用侧边导航。轻点迷你播放条展开播放器，长按打开队列。
窄屏可在封面和歌词之间切换，平板可同时显示封面、控制区和歌词。设置中的「显示歌词」决定打开播放器时的默认视图。
首页右上角可进入搜索，点击分类会直接搜索对应关键词。

## 架构

```text
app/src/main/java/com/hanversion/bilimusic/android/
  BiliMusicApp.kt          Hilt 入口；Coil 图片加载器（带 B 站 Referer）
  MainActivity.kt          唯一 Activity
  core/                    会话层
    BiliSession.kt         OkHttp、Cookie 持久化、首页预热、WBI 签名、扫码轮询
    PersistentCookieJar.kt 应用私有目录下的 Cookie 存储
    Wbi.kt                 WBI 签名（mixinKey 置换表 + md5）
    BiliError.kt           错误分类
    JsonHelpers.kt         动态 JSON 取值、时长 / 播放量解析
  model/Models.kt          Track / Playlist / 设置等模型，字段与同步文件一致
  data/                    数据层
    BiliApi.kt             B 站接口封装（端点与回退策略同 Apple 端）
    LibraryStore.kt        最近 / 喜欢 / 歌单 / 墓碑 / 设置，以及同步合并算法
    AuthRepository.kt      登录态
    DownloadManager.kt     离线下载
    WebDavClient.kt        WebDAV 传输（Basic 认证、MKCOL、GET/PUT、ETag）
    SyncController.kt      WebDAV 双向合并 / 上传 / 下载 / 自动同步
    CredentialsStore.kt    WebDAV 密码（EncryptedSharedPreferences）
    LyricsService.kt       B 站官方字幕 + 网络歌词匹配
  player/                  播放层
    PlaybackService.kt     MediaSessionService + ExoPlayer（注入 Referer / UA）
    BiliResolvingDataSource.kt  打开数据源时把占位地址换成真实音源
    TrackResolver.kt       本地文件 > 曲目自带地址 > 接口解析（45 分钟缓存）
    PlayerController.kt    队列 / 随机 / 循环 / 喜欢 / 持久化
  ui/                      界面层
    BiliMusicRoot.kt       标签栏、迷你播放条、导航图、叠加层
    navigation/Routes.kt   类型安全路由
    screens/               各页面与 ViewModel
    components/            复用组件与面板（曲目操作、添加到歌单、队列、扫码登录）
    theme/Theme.kt         Material 3 配色与字体
```

### UI 架构要点

- **单向数据流**：每个页面一个 `@HiltViewModel`，对外只暴露 `StateFlow<UiState>`；
  一次性事件（提示、跳转）走 `SharedFlow` 或回调，界面不持有业务状态。
- **逻辑队列在 `PlayerController`**，连接服务后再把每次变更镜像到 `MediaController`；
  冷启动只恢复队列快照、不连接服务，因此不会在启动时发起任何网络请求。
- **音源懒解析**：队列里的曲目只有 `bilimusic://track?...` 占位地址，
  ExoPlayer 真正播放到该曲目时才解析 B 站 DASH 音频地址，起播、切歌与自动连播共用一条链路。
- **资料库是 JSON 文件**（应用私有目录）：数据量很小，导入导出与 WebDAV 同步可以直接复用
  同一份序列化结果，字段名与 Electron / Apple 版一致，三端同步文件互相兼容。
- **依赖注入**：Hilt；单例（会话、资料库、播放控制器、下载、同步）由构造注入提供。

## 构建

需要 Android Studio（或 JDK 17+）与 Android SDK 36。

```bash
cd android
./gradlew assembleDebug
```

Windows 命令行：

```bat
cd android
gradlew.bat assembleDebug
```

产物：

```text
app/build/outputs/apk/debug/app-debug.apk
```

用 Android Studio 打开 `android/` 目录即可直接运行；`local.properties` 中的 `sdk.dir` 指向本机 SDK。

## GitHub Actions

改动 Android 或共享资源时，`.github/workflows/android.yml` 会执行单元测试、Lint 和设备测试包编译。
在仓库根目录用 `npm version minor --no-git-tag-version`（或 `patch`）升版，提交前运行 `npm run version:check`。
推送与 `package.json` 版本一致的 `vX.Y.Z` 注释标签后，`.github/workflows/build.yml` 会将标签说明、签名 APK 和 Windows x64 安装包发布到同一个 GitHub Release。AAB 保留在 Actions 构建产物中。

签名信息通过仓库的 Actions Secrets 注入：`KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、
`KEY_ALIAS`（密钥口令与密钥库口令不同时再配 `KEY_PASSWORD`）。
缺少签名时，普通分支只构建调试包，正式发布会停止。
密钥库文件本身请放在仓库之外妥善保管，不要提交。

## 测试

```bash
./gradlew testDebugUnitTest lintDebug assembleDebugAndroidTest
./gradlew connectedDebugAndroidTest
```

第一条命令运行单元测试与静态检查，并构建设备测试包。第二条需要已连接的 Android 设备或模拟器，覆盖歌词定位、手势、播放控制和不同窗口尺寸。

## 功能

- 发现：音乐区排行榜、音乐中心热歌榜、新歌速递、音乐频道推荐（滚动加载）
- 播客：关注 UP 主的视频动态（滚动加载）
- 搜索：视频 / UP 主两种结果，UP 主结果可进入空间
- UP 主空间：投稿列表（滚动加载）
- 资料库：最近播放、喜欢、本地歌单、B 站云收藏夹、B 站官方历史、离线下载
- 播放：DASH 音频流、队列、随机 / 循环、进度拖动、后台播放与通知栏控制、播放状态持久化
- 播放页支持逐行高亮、点击跳转、手动匹配、应用音量和评论。浏览歌词后会自动回到当前行，无时间轴的歌词只支持阅读。
- 离线下载：按设置音质解析音源、进度、取消、失败重试、删除、清空；播放时优先使用本地文件
- WebDAV 双向同步：歌单与「我喜欢」，兼容 Electron / Apple 版 `bilimusic/sync.json`，
  支持双向合并、上传 / 下载覆盖、ETag 冲突检测与自动同步
- 登录支持短信验证码、密码、扫码和应用内 B 站网页。密码或短信登录需要二次验证时，按官方页面提示完成验证或绑定。已绑定手机号的账号也可在支持时切换到应用内短信验证。
- 登录后如遇网络中断，可直接重新检查账号，无需重复发送短信。只有确认 B 站账号并成功保存会话后才会关闭登录面板。
- 退出登录
- 设置：主题、播放音质、下载音质、自动播放、歌词显示、歌单导入 / 导出、WebDAV 配置

## 与其它端的关系

Android 和 Apple 客户端共用 [歌词接口与清洗规则](../shared/lyrics/lyrics-rules.json) 和 [分类数据](../shared/catalog/music-categories.json)，由各端原生界面呈现。
B 站接口在原生端没有 Electron 主进程那层代理，改为在 OkHttp 里统一注入 Referer / Origin / UA 与 Cookie。

人机验证使用 `assets/geetest.html` 和随应用打包的极验 v3 加载器 `assets/gt.js`
（v0.4.8，Geetest Inc.）。B 站网页登录与安全验证使用独立的 WebView，不注入本地人机验证桥。
接口参数参考 [bilibili-API-collect](https://github.com/SocialSisterYi/bilibili-API-collect) 的登录文档。

## 当前边界

- 已通过命令行编译打包与单元测试，并在华为 Mate 40 Pro（NOH-AN00）上安装运行：
  首页数据与封面加载正常，点击曲目可以起播并推进进度。
- 账号登录实测需要用户在设备上完成人机验证和手机号验证。测试使用模拟响应，不发送真实短信。
- 离线下载、WebDAV 同步还没有在设备上走过完整流程。
- WBI 签名算法已用同一份实现对 B 站线上搜索接口验证（返回 code = 0）。
- 下载目录固定为应用专属外部目录（`Android/data/<包名>/files/downloads`），不支持自定义目录与迁移。
- 下载在应用进程内执行，进程被系统回收时不会续传。
- 本地未配置签名时，release 构建会使用 debug 签名。覆盖安装前须确认新旧 APK 签名一致。
