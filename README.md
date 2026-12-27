<p align="center"><img src="design/icons/BiliMusic.png" width="92" alt="BiliMusic"></p>

# BiliMusic

用 B 站视频、选集和收藏夹整理自己的音乐资料库。手机上搜索和听歌，平板上并排浏览封面与同步歌词，桌面上可从托盘、菜单栏或系统媒体控件继续播放。

[English](README.en.md) · [从旧版迁移](docs/migration.md) · [构建和测试](docs/build.md) · [架构与功能契约](docs/architecture.md)

<p align="center">
  <img src="tests/screenshots/android/phone-player.png" height="324" alt="Android 手机播放页">
  <img src="tests/screenshots/android/tablet-lyrics-dark.png" height="324" alt="Android 平板深色歌词布局">
</p>

上图来自 Compose 主机回归测试，使用合成歌单与音频。

## Android 2.0 预览版

[查看 2.0.0 Preview 1 与安装包](https://github.com/wzp100/BiliMusic/releases/tag/v2.0.0-preview.1) · [1.1.0 稳定版](https://github.com/wzp100/BiliMusic/releases/tag/v1.1.0)

请下载发布页 Assets 下的 `BiliMusic-Android-2.0.0-preview.1.apk`，可用同页的 `SHA256SUMS.txt` 核对文件。此版本支持 Android 8.0 及以上的 64 位 ARM 和 x86 系统。应用名称为 **BiliMusic 预览版**，可与 Android 1.1.0 并排安装。请保留旧应用，并先导出歌单。使用 WebDAV 的用户还应备份 `bilimusic/sync.json`。迁移和回退方法见[分步说明](docs/migration.md#android-110)。全平台正式版仍需通过各端设备验证和发布检查。

## 使用

- **找歌**　从音乐排行榜、推荐、热歌、新歌、分类和关注动态浏览。支持视频、UP 主搜索及空间投稿。多 P 视频可以选择分集或整体播放。
- **听歌**　播放队列支持下一首插入、重新排序、随机、循环及批量移除。退出后恢复上下文。播放优先使用可用的本地下载。
- **看歌词**　支持官方字幕、网络歌词匹配、手动选择和 LRC 导入。可以调整偏移、点歌词跳转，或在桌面独立显示歌词。
- **整理资料库**　管理我喜欢、最近播放和自建歌单。登录后可访问 B 站历史与收藏夹。通过 JSON 转移歌单，或用 WebDAV 同步歌单和喜欢。

旧版本升级前请先[备份并核对数据](docs/migration.md)。Electron 的登录与 WebDAV 密码需要在新版重新授权。覆盖上传和下载会替换目标端的同步数据。

## 开发

所有客户端在进程内调用同一份 Rust 核心。平台负责原生界面、实际解码和系统集成。仅人机验证使用平台 WebView。

| 目标 | 界面与引擎 | 标准操作 |
|---|---|---|
| Android 8.0+，ARM64 / x86_64 | Kotlin、Jetpack Compose、Media3 ExoPlayer | `cargo xtask build android` |
| iPhone 和 iPad，iOS 17+ | SwiftUI、AVFoundation | `cargo xtask build ios` |
| macOS 14+ | SwiftUI、AVFoundation | `cargo xtask build macos` |
| Windows 10 2004+，x64 | C#、WinUI 3、MediaPlayer | `cargo xtask build windows` |

在 Git 检出目录安装 rustup 和宿主 C/C++ 工具链。仓库锁定 Rust 版本，SQLite 随核心编译。首次运行需要下载依赖。

```bash
cargo xtask doctor
cargo xtask status --json
cargo xtask check
```

`check` 验证核心、接口、架构、数据兼容性及测试工具。运行指定平台的 `build`、`test` 和 `package` 会自动生成相应绑定和设计变量。系统 SDK、设备与工具版本见[开发指南](docs/build.md)。

`cargo xtask status` 生成当前源码的功能矩阵。`cargo xtask parity` 要求全部必需项有本版本通过的测试证据。缺少设备或某个平台的运行结果时，严格检查会失败。请查看 `build/reports/parity.md`，不要用主机测试或截图代替原生验证。

## 贡献与使用范围

沿用仓库主线，按功能提交核心、平台接入、契约和测试。开发前阅读 [AGENTS.md](AGENTS.md)。历史版本由 MikannQAQ 设计与开发，原项目标注 Hanversion。

本项目供学习、研究和个人使用，与 Bilibili、Apple 及相关服务方无隶属或商业合作关系。正式客户端不内置歌曲、视频或歌词。请遵守服务条款、版权规定及当地法律，仅使用有权访问和保存的内容。
