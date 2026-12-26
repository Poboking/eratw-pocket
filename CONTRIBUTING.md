# 参与 EraTW Pocket 开发

欢迎参与贡献。本文只列壳层开发的边界、构建测试与文案规则；安装教程与常见问题见 README 和 [FAQ](docs/faq.md)。

## 壳层与引擎的分工

EraTW Pocket 是 Android 宿主壳层（Compose 界面、资源解包、存档导入导出、音频、Mod/口上宿主装配与应用生命周期），游戏语义由 [Kotera](https://github.com/Poboking/Kotera) 引擎提供（Git 子模块位于 `Kotera/`，通过 Gradle composite build 接入）。

- **直接在本仓提 PR**：界面交互、Android 平台适配、存储与存档导入导出、素材/口上包导入流程、构建与工具链、崩溃诊断、文案与文档。
- **请改到 Kotera 提 PR**：游戏行为与原版不一致、内建函数语义、变量/角色状态、存档格式本身、ERB 编译器语义。壳层不要为单个游戏行为打语义补丁；不确定归属时先开 Issue 附上 PC 版 Emuera 对照表现。
- **第三方游戏批量移植出包**：属于下游 [EraPorter](https://github.com/Poboking/EraPorter)，不在本仓按游戏写专属分支。

普通 bugfix、文案或文档改动可以直接提 PR；涉及模块边界调整或较大 UI 改版时，建议先开 Issue 简单对齐方向，避免返工。

## 克隆与本地构建

需要 JDK 17 与 Android SDK。引擎以子模块挂载，必须一并检出：

```bash
git clone --recurse-submodules https://github.com/Poboking/eratw-pocket.git
cd eratw-pocket
# 已有克隆时：
git submodule update --init --recursive
```

不附带游戏资源构建 Debug 包（仅供开发测试）：

```bash
./gradlew :app:assembleDebug -PeratwSkipAssets
```

GitHub 网页「Download ZIP」不含子模块内容，不能直接用来编译。

## 定向测试与静态检查

只跑受影响面的定向测试，不需要每次全量跑：

```bash
# 纯 JVM 模块
./gradlew :platform-common:test --tests "*SaveImport*"

# Android 模块注意点名带变体的任务（:app:test 是聚合任务，--tests 点在它上面会失效）
./gradlew :app:testDebugUnitTest --tests "*BasicTutorialCopyTest*"
```

- **AGP 变体任务的 `--tests` 通配可能静默漏类**：稳妥做法是指完整类名，跑完后看 `app/build/test-results/testDebugUnitTest/` 下 XML 的用例数、失败数与 `timestamp` 是否为本轮新生成；必要时加 `--rerun` 强制重跑。
- **提交前跑 `./gradlew detekt`**：增量闸只针对本次 diff 改动行报红，请直接修原代码，不加 `@Suppress` 或改阈值。
- 默认参数不带 `-PmodSamples` 时部分内置 Mod 用例会跳过；测内置 Mod 行为时可加 `-PmodSamples=1` 并在 PR 里注明。

## 文案与注释约定

- **玩家可见文案禁止硬编码在 Compose 组件里**：一律放进对应文案表（`app/src/main/kotlin/com/eratw/port/android/` 下的 `SettingsStrings.kt`、各 `*Copy.kt` 等），新增条目必须 **简体中文 / English / 日本語 三档同加**。
- 文案表条目增删后，同步更新对应的三语形状测试（断言条目集合/数量）。
- 日志、异常标识、语料文件名不属于 UI 文案，不必塞进文案表。
- 代码注释只解释设计原因、不变量和坑，不复述代码在做什么；PR 里不用堆大量测试夹具去测尚未稳定的内部实现，优先精炼的行为级断言。

## 版权与敏感配置

仓库**不收录、不分发** EraTW 游戏本体（脚本、图片、音频、配置）及第三方口上/Mod 内容，PR 里不要把这些文件贴进来。`local.report.properties`、签名密钥、上报令牌等本地敏感文件已被 gitignore，切勿强行提交。

提交 PR 时按模板附定向测试读数即可，CI 会自动跑 `.github/workflows/ci.yml`。
