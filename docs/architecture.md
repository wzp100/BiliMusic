# 架构和功能契约

## 一条命令的生命周期

以“下一首”为例，点击按钮、耳机媒体键和托盘菜单都派发同一条 `Command::Next`。Rust 决定有无下一首，处理随机与循环，分配播放实例，检查本地下载并解析在线音源。核心发出 `Playback` 和 `Audio`，系统播放器执行。真正开始输出后，引擎携带**加载时捕获**的实例 ID 回报 `Playing`。旧实例迟到的结束、失败和进度事件不会切换当前曲目。

| 边界 | 代码 | 负责 |
|---|---|---|
| 单写入者 | `core/src/app.rs`、`app/` | 命令排序、任务取消、事件分发、状态快照和持久化 |
| 共享值 | `model.rs`、`protocol.rs`、`platform/mod.rs` | 跨语言模型、命令、功能声明、模块事件和音频动作 |
| 业务 | `api/`、`network/`、`auth/`、`discover/`、`search/`、`podcasts/` | 服务协议、参数与签名、会话、缓存、解析、分页和去重 |
| 播放与歌词 | `playback/`、`lyrics/` | 队列、选源、重试、多 P、字幕与歌词候选、行定位及边界调度 |
| 数据 | `storage/`、`library/`、`sync/`、`download/`、`settings/` | 事务、迁移、合并、下载生命周期、偏好和版本信息 |
| 系统 | `platforms/android/platform/`、`platforms/apple/Platform/`、`platforms/windows/Platform/` | 媒体解码与系统控制、凭据、安全存储、文件选择和窗口生命周期 |
| 交互 | 各平台 UI 目录 | 导航、焦点、滚动、弹窗、布局、动画、拖动预览及无障碍 |

### 线程和所有权

- 每个运行中的安装实例只应有一个 `MusicCore` 写入者。构造参数为应用私有数据目录绝对路径、系统凭据库返回的不可见 JSON、旧版偏好快照。后两者缺省传空字符串。不要记录这些值、命令参数、Cookie、媒体签名地址和原始事件。
- `dispatch` 把命令投递到工作线程并返回正请求 ID。零表示已关闭或提交失败。`Cancel` 按请求 ID 取消。各类异步任务有代次，同一类的更新取代旧工作，下载按曲目标识分别管理。核心只接受当前代次的回调。
- 核心只在首次载入所有模块后发出一次 `Initialized`。收到它才开放业务界面，空资料库和空队列也是有效状态。之后的 `Snapshot` 只重发状态。启动时的 `Failed` 也可能表示旧数据未能导入，不能由此判断核心已退出。非主动关闭且事件流终止时，保留可见的故障提示，停止向已关闭的实例发送命令。
- 每个句柄有一个非 UI 线程调用阻塞式 `next_event`，再将投影更新派发给 UI 线程。`Snapshot` 可用于窗口重建。`Failed` 携带请求 ID 和统一的 `Failure`。`Vault` 必须交给系统凭据存储，失败时发送 `VaultFailed`。不用帧回调轮询事件。
- 关闭时停止原生回调，调用 `shutdown` 让读者退出并落盘，再释放句柄。Kotlin 和 Swift 使用 UniFFI。Windows 由 `bindings/dotnet/Client.cs` 校验 ABI 版本，使用生成的 Cdecl 声明。`bm_open` 返回整型句柄，`bm_next` 返回的 UTF-8 字符串由接收方用 `bm_free` 恰好释放一次，`bm_close` 结束会话。
- 只有 Windows 解码器通过 `bm_media_*` 将 Range 读取转换为可定位的流。独立媒体句柄在释放时取消网络读取。此流只传音频字节。应用命令与状态均在进程内传递。

列表切换先发出加载事件，然后清空旧列表。结果或错误到达后才清除对应请求的加载状态。客户端根据请求 ID 维护加载指示，不能用空列表推断请求已经完成。

评论面板用 `CommentPage` 请求指定视频的评论，接收 `CommentResults`。Rust 分开保存主列表与评论的分页位置，两类请求可以同时进行。加载下一页时，客户端传入当前面板的查询标识和 `append=true`，只显示同一视频的结果。收起评论后，刷新和加载更多仍操作原来的榜单、搜索或收藏夹。多选、滚动位置等界面状态按歌单 ID 隔离，切换歌单时清除勾选。

### 播放与同步

逻辑队列保存稳定条目键，因此同一曲目多次入队也能准确移动和删除。音频实例 ID 与曲目 ID、队列键、请求 ID 各有用途。播放器仅以原生引擎反馈作为实际进度。Rust 通过单独的 `Position`、`Line`、`Offset` 和 `DownloadProgress` 事件同步增量。从服务响应解析出可用音轨后，核心先发出按播放实例区分的 `SourceResolved`。`ResolutionTiming` 使用单调时钟记录各段耗时，标明是否使用真实网络。命中本地文件时没有该事件。播放时约每 250 ms 校正位置，UI 在本机插值。歌词改变时才传整组文本。歌词计时器会在跳转、暂停和切歌时重新评估。

SQLite 只有核心访问，时间单位在命令和事件中为毫秒。兼容旧曲目 JSON 的 `duration` 字段保留秒。播放位置、队列、歌词缓存、手工匹配和偏移独立保存。同步合并采用同一份 Rust v1 实现，规则见[迁移说明](migration.md)。收藏夹的可见性由界面报告，刷新计时由核心负责，离开页面或进入后台即取消。

### 平台依赖边界

`cargo xtask check architecture` 检查原生产品源码和生成接口的类型名。平台代码不能新建同名记录、命令或事件枚举，也不能直接接入业务 HTTP 客户端和 SQLite、Room 等数据库工具。使用系统媒体数据源、原生图片加载器、安全存储和验证用 WebView。检查会忽略注释。界面上的说明文字可以提到数据库文件名，但不能把业务接口地址直接写入平台层。

这项检查能识别常见的依赖、接口地址和跨行声明，诊断会显示文件、行号、类别与匹配的名称。它无法判断所有间接依赖或行为语义。调整适配层时还要运行真实平台场景。为新语言添加规则时，在 `tools/xtask/src/boundary.rs` 中同时提供会触发拦截的片段与合法的对照用法。

## 新增功能

1. 在同一功能分支修改 Rust 模型和命令。业务命令或数据源的枚举项使用文档标记，例如 `/// @feature lyrics.offset`。直接关联多个能力时可写多行。省略范围即面向全部平台。复用既有入口的组合操作可在范围后写 `via=playback.next,playback.next`，检查器要求这些入口存在且测试按顺序触发后断言结果。纯核心能力用 `core`，桌面能力用 `desktop`，独占系统能力用平台名。生命周期和内部协议的例外由生成器显式限制。
2. 使用 `cargo xtask generate bindings`。Kotlin / Swift 由 UniFFI 读取实际宿主库。`tools/xtask/src/schema.rs` 读取 Rust 语法树生成 C# 数据类型、序列化分派和 P/Invoke。`tests/contracts/protocol-v1.json` 固定既有字段、顺序、序列化规则、签名及功能范围。现有枚举只在尾部增加成员，破坏性变更须单独设计版本迁移。不要重新生成历史基线来规避兼容校验。
3. 如需更改设计，在 `design/tokens.json` 修改颜色、间距、字号、圆角和断点，再运行 `cargo xtask generate design`。生成的 `AndroidTheme.kt`、`AppleTheme.swift` 和 `WindowsTheme.xaml` 不纳入版本控制。
4. 给每个适用平台接入操作。Compose 使用 `testTag`，SwiftUI 使用 `accessibilityIdentifier`，WinUI 使用 `AutomationProperties.AutomationId`。稳定 ID 表示操作，标签可本地化。系统级操作通过设备事件或桌面自动化触发。
5. 在 `tests/scenarios/`、`tests/contracts/` 或 `tests/compatibility/` 添加同名 Rust 测试，ID 中点替换为下划线。在 `tests/scenarios/ui.json` 写一份跨平台操作和结果断言。不要只断言被点击按钮仍然存在。例如播放暂停需要从播放状态切换为暂停状态。
6. 执行 `cargo xtask check`、绑定和目标平台测试，再看 `cargo xtask parity`。主机回归可以快速调试，真实平台测试负责生成对应的验证证据。

## 如何读报告

`status` 成功表示报告生成完成。检查 `complete`、`features`、`cells`、`platforms`、`evidence`、`matrix` 和 `failures` 判断覆盖情况。`features.verified` 只统计所有适用列都通过的功能。`cells.verified` 是通过的功能与平台组合数。`parity` 会对任何遗漏返回非零退出码。

`evidence` 分列核心、接口契约和各平台测试。`android-host` 是单独的补充报告，设备列不读取这个报告。`missing` 表示没有报告，`stale` 表示源码或版本不符，`running` 表示尚未收到结束记录，`interrupted` 表示执行命令因构建、设备或其他错误提前结束。完整报告按测试结果标为 `passed` 或 `failed`。中断与未执行项均不可计入覆盖率。

工具对 Git 提交和工作区内容分别取标识。文件列表覆盖受版本控制文件与未忽略的新文件，文本统一换行，二进制按原字节处理。开始运行会失效该组旧报告。仅使用当前源码的完整结果，失败、跳过、空结果、过期和未执行均不能计入通过。原生测试从 Android JUnit、Apple XCResult 和 Windows TRX 解析。平台代码中的字符串仅用于静态诊断，成功必须有真实场景结果。

原生报告只将生成的 `bm_…` 与 `test_bm_…` 方法关联到功能 ID。附加测试单独保留在结果中，失败或跳过都会令该次测试不合格。Windows TRX 的每条结果要有明确的 `outcome`。缺少该字段的记录视为无效。

新增 `platforms/<name>/` 会自动继承通用要求。Apple 工程展开为三个独立验证目标。给新平台增加生成器、测试运行器、结果解析及 CI 任务后才能通过严格检查。HarmonyOS 未来可以按此接入 ArkUI 和 AVPlayer。
