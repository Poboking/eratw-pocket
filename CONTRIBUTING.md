# 参与 EraTW Pocket 开发

欢迎参与贡献。本文只列壳层开发的边界、构建测试与文案规则；安装教程与常见问题见 README 和 [FAQ](docs/faq.md)。

## 壳层与引擎的分工

EraTW Pocket 是 Android 宿主壳层（Compose 界面、资源解包、存档导入导出、音频、Mod/口上宿主装配与应用生命周期），游戏语义由 [Kotera](https://github.com/Poboking/Kotera) 引擎提供（Git 子模块位于 `Kotera/`，通过 Gradle composite build 接入）。

- **直接在本仓提 PR**：界面交互、Android 平台适配、存储与存档导入导出、素材/口上包导入流程、构建与工具链、崩溃诊断、文案与文档。
- **请改到 Kotera 提 PR**：游戏行为与原版不一致、内建函数语义、变量/角色状态、存档格式本身、ERB 编译器语义。壳层不要为单个游戏行为打语义补丁；不确定归属时先开 Issue 附上 PC 版 Emuera 对照表现。
- **Rust 引擎、原生绑定与 wgpu/canvas 呈现层**：在 [Rusera](https://github.com/Poboking/Rusera) 处理（持续开发已迁入该仓）。本仓当前挂载的 `Kotera/` 子模块仍是 Kotlin 引擎 pin，切换引擎 pin 属单独的对齐改动，不要在普通 PR 里顺手升子模块。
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

### 出包工具链（分仓版）

`devtools/pack_pocket.py` 是当前仓库的统一出包入口，串起工具链定位、Rust 原生库预检、erbc 新鲜度闸、Gradle 构建、APK 体检、归档/发布与 adb 安装：

```bash
# 无资源小包（开发 / CI 快速验证）
python3 devtools/pack_pocket.py --skip-assets

# 模拟器调试包：x86_64 + 独立包名；缺 erbc 或 erbc 不新鲜时自动重编
python3 devtools/pack_pocket.py --emulator --allow-incomplete --build-erbc

# 真机双 ABI 完整调试包（严格完整包另需 --ktx2-dir 与 --seed-qol-db）
python3 devtools/pack_pocket.py --mode debug --erbc-dir erbc-out \
    --ktx2-dir build/ktx2-out --seed-qol-db build/seeddb/qol_data.db

# 归档 / 发布玩家友好命名 / 安装到设备
python3 devtools/pack_pocket.py --emulator --allow-incomplete --archive \
    --publish-dir /path/to/share --install --launch

# 只体检已有 APK
python3 devtools/pack_pocket.py --verify-only --apk app/build/outputs/apk/debug/app-debug.apk
```

- 环境变量：`JAVA_HOME`（JDK 17+）、`ANDROID_HOME`、`GRADLE_USER_HOME`、`ERATW_GAMEDIR`（游戏根，含 `ERB/`）；也可用命令行 `--java-home` / `--android-home` / `--gradle-user-home` / `--game-root` 覆盖。
- 随仓 Rust 原生库位于 `app/src/main/jniLibs/<abi>/`。校验或重建（Rusera 源码默认取同级 `../Rusera`，NDK 取 SDK 下最新版）：

```bash
python3 devtools/build_rust_kernel.py --check
python3 devtools/build_rust_kernel.py --crates kernel --abis arm64-v8a,armeabi-v7a,x86_64
```

- `pack_pocket.py --archive` 归档到 `build/release-artifacts/`；`--publish-dir` 复制为 `【安卓直装】<游戏名> v<版本号>.apk` 并生成 `.sha256.txt`（debug 默认带日期后缀）。
- `devtools/pack_release.py` 是从旧 monorepo 迁入的历史脚本，不作为当前分仓结构的出包入口。
- 语料补丁闸（`Kotera/devtools/rust_manifest_freshness.py`）与 staging 同判据：补丁目标缺席、上游已带修后版、命中 `skip-sha256` 或续套点之前已修时，staging 不写留痕，闸会结合 `corpus-patches-applied.txt` 将其列为 no-op 豁免（261220 语料中的 CB-010/020/021/022/042/050/051 即此情形）；删留痕仍照旧判红。
- staging 的计数与落盘会跳过以 `.` 开头的隐藏路径（aapt2 不打包 `.gitignore`/`.gitattributes` 等），并按 ABI 数计算 APK 体积余量，避免 `package.report` 与实际 APK 条目/字节漂移。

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

## 协助规范（人工审核，无自动机器人）

本仓由小规模维护团队**人工**查看 Issue 与 PR，没有自动分诊、自动评审或自动合并机器人，也不承诺响应时限；GitHub Actions 只跑构建与测试，不会替维护者做决定。

- **按模板提报**：Issue 写清设备型号 / Android 版本 / 应用版本（或 `git rev-parse --short HEAD`）、复现步骤、期望 vs 实际；涉及闪退请附日志（logcat 关键段或应用内诊断导出）。玩法与原版不一致时，附 PC 版 Emuera 对照表现。
- **PR 保持单一主题**：按 `.github/PULL_REQUEST_TEMPLATE.md` 附受影响的模块、定向测试读数（命令 + `tests/failures/skipped` 与 XML 时间戳）、以及是否需要真机验证。不要顺手改无关模块、子模块 pin、版本号或测试阈值。
- **先对齐再动手**：模块边界调整、较大 UI 改版、新权限或新依赖前先开 Issue 简短对齐。
- **AI 辅助**：欢迎使用 AI 辅助，提交者对内容负责；在 PR 末尾简短说明 AI 参与的范围即可。新增玩家可见文案记得三语同加。
- **安全问题**：不要公开贴漏洞细节，按 [SECURITY.md](SECURITY.md) 私下报告。

### 不写代码也可以协助

- 在真机或模拟器上复现 Issue，补充机型、Android 版本、录屏/截图与日志；
- 校对三语 README、FAQ 与界面文案的翻译和过期描述；
- 整理常见问题，把反复出现的提问沉淀进 [docs/faq.md](docs/faq.md)；
- 协助分诊：确认、去重、把缺信息的 Issue 补齐为可复现报告。

## 版权与敏感配置

仓库**不收录、不分发** EraTW 游戏本体（脚本、图片、音频、配置）及第三方口上/Mod 内容，PR 里不要把这些文件贴进来。`local.report.properties`、签名密钥、上报令牌等本地敏感文件已被 gitignore，切勿强行提交。

提交 PR 时按模板附定向测试读数即可，CI 会自动跑 `.github/workflows/ci.yml`。
