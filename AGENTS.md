# AGENTS.md — AI 编程助手协助规范

先读 [README.md](README.md) 与 [CONTRIBUTING.md](CONTRIBUTING.md)；本文件只补充自动化协助者不得违反的不变量。

- **壳层边界**：本仓只做 Android 宿主壳层（Compose UI、资源解包、存档导入导出、音频、Mod/口上宿主装配）。游戏语义、内建函数、变量系统、存档格式、ERB 编译属 `Poboking/Kotera`；Rust 引擎、原生绑定与 wgpu 呈现属 `Poboking/Rusera`；批量移植出包属 `Poboking/EraPorter`。不要为单个游戏在壳层打语义补丁。
- **子模块纪律**：`Kotera/` 是引擎子模块（Gradle composite build 接入）。不要在普通 PR 里顺手改子模块 pin、版本号或测试阈值。
- **文案三语**：玩家可见文案禁止内联字面量，必须进对应文案表并 **简中 / English / 日本語 三档同加**；增删条目后同步改三语形状测试。
- **测试**：只跑受影响面的定向测试（Android 模块点名带变体的任务如 `:app:testDebugUnitTest`，核对 XML 计数与 timestamp）；提交前 `./gradlew detekt`，直接修代码，不加 `@Suppress`。
- **禁止带入**游戏本体（ERB/图片/音频/存档）、第三方 Mod 内容、`local.report.properties`、签名密钥或令牌；本仓不收录、不分发游戏资源。
- **人工审查**：本仓没有分诊/评审机器人（CI 只跑构建与测试），Issue 与 PR 需自解释；PR 末尾用一句话说明 AI 参与范围。