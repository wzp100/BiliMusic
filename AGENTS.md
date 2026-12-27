# BiliMusic 开发约定

- 进入仓库先运行 `cargo xtask doctor` 与 `cargo xtask status --json`。在同一主线按功能开发，勿按平台拆长期分支。旧版行为和数据基准见 docs/migration.md。
- 所有通用业务逻辑、业务状态、网络协议、数据模型、解析、播放队列和持久化只在 core/ 中实现。平台负责原生 UI、交互状态及音频、媒控、安全存储、文件选择等系统能力。
- 不在平台侧直接调用 B 站业务接口、访问业务数据库或重复定义模型。用生成的命令与事件通信。播放实例 ID 必须随原生回调返回，不得在回调时查询新 ID 代替。
- 修改 Rust 公共接口或 design/tokens.json 后用 `cargo xtask generate bindings` 或 `cargo xtask generate design` 生成产物。禁止手改产物。保持既有接口、用户数据与 WebDAV v1 格式兼容。
- 在 Rust 对应命令、数据源或能力处声明稳定的 `@feature` ID。默认面向所有平台，专属能力注明范围。每个必需平台都要有真实入口、操作与结果断言。
- 通过 `cargo xtask check`、目标平台构建和测试、`cargo xtask parity` 验证。项目状态和覆盖率只由工具生成。不得跳过测试、伪造结果、移除要求或把未执行的检查标为通过。
- 不写入凭据、真实用户数据或签名密钥。迁移应可回滚、可重试，不覆盖原数据。
