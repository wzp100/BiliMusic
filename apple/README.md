# BiliMusic for Apple

BiliMusic 的 macOS / iOS 原生客户端，使用 SwiftUI + AVFoundation 实现。工程面向
macOS 27 与 iOS 27，直接采用系统 Liquid Glass API，而不是自绘玻璃背景。

Bundle ID：

- macOS：`com.hanversion.bilimusic`
- iOS：`com.hanversion.bilimusic.ios`

## 界面预览

| iPhone | iPad | iPad 深色 |
| --- | --- | --- |
| ![iPhone 首页](screenshots/ios-home.png) | ![iPad 首页](screenshots/ipad-home.png) | ![iPad 深色首页](screenshots/ipad-home-dark.png) |

## 要求

- Xcode 27 或更高版本
- macOS 27 / iOS 27 SDK
- XcodeGen（只在修改 `project.yml` 后需要）

## 运行

仓库已包含生成好的 `BiliMusic.xcodeproj`，可直接打开：

```bash
open apple/BiliMusic.xcodeproj
```

命令行构建：

```bash
cd apple

xcodebuild -project BiliMusic.xcodeproj \
  -scheme BiliMusic-macOS \
  -configuration Debug \
  -derivedDataPath build build

xcodebuild -project BiliMusic.xcodeproj \
  -scheme BiliMusic-iOS \
  -sdk iphonesimulator \
  -destination 'platform=iOS Simulator,name=iPhone 18 Pro' \
  -derivedDataPath build-ios build
```

修改 `project.yml` 后重新生成工程：

```bash
cd apple
xcodegen generate
```

## 自动化测试

iOS UI 测试覆盖首页排行榜加载、曲目播放、迷你播放器、全屏播放页、歌词区、
播放进度推进和关闭返回：

```bash
cd apple

xcodebuild test -project BiliMusic.xcodeproj \
  -scheme BiliMusic-iOS \
  -destination 'platform=iOS Simulator,name=iPhone 18 Pro' \
  -derivedDataPath build-ios \
  -resultBundlePath /tmp/BiliMusicUITest.xcresult
```

每次重跑请使用新的 `-resultBundlePath`，避免复用旧结果包。

## 功能

- 发现、音乐中心推荐、搜索、UP 主空间、分类与关注动态
- B站音频 DASH 流播放、队列、随机/循环、进度与音量
- 本地最近播放、喜欢、歌单与 JSON 导入导出
- 离线下载：按设置音质重新解析音源，显示进度，可取消、失败重试、删除和清空；
  播放时优先使用本地文件
- WebDAV 双向同步：同步歌单与「我喜欢」，兼容 Electron 版 `bilimusic/sync.json`；
  支持首次上传、双向合并、上传/下载覆盖、ETag 冲突检测和自动同步
- WebDAV 密码保存在 macOS 钥匙串，不写入 `UserDefaults` 或同步配置 JSON
- B站收藏夹、官方历史记录、评论、扫码登录
- B站官方字幕与网络同步歌词
- macOS 菜单栏播放器、系统媒体键与键盘快捷键
- iOS 迷你播放器底部配件、可收起玻璃标签栏与全屏播放页
- iOS / macOS 27 原生 Liquid Glass：玻璃按钮、播放栏、侧边栏账号卡片与标签栏

## 架构

```text
BiliMusic/
  App/       应用入口、全局状态、macOS 菜单命令
  Core/      B站会话/API、播放器、歌词、登录、下载、WebDAV、同步、本地资料库
  Design/    设计令牌、Liquid Glass 容器与复用组件
  Features/  发现、推荐、搜索、资料库、播放页、设置
  Platform/  macOS 与 iOS 各自的根布局
  Resources/ Info.plist、AppIcon、AccentColor
```

API 请求由 `BiliSession` 统一处理 Cookie、Referer、WBI 签名和首页 Cookie
预热。B站部分推荐接口会拦截没有 `buvid3` / `b_nut` 的新会话，因此首次请求前会
先访问 B站首页；推荐接口失效时使用
`/x/web-interface/wbi/index/top/feed/rcmd` 兜底。

播放使用 `AVPlayer`。B站 DASH 音频 URL 以 `.m4s` 结尾，AVFoundation 必须通过
`AVURLAssetOutOfBandMIMETypeKey = audio/mp4` 明确 MIME 类型，否则会报
`AVError -11828`。同时通过 `AVURLAssetHTTPHeaderFieldsKey` 注入 Referer 与 UA。

## macOS 安装包

打包脚本会构建 Release、签名 App、生成带 `Applications` 快捷方式的压缩 DMG，
并执行 `hdiutil verify`：

```bash
cd apple
chmod +x scripts/package-macos.sh
./scripts/package-macos.sh
```

产物路径为：

```text
apple/dist/BiliMusic-<version>-macOS.dmg
```

默认使用 ad-hoc 签名，适合本机安装与测试。若要使用自己的开发证书：

```bash
SIGN_IDENTITY="Apple Development: 你的名称 (TEAMID)" \
  ./scripts/package-macos.sh
```

正式对外分发还需要 Developer ID Application 签名、Apple 公证和 stapling；
当前脚本不会自动完成公证。未公证的 DMG 在其他 Mac 上可能触发 Gatekeeper
确认提示。

## 当前边界

- 离线下载已接入真实 B站音源；下载目录可迁移，播放器会优先读取本地文件。
- WebDAV 协议与合并逻辑已通过本地 mock 集成测试，但尚未覆盖所有第三方 WebDAV
  服务的非标准响应；真实服务仍需按实际供应商验证。
- 本地喜欢与自定义歌单保存于 `UserDefaults`，WebDAV 密码保存于系统钥匙串；
  登录 Cookie 使用系统 Cookie 存储。
- 正式分发前需要配置自己的开发团队、Bundle ID 和签名。

当前工程的签名已关闭，可直接构建并运行模拟器版本；安装到物理 iPhone 前，需要在
Xcode 中启用签名并选择自己的 Development Team。

## 已验证范围

- macOS 27：Debug 构建成功；首页排行榜与封面加载成功；浅色与深色模式的首页、
  底部播放栏和展开播放页布局正常，顶栏与右侧控制没有裁切；播放页可打开，歌词可
  加载并自动定位当前行，播放进度会前进。
- macOS 窄窗口：页面外壳不再横向裁切，Hero 顶部圆角完整；窄窗口下侧边栏自动收起、
  播放栏切换为紧凑布局，设置页与 WebDAV 输入区保持可操作。
- macOS 离线播放：使用真实 B站曲目下载后，把在线 URL 改为无效地址，播放器仍从
  本地文件起播并推进进度；另验证了下载索引在 App 新实例中可恢复。
- macOS WebDAV：本地 mock 覆盖首次上传、双向合并、墓碑删除、ETag 412 冲突；
  Keychain 测试确认同步配置 JSON 不含明文密码。
- iOS 27 模拟器（iPhone 18 Pro）：Debug 构建成功；首页数据与封面加载成功；
  Liquid Glass 标签栏可收起；迷你播放器、全屏播放页、歌词、进度推进和关闭返回
  通过 XCUITest。
- iOS 27 模拟器（iPad Pro 13-inch）：Debug 构建成功；浅色与深色模式下首页、玻璃
  标签栏和排行榜数据正常，封面可加载。

以下场景尚未完成实机或完整回归验证：iPad 横屏、iPad 播放页、深色模式全页面检查、
长时间播放、真实第三方 WebDAV 服务、物理断网、Apple 公证、其他 Mac 上的安装。
