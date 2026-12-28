# 构建、验证与打包

从 Git 检出目录执行命令，保留 `.git` 供报告标识源码。`cargo xtask` 使用 `--locked`。首次运行需要访问包仓库，之后可复用 Cargo、Gradle 和 NuGet 缓存。启动应用无需本地 HTTP 服务。

## 先验证核心

安装 Git、rustup、系统 C/C++ 编译工具、链接器和 Perl。Linux 可使用发行版的 `build-essential` 及 `pkg-config`。工具链由 `rust-toolchain.toml` 指定，SQLite 随 `rusqlite` 编译。进入仓库后运行以下命令。

```bash
cargo xtask doctor
cargo xtask status --json
cargo xtask check
cargo xtask test performance --json
```

`doctor` 枚举本机工具、SDK 和 Rust 目标。缺少其他宿主工具会显示空值。`check` 运行 rustfmt、全部目标和特性的 Clippy、架构边界检查、协议兼容检查、设计生成、Rust 测试及开发工具测试。也可单独运行以下操作。

| 命令 | 用途 |
|---|---|
| `cargo xtask check architecture` | 检查依赖边界、协议与操作场景 |
| `cargo xtask test core` | 单元测试、状态机、旧版兼容、SQLite 及本地 WebDAV 集成 |
| `cargo xtask test contracts` | API 响应、参数及解析契约 |
| `cargo xtask generate contracts` | 生成 API 清单、功能定义及 C# 代码 |
| `cargo xtask generate bindings` | 构建宿主核心，从 Rust 生成 Kotlin、Swift、C# 三套绑定 |
| `cargo xtask generate design` | 由 `design/tokens.json`、`design/icons/BiliMusic.png` 和 `design/assets/AppleIconSizes.json` 生成主题、系统强调色及原生图标 |
| `cargo xtask generate scenarios` | 将共享场景编译为各测试框架中的具名用例，并暂存合成音频 |
| `cargo xtask test bindings` | 同机运行 Swift、Kotlin 和 C# 的真实动态库调用 |
| `cargo xtask test performance` | 核心启动、连续切歌、时间轴和常驻内存采样 |

Swift 联测还编译客户端实际使用的 `MusicClient`，在临时目录使用 SQLite，验证数据投影、播放指令和停止流程。此测试记录音频动作。只有 Apple 原生测试能验证 AVFoundation、钥匙串和 SwiftUI。

绑定联测可在同一台 Linux 主机完成，需要 Swift 6.2、JDK 21、Gradle 8.13、.NET SDK 8.0.4xx。`global.json` 选择该 SDK 功能带的最新补丁。所有操作可追加 `--json`，最终 JSON 写入标准输出，构建与诊断日志写入标准错误。自动化同时检查退出码与 `ok`。

## Android

安装 JDK 21 和 Gradle 8.13，设置 `JAVA_HOME`、`ANDROID_HOME`，确保 Gradle、SDK 命令行工具和 `adb` 在 PATH 中。准备 SDK 和目标，按 SDK 工具提示确认适用许可。

```bash
sdkmanager 'platform-tools' 'platforms;android-35' 'build-tools;35.0.0' 'ndk;27.2.12479018'
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/27.2.12479018"
rustup target add aarch64-linux-android x86_64-linux-android
cargo xtask build android
cargo xtask test android-host
```

`build` 在 `platforms/android/app/build/outputs/apk/debug/` 产生可侧载的调试 APK，使用 `com.hanversion.bilimusic.debug`。构建和打包会分别检查 APK 中的压缩条目对齐方式与所有原生库的 ELF 加载段，要求支持 16 KiB 内存页。在选定的测试机运行普通构建可使用以下命令。

```bash
adb devices
adb install -r platforms/android/app/build/outputs/apk/debug/app-debug.apk
adb shell am start -W -n com.hanversion.bilimusic.debug/music.bili.app.MainActivity
```

`android-host` 使用 Robolectric、Compose、JNA、宿主 Rust 库和临时 SQLite，包含截图回归。全部 Android 场景也会在主机执行。播放场景驱动真实 Activity、MusicService、Media3 解码器和共享核心，主机模拟系统、音频输出和跨进程连接。媒体控制场景通过 Media3 控制器暂停。主机结果单独保存到 `build/reports/android-host.json`，不计入设备列。漏跑、跳过或测试失败均会阻止通过。首次会下载 Android 35 的仪器化系统镜像依赖。`test android` 还需要已解锁的独立测试机或模拟器，建议 API 35、x86_64、开启硬件加速。不要选择含个人数据的设备。Gradle 设备测试可能卸载测试包。确保仅有期望的目标连接。

```bash
cargo xtask test android
cargo xtask package android
```

人机验证使用系统 WebView。可先运行 `adb shell dumpsys webviewupdate` 确认系统选中了有效的提供程序。部分 Android 8 模拟器镜像虽然预装了 WebView，提供程序的包名却与系统配置不匹配。组件不可用时，应用会提供恢复指引并保留扫码登录入口。主机测试另行检查这种情形。设备上的 `auth.captcha` 场景要求实际创建 WebView 并加载本地验证内容，使用备用入口不能算该场景通过。

设备用例由测试框架控制 Compose 的动画时钟，按帧读取界面，避免连续的进度条动画阻塞 Espresso。音频、服务和超时使用设备时钟。未启用硬件加速时，模拟器的设备时间可能显著偏离宿主时间。模拟器结果仅用于功能验证。物理设备基准独立测量原生帧率。

慢速模拟器可用 `BILIMUSIC_ANDROID_TIMEOUT_MS` 设置单步最长等待时间，范围为 1000 至 600000 毫秒。设备用例通过系统媒体键、真实服务和 Media3 验证。用例安装的是带离线测试传输层的调试包，测试结束后要再次运行 `build android` 才会得到普通调试包。

默认由 Gradle 管理设备测试。无硬件加速时如遇设备安装超时，可通过 ADB 启动同一套 AndroidJUnitRunner 用例。用 `adb devices` 确认专用模拟器序列号。此方式先传输 APK，再调用系统包管理器覆盖安装对应的调试包，保留原始结果 `build/results/android/instrumentation.txt`，检查每个用例的开始、终止、状态及最终计数。未完成的运行无法作为通过依据。

```bash
ANDROID_SERIAL=emulator-5556 BILIMUSIC_ANDROID_RUNNER=adb \
BILIMUSIC_ANDROID_TIMEOUT_MS=600000 cargo xtask test android
```

### Android 预览包

预览版沿用 `cargo xtask package android`。Gradle 从工作区 Cargo.toml 读取版本，以便设置中的版本和系统显示一致。含 `-preview.` 的版本使用独立的发行包名 `com.hanversion.bilimusic.preview`，不能覆盖 Android 1.1.0。普通调试包仍使用 `.debug`。升级时需保持同一包名、同一签名，并提高 versionCode。

授权维护者推送 `release/native-2.0.0-preview.1` 这类短期分支时，会运行全平台验证。分支名必须和包内版本相符。核心和 Android 通过后，独立的签名任务检查未签名包、提交和测试状态，再使用仓库原有的 Android 签名配置。签名证书与 v1.1.0 对照，制品名为 `android-signed-preview`。只有该任务使用签名凭据，不运行仓库代码，不自动发布。预览版必须明确标为预发布，不更新稳定分发入口。全平台正式版仍由下方的一致性检查和包校验约束。

如需把 Android 安装包放入 GitHub 发布草稿，先准备与分支版本相同的预发布草稿（例如 `v2.0.0-preview.1`），目标设为完整的提交 SHA。只有版本和提交都匹配时，独立任务才会把校验过的 APK、SHA256SUMS.txt 和测试报告压缩包上传到草稿中。它不会创建或发布版本，也不会替换已有文件。发布前应核对证书、安装和数据迁移结果，移除草稿中供内部复查的测试报告。若没有匹配的草稿，可在当前 Actions 运行中手动下载制品。

## Windows

使用 Windows 10 2004 或更新系统、.NET SDK 8.0.4xx、Visual Studio 2022 的 C++ 桌面工具与 Windows SDK 10.0.26100，安装 PowerShell 7。Rust 使用 `x86_64-pc-windows-msvc`。WinUI 3 与 Windows App SDK 版本在应用项目和 NuGet 锁文件内。人机验证需要系统 WebView2 Runtime。

```powershell
cargo xtask build windows
cargo xtask test windows
cargo xtask package windows
```

测试运行独立的 WinUI 程序，使用 UI Automation 和桌面媒体键。请使用带 Explorer 任务栏、可用音频输出、未锁屏的交互式会话。关闭其他可能接收系统媒体键的播放器。打包调用 Windows SDK 的 MakeAppx，生成包含运行时和 Rust DLL 的 x64 MSIX。安装前需使用与清单发布者相符的受信任证书签名。

## Apple

使用 macOS、Xcode 16 或更新版本、XcodeGen，以及至少一个 iOS 17+ 的 iPhone 和 iPad 模拟器。`xcode-select -p` 应指向完整 Xcode。先安装各架构标准库。

```bash
brew install xcodegen
rustup target add aarch64-apple-ios aarch64-apple-ios-sim x86_64-apple-ios aarch64-apple-darwin x86_64-apple-darwin
cargo xtask build ios
cargo xtask build macos
cargo xtask test apple
cargo xtask package ios
cargo xtask package macos
```

构建自动合并真机、模拟器和 Mac 切片到 `BiliMusicCore.xcframework`，生成 `platforms/apple/BiliMusic.xcodeproj`。iPhone 和 iPad 共用应用目标。也可分别执行 `test ios`、`test ipados`、`test macos`。用 `xcrun simctl list devices available` 查询设备，将 `IOS_DESTINATION` 和 `IPADOS_DESTINATION` 设置为对应 UDID 可指定模拟器。macOS UI 测试需要交互式桌面、辅助功能和 UI 自动化权限。签名真机安装需另行选定开发团队和配置文件。

## 持续集成

`.github/workflows/build.yml` 为主线推送、拉取请求和合并队列分别运行 Linux、Windows、iPhone、iPad 和 Mac 验证。Android 使用支持 KVM 的 Linux runner。Apple 构建同时最多使用两台 Mac。Windows 托管机在测试前启动音频服务，播放验证依然需要真实可用的输出端点。必要时通过仓库变量 `BILIMUSIC_WINDOWS_RUNNER`、`BILIMUSIC_APPLE_RUNNER` 选择具有系统媒体和桌面权限的隔离 runner。不要让来自外部贡献者的代码接触持久化的个人账号、生产密钥或可信设备。

在仓库分支保护或规则集中，将 **Required platform parity** 设为必需检查。工作流会返回失败，能否阻止合并由仓库规则决定。常规验证只读仓库。Android 预览版的草稿上传和签名包安装验证需要访问未公开的草稿，均不会自动发布。安装验证在独立的 Android 8.0 模拟器中安装两个版本、核对独立 UID，再冷启动预览版两次。

同一提交的原生验证报告可在独立检出目录中合并。把 `evidence-*` 解压到 `build/reports/`，把 `product-*` 的平台子目录解压到 `build/packages/`。不要覆盖其他平台报告，也不要合并不同源码的结果。

```bash
cargo xtask status --json
cargo xtask parity
cargo xtask verify packages
```

| 目录 | 文件 |
|---|---|
| `build/bindings/`、`build/design/` | 生成代码和原生资源 |
| `build/reports/` | 机器可读 API、特性、测试、性能、`parity.json` 与 `parity.md` |
| `build/results/`、`build/screenshots/` | 原生运行结果、截图和差异诊断 |
| `build/packages/android/` | `app-release-unsigned.apk` |
| `build/packages/windows/` | `BiliMusic-x64-unsigned.msix` |
| `build/packages/ios/`、`build/packages/macos/` | 未签名的应用包 ZIP |

`package` 只针对一台宿主编译，旁边的 `manifest.json` 记录源码、提交、构建配置、编译器、SDK、锁文件摘要、当时的验证状态和产物 SHA-256。`verify packages` 在验证全部必需报告和四份包摘要后生成 `build/reports/release.json`。本地单包可以先构建，正式交付前必须通过跨平台验证和适用的真机检查。发布证书、签名、公证及商店提交由发行方管理。签名会改变文件，签名后需重新计算发布摘要。

### 复现原则

- 不要在同一检出目录并行生成不同配置的绑定、应用或报告。正在执行验证时修改源码会让该次报告过期。各平台 CI 任务使用独立检出目录。
- 通过 `cargo xtask status` 查看缺失项。当前源码没有有效的原生测试结果时，即使主机测试成功，原生项仍显示未验证。
- 自动化测试使用合成数据和独立临时目录。调试测试专用的 `test-transport` 只有在调试断言和 Cargo 特性同时开启时可用。正常应用仍需访问 B 站、对应歌词源、图片与音频服务，WebDAV 功能需用户自行配置服务。


## 真机与性能

`cargo xtask test performance` 使用公开命令和真实 SQLite 测量冷导入、重开、1000 首队列连续切换 2000 次、40 个歌词边界、暂停进入后台后的事件和 Linux 常驻内存。播放器进度由 250 ms 的模拟采样提供。切歌和歌词的 P95 上限均为 100 ms，Linux 预热后的常驻内存增长上限为 12 MiB。主机测试无法给出显示帧率、耗电和在线起播时间，这些字段为空。

在专用的 Android 真机上，先用 `cargo xtask test android` 确认后台播放、系统媒体键和恢复，再运行 `cargo xtask test android-device`。只连接一台已解锁、已授权的测试设备。该命令安装调试测试包并通过真实 Media3 播放合成 PCM。它会拒绝使用模拟器作为硬件性能证据。在干净的交互会话分别以 60 Hz 和 120 Hz 运行，保留每次 `build/reports/android-device.json`。可在主分支手动运行工作流，选择 `device`，需要准备带 `bilimusic-android-device` 标签的独立 Linux x64 runner。

检查以下指标。

- 从启动 Activity 到能操作播放器的时间、发送切歌到收到新实例的延迟、到引擎报告正在播放的延迟。后两者分别采样 36 次。
- 40 个歌词边界事件到达时，读取 ExoPlayer 实际位置，与歌词时间戳比较。缺行或任一关键 P95 超过 100 ms 都会失败。
- 窗口帧耗时、相对该刷新率超预算的帧数、缺失的计数报告、进程 PSS 序列。在支持电量计且设备未充电时估计整机平均放电功率。建议固定亮度、温度和音量，使用无线调试，单独采集空闲对照。此值不能单独归因于应用。
- 对 Apple 使用 Instruments，在 Windows 使用 Windows Performance Recorder 分析帧和能耗。真机验收还应覆盖蓝牙、耳机拔插、系统打断、锁屏、弱网和切换输出端口。

### 单独测量在线起播

在同一台 Android 真机上，设置 `BILIMUSIC_BENCHMARK_BVID` 为可公开播放的 12 位 BV 号，再运行 `cargo xtask test android-online --json`。此命令会请求 B 站、加载音频并播放，建议事先调低音量。仅在明确运行此命令时进行。使用独立的匿名临时目录，关闭自动同步和歌词搜索，核心编译时不启用离线测试传输层。普通 CI 只编译测量代码。

在 `build/reports/android-online.json` 查看这一次起播的毫秒数据。报告只包含计时、设备型号、SDK 与构建标识，不含曲目、账号和播放地址。

| 指标 | 含义 |
|---|---|
| `detailRequestMs`、`playUrlRequestMs`、`sourceSelectionMs` | Rust 请求视频详情、获取播放信息（含重试）、从响应选择音轨的各段耗时 |
| `sourceResolvedAtMs`、`bufferingAtMs` | 从发出播放指令到客户端收到解析结果、Media3 首次开始缓冲的时间 |
| `initialBufferMs`、`decoderInitializationMs` | 首次缓冲至就绪的间隔、Media3 报告的解码器初始化耗时。两者可重叠 |
| `decoderReadyAtMs`、`playerReadyAtMs`、`playingAtMs` | 相对播放指令的解码器初始化完毕、播放器就绪和开始播放时间 |
| `networkStartupMs` | 从播放指令到 Media3 报告音频输出位置首次推进。此值不含扬声器或蓝牙链路的声学测量 |

一次测量只接受同一播放实例。缺少里程碑、切换音源、出现离线样本或测试中断均不会生成成功结果。跨设备比较时请控制网络、音质与测试视频，逐次归档独立报告。
