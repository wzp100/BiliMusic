# BiliMusic for Android

BiliMusic 的 Android 原生客户端，使用 **Kotlin + Jetpack Compose + Material 3** 实现，
功能对齐 [`apple/`](../apple/README.md) 下的 iOS / macOS 原生版。

- 包名：`com.hanversion.bilimusic.android`
- minSdk 26（Android 8.0），targetSdk / compileSdk 36
- 单 Activity + Navigation Compose（类型安全路由）+ Hilt

## 界面形态

底部标签栏（首页 / 播客 / 资料库 / 分类 / 设置），标签栏上方常驻迷你播放条，
点击播放条展开全屏播放页（封面与歌词切换、进度、随机、循环、喜欢、下载、评论、队列）。
首页右上角进入搜索；分类点击后直接进入对应关键词的搜索结果。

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

仓库里的 `.github/workflows/android.yml` 会在改动 `android/` 时自动运行：

1. 单元测试。
2. 签名构建：`assembleRelease` + `bundleRelease`。
3. 上传 `bilimusic-android-release` 产物（APK 与 AAB）。
4. 推送 `v1.2.3` 形式的标签时，自动创建 GitHub Release 并附上签名 APK。

签名信息通过仓库的 Actions Secrets 注入：`KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、
`KEY_ALIAS`（密钥口令与密钥库口令不同时再配 `KEY_PASSWORD`）。
没有配置这些 Secret 时（例如来自 fork 的 PR），工作流只构建不签名的 debug APK。
密钥库文件本身请放在仓库之外妥善保管，不要提交。

## 测试

```bash
./gradlew testDebugUnitTest
```

单元测试覆盖纯逻辑部分：WBI 签名（与独立实现对拍）、JSON 取值与时长 / 播放量格式化、
云同步合并与墓碑、LRC 解析。

## 功能

- 发现：音乐区排行榜、音乐中心热歌榜、新歌速递、音乐频道推荐（滚动加载）
- 播客：关注 UP 主的视频动态（滚动加载）
- 搜索：视频 / UP 主两种结果，UP 主结果可进入空间
- UP 主空间：投稿列表（滚动加载）
- 资料库：最近播放、喜欢、本地歌单、B 站云收藏夹、B 站官方历史、离线下载
- 播放：DASH 音频流、队列、随机 / 循环、进度拖动、后台播放与通知栏控制、播放状态持久化
- 播放页：封面 / 歌词切换、歌词点击跳转、手动歌词匹配（网络候选 + B 站官方字幕）、评论
- 离线下载：按设置音质解析音源、进度、取消、失败重试、删除、清空；播放时优先使用本地文件
- WebDAV 双向同步：歌单与「我喜欢」，兼容 Electron / Apple 版 `bilimusic/sync.json`，
  支持双向合并、上传 / 下载覆盖、ETag 冲突检测与自动同步
- 登录：扫码、密码、短信验证码三种方式
  - 扫码：二维码 180 秒后失效，过期或轮询超时后自动换一张，并显示剩余时间
  - 密码 / 短信：先向 B 站申请人机验证参数，在应用内 WebView 里完成极验后提交
- 退出登录
- 设置：主题、播放音质、下载音质、自动播放、歌词显示、歌单导入 / 导出、WebDAV 配置

## 与其它端的关系

接口端点、参数与回退策略逐条对应 Apple 端 `Core/BiliAPI.swift`；
WBI 签名、首页 Cookie 预热、扫码轮询、歌词标题清洗、资料库墓碑与合并算法也保持一致。
B 站接口在原生端没有 Electron 主进程那层代理，改为在 OkHttp 里统一注入 Referer / Origin / UA 与 Cookie。

密码与短信登录的人机验证目前只有极验一种（`/x/passport-login/captcha` 返回 `type=geetest`），
没有可以直接显示的图片验证码，所以用 WebView 加载 `assets/geetest.html` 完成验证。
极验官方 CDN 上的加载脚本已经下线，`assets/gt.js` 是随应用打包的极验 v3 加载器
（v0.4.8，Geetest Inc.），界面脚本仍从 `static.geetest.com` 加载。
接口参数参考 [bilibili-API-collect](https://github.com/SocialSisterYi/bilibili-API-collect) 的登录文档。

## 当前边界

- 已通过命令行编译打包与单元测试，并在华为 Mate 40 Pro（NOH-AN00）上安装运行：
  首页数据与封面加载正常，点击曲目可以起播并推进进度。
- 登录页的扫码自动刷新、密码与验证码页签、人机验证入口已在设备上确认可见；
  极验弹窗没能通过自动化点击打开，密码 / 短信登录的完整流程还需要手动验证。
- 离线下载、WebDAV 同步、歌词匹配等还没有在设备上走过完整流程。
- WBI 签名算法已用同一份实现对 B 站线上搜索接口验证（返回 code = 0）。
- 仅面向手机竖屏布局，没有针对平板 / 横屏做自适应。
- 下载目录固定为应用专属外部目录（`Android/data/<包名>/files/downloads`），不支持自定义目录与迁移。
- 下载在应用进程内执行，进程被系统回收时不会续传。
- 播放页没有独立音量控制，使用系统媒体音量。
- 正式分发前需要配置自己的签名；当前 release 构建使用 debug 签名。
