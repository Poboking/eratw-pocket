import com.eratw.port.buildlogic.ConvertArtProfileTask
import com.eratw.port.buildlogic.StageGameAssetsTask
import com.eratw.port.buildlogic.SeedQolDbSqliteHeader
import com.eratw.port.buildlogic.bundledSuffixes
import com.eratw.port.buildlogic.stagedDataDirs
import com.eratw.port.buildlogic.stagedConfigFiles
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.testing.Test

plugins {
    alias(libs.plugins.android.application)
    // W3（AGP 9 内置 Kotlin）：不再 apply org.jetbrains.kotlin.android —— AGP 9.0 起内置 Kotlin
    // 默认启用，显式 apply 与新 DSL 不兼容会硬报错（官方迁移：developer.android.com/build/migrate-to-built-in-kotlin）。
    // KGP 版本由根 plugins 块的 kotlin.jvm / kotlin.compose 2.4.21 自动对齐（≥2.2.10）。
    // 壳层 UI 用 Jetpack Compose（游戏画面仍是 CanvasConsoleView，经 AndroidView 嵌入）。
    alias(libs.plugins.kotlin.compose)
}

// 目标 ABI 白名单：默认只留真机在用的两个 32/64 位 ARM 变体；
// -PeratwAbi=x86_64 之类的值覆盖它（逗号分隔）。app/src/main/jniLibs 已随仓提供
// librusera_kernel_ffi / librusera_host_ffi / librusera_wgpu 三件套（见 devtools/build_rust_kernel.py），
// Kotera 子模块的 liberatw_* 由下方 Sync 任务合入；AGP 会按本表裁掉未请求的 ABI。
val abiList: List<String> = (providers.gradleProperty("eratwAbi").orNull ?: "arm64-v8a,armeabi-v7a")
    .split(',')
    .map { it.trim() }
    .filter { it.isNotEmpty() }

// ===========================================================================
// 随包口径（M10-PKG400）：装机即玩 = 程序产物 + CSV/resources/sound/plugins/emuera.config 全进 APK assets，
// 首启由 platform/storage/GameAssetInstaller 自行解包，不接 adb、不推文件。
//
// 缺省**开**（产品判据是「一条命令出能玩的包」），三个出口：
//   -PeratwSkipAssets=1      日常开发打包：一个随包条目都不搬（APK 回到 ~4 MB）；
//   -PeratwGameRoot=<目录>   显式指定游戏根（缺省读环境变量 ERATW_GAMEDIR，AGENTS 第 5 节已导出）；
//   -PeratwErbcDir=<目录>    显式指定 erbc 产物目录（缺省读 ERATW_ERBC_DIR，再兜底 erbcc 的
//                            tools/erbcc/build/erbc-out/erbc.v1）；两处都没有就只随包语料，
//                            并打出「这个 APK 装上也玩不了」的告警（不许静默出残包）。
// 缺产物**不失败**（CI 与新人 clone 直接 assembleDebug 要能过），要「必须完整」就用
//   -PeratwRequireComplete=1 —— 组长出正式包时用它，缺任一类条目当场挡住。
//
// 预置图数据（「跳过首次建图」包）：-PeratwSeedQolDb=<绝对路径 qol_data.db>
//   出包期由 devtools/gen_qol_seeddb.py 建好库，staging 时整份覆盖 plugins/qol_data.db
//   （先 delete 断开指向只读语料的硬链接再写），玩家首装即拿到建好的库，不必真机跑
//   36418 行 INSERT + VACUUM；report 留 seed-qol-db / seed-qol-db-source 两行自证。
//   缺省不给 = 随包字节与改前逐字节相同。第三方语料（-PeratwForeignCorpus）自带自己的图，
//   给了 seed 也忽略并 warn；-PeratwRequireComplete 下非第三方语料缺 seed 直接判红。
//
// 新鲜度（PK-3 收口）：给了 erbc 目录就必须能自证「出自当前 Rust 默认链 + 当前语料 +
// 当前补丁集」——stageGameAssets 执行体调 devtools/rust_manifest_freshness.py，以 Rust 侧
// manifest.txt 为唯一判据：corpus-root 字段、source 逐文件 size/sha、corpus-patches-digest
// （复用 rustcc_entry 帧摘要）、corpus-patch 留痕 ↔ index.yaml、artifact 四件套自证；红文案
// 指名到具体字段/文件。旧 CMP-66 内核（version/build-mode/compiler-digest 口径）不再是 app
// staging 的判据（ErbcFreshness.kt 与 freshness-parity 内核保留给既有单测/其它 lane）。
// 显式 `-PeratwErbcDir` 不符即**失败**；兜底目录沿用「警告 + report
// 标记」的旧政策，正式包由 -PeratwRequireComplete 挡。fixture 流程（伪产物没有真
// manifest）用 -PeratwAllowStaleErbc=1 放行，该开关与 -PeratwRequireComplete 互斥。
//
// 清单 ↔ 随包对账（CMP-74）：erbcc 的 `manifest.txt`（manifest-format 2）登记产物目录里的
// program.erbc / program.meta / program.stmt.idx；分片在打包期才发生，所以本任务在随包清单
// 末尾追加 `manifest-source package` 段（package-artifact 逐文件、container-artifact 整容器、
// container-shards + shard 逐片 sha256），并把清单自身的 sha 写进 `package.report` 的
// `manifest-sha256`。`tools/apkpack/inspect_apk.py` 据此三方对账（清单/parts/实包）。
// 旧产物（无 manifest-format 行）由本任务补标记后照常出包，但建议重编拿新格式。
//
// 出正式包（AGENTS 第 5 节的 env 都导出的话，游戏根不用再传 -PeratwGameRoot）：
//   ./gradlew --configure-on-demand :app:assembleDebug -PeratwRequireComplete=1
//   python tools/apkpack/inspect_apk.py --require-bundled
// 机制自证（不跑 328 MB 全量编译时，用伪游戏根把分片/清单/STORED/幂等跑一遍）：
//   python tools/apkpack/make_fixture.py
//   ./gradlew --configure-on-demand :app:assembleDebug -PeratwGameRoot=<fixture>/game \
//       -PeratwErbcDir=<fixture>/game/erbc.v1 -PeratwErbcChunkMb=1 -PeratwAllowStaleErbc=1
//   python tools/apkpack/inspect_apk.py --require-bundled
// 日常小包：./gradlew --configure-on-demand :app:assembleDebug -PeratwSkipAssets=1
//
// 体积测算（2026-10-21 在 开发机 实测量；数字都在 :app:clean 之后取，增量打包会留下
// 上一版大条目造成的空洞、读数虚高）：
//   程序产物 STORED        378,023,628 B（program.erbc 328,799,098 + program.meta 49,224,530）
//   resources/            327,799,249 B（3,399 个文件，2,547 webp + 592 png 为主，最大单条 9.1 MB）
//   sound/                  6,658,822 B（52 个文件，含 18 个无后缀零字节 `bgm` 标记）
//   CSV/                      567,311 B（222 个文件，含 19 个 .als）
//   plugins/                1,350,000 B（8 个文件：MAP_FROMXML/DT_FROMXML 运行期要读的 XML + 两个 dll）
//   emuera.config + 兜底        4,075 B
//   ⇒ 随包合计            713,052,089 B（679.9 MiB）
//   ⇒ 打包开销实测 5,245,013 B（dex + resources.arsc + 签名 + 1.1 MB 自带字体）
//   ⇒ **全 STORED 随包 APK 实测 718,297,161 B（685.0 MiB），一条命令 54 秒出包**
//     （2026-10-21 在 开发机：真语料 + 按真产物字节数做的伪程序 328,799,098 + 49,224,530 B；
//      伪程序只为量体积与验机制，正式包必须换 :tools:erbcc:compileCorpus 的真产物）
//   ⇒ 「APK ≤ 420 MB」与「程序条目 STORED」在算术上不能同时成立：只有把程序条目改
//     DEFLATE（-PeratwErbcCompress，实测 378 MB → 84,747,684 B）才落到 **约 425 MB**，
//     离 420 还差 5 MB。压缩条目没有字节数可对账，换代改由侧车声明的 `program-sha256`
//     判定并重拷（GameAssetInstaller.compressedPairStale：同版异内容、盘上缺摘要都自愈），
//     所以压缩档不存在「APK 升级后旧产物不会被换掉」的问题。缺省仍走 STORED（解包路径最简）；
//     上限由 `package.report` 自描述、由 tools/apkpack/inspect_apk.py 逐类对账卡；
//     要出 420 MB 那一档显式加 -PeratwErbcCompress，核验时配 --allow-compressed。
// ===========================================================================

/**
 * APK 里除随包字节之外的固定开销余量（dex + resources.arsc + 签名 + 目录项 + 自带字体 + 原生库）。
 * 实测 5,245,013 B（2026-10-21，718,297,161 − 713,052,148）时还没有 Rust 三件套原生库；
 * 2027-01-02 分仓 pocket 完整 x86_64 debug 包实测净开销 51,005,130 B（约 48.6 MiB：
 * 54 MiB `.so` + 21.6 MiB dex + 15 MiB 字体 − 约 40 MiB 随包资产压缩节省）。
 * 按 ABI 数计费：底噪 48 MiB（dex/字体/资源/签名/目录）+ 每 ABI 48 MiB（Rust 三库与平台 .so），
 * 单 ABI 96 MiB / 默认双 ABI 144 MiB / 三 ABI fat 192 MiB；仍能挡住误把 staging 打重一倍之类的回归。
 */
val apkOverheadAllowance = (48L + 48L * abiList.size.coerceAtLeast(1)) * 1024L * 1024L

/** 缺省构建里没有这些产物；显式传了 `-PeratwGameRoot` / `-PeratwErbcDir` 就必须存在（那是用户意图）。 */
fun requireDir(label: String, path: String): File {
    val dir = File(path)
    if (!dir.isDirectory) throw GradleException("$label 不是目录：$dir")
    return dir
}

val skipBundledAssets = providers.gradleProperty("eratwSkipAssets").isPresent

// ===========================================================================
// HIMERA-H2：内置 MOD 默认不随包（2026-12-03 主人令）
//
// 「内置 MOD」是两样东西，一起管：
//   ① 盘上资产 `src/main/assets-samples/mods/rt2/`（7 份 manifest + demo 的 .erbm，8 件）；
//      解包器会把它投到游戏根 `mods/rt2`，冷启即注册；
//   ② Kotlin 载体 `:samples:family` / `:samples:memory` / `:samples:livingworld`，经 `:mod-runtime`
//      生成的 `ModRegistry.carriers` 编译进 dex 并装配。
// 缺省**两样都不进包**：assets-samples 不挂进 assets、`:mod-runtime` 生成空表、样例模块
// 连依赖都不挂。要随包（开发档 / 需要内置 mod 的调试）显式给 `-PmodSamples=1`，
// 此时行为与改造前逐字节一致。
//
// 跑 app 的载体相关单测与 modgen 资产对账也要带 `-PmodSamples=1`：那些用例以内置载体
// 为输入，缺省档的 `ModRegistry.carriers` 是空表（这是「默认不进包」的直接后果，不是缺陷）。
// ===========================================================================
val modSamples: Boolean =
    when (val raw = providers.gradleProperty("modSamples").orNull?.trim()?.lowercase()) {
        null, "", "0", "false", "off", "no" -> false
        "1", "true", "on", "yes" -> true
        else -> throw GradleException("-PmodSamples 只认 1/0（true/false），实际给的是「$raw」")
    }

if (modSamples) {
    // AGP 只认 `src/main/assets`；`assets-samples` 不是默认目录，不加 srcDir 就永远不进包 ——
    // 这是「解耦」在构建面唯一需要的动作。
    android.sourceSets.getByName("main").assets.srcDir("src/main/assets-samples")
}

// SHELL-PROFILE：第三方移植目标的独立身份与版本线。无 `-P` 时三值逐字回落 eraTW 现值
// （包名 com.eratw.port.android / 0.2.47 / 23），保证 eraTW 出包路径零变化。
// 第三方包必须换 applicationId：否则 versionCode 从 1 起算会低于已装的 eraTW 而装不上，
// 且两款游戏共用一条版本线只会互相压号。
val appIdOverride: String = providers.gradleProperty("eratwApplicationId").orNull
    ?.trim()?.takeIf { it.isNotEmpty() } ?: "com.eratw.port.android"
// 版本号缺省留空 ⇒ defaultConfig 里的 eraTW 字面量原样生效；第三方包由账本给值。
// 不把缺省值写进这里，是为了一键出包工具（pack_one）仍能按 `versionCode = 23` 字面量抬号。
val versionNameOverride: String = providers.gradleProperty("eratwVersionName").orNull
    ?.trim().orEmpty()
// 缺省（未传 -PeratwVersionCode，或传空白）⇒ 0：defaultConfig 里的 eraTW 字面量 versionCode
// （:516 当前 34）原样生效，保证 eraTW 主出包零变化（:142-143 的设计）。显式传值但非法
// （非整数 / 0 / 负数）⇒ 配置期直接失败，不许静默回落字面量 34 导致第三方壳误出同号包（F-N）。
val versionCodeOverride: Int = run {
    val raw = providers.gradleProperty("eratwVersionCode").orNull?.trim()
    when {
        raw == null || raw.isEmpty() -> 0
        else -> raw.toIntOrNull()?.takeIf { it > 0 } ?: throw org.gradle.api.GradleException(
            "-PeratwVersionCode 必须是正整数（读到 \"$raw\"）。该属性由第三方壳 profile / 出包账本提供" +
                "（devtools/shell_profile.py 以 -PeratwVersionCode=<整数> 传入）；缺省不传时回落 " +
                "app/build.gradle.kts defaultConfig 的 versionCode 字面量（当前 34）。请修正为正整数后重试，" +
                "不要传非数字、0 或负数。",
        )
    }
}
// 程序条目（program.erbc / program.parts / program.meta）是否允许 DEFLATE。缺省 false = STORED。
val erbcCompressed = providers.gradleProperty("eratwErbcCompress").isPresent
// 正式包用：随包五类条目缺任一项就 fail，免得静默出一个「装上也玩不了」的包。
val requireComplete = providers.gradleProperty("eratwRequireComplete").isPresent
// BADAPPLE 字符画帧（`bad/`，6573 个 txt、44.6 MB）只有 TITLE.ERB 的 @BADAPPLE 演示会读，
// 而演示在本移植缺省关闭（`#DIM CONST TITLE_DEMO_ENABLED = 0`）⇒ 打开这个开关可以把它
// 从随包目录里剔掉：APK 少 44.6 MB，云测上传与首启解包都更快。想恢复演示时去掉开关即可
// （GameAssetInstaller 对缺失的 `bad/` 目录是容忍的：assets.listDir 返回空表即跳过）。
val skipBadFrames = providers.gradleProperty("eratwSkipBadFrames").isPresent

// WGPU-RENDER 总开关（CONTRACT-CONVERGE-S4 §2 P4-6：**缺省开**；契约 §12.1 裁定 2：玩家可见
// 后端开关 = 否）。这是**构建期 opt-out**，不进设置页、不进 Intent：缺省把控制台呈现权交给
// :render-wgpu 的 WgpuConsoleMount（surface 下沉出图，Canvas 停止落笔）；`-PeratwWgpuRender=0`
// （或 false/off/no）才回 Canvas ⇒ 运行期零 surface、零泵线程，行为与翻转前基线逐字节相同。
// 回退包 = 同源构建带该 opt-out，见 CONTRACT-CONVERGE-S4 §4.4 L4。
// 后续 Vulkan→GLES 能力阶梯在 Rust 侧自动选后端，不在这一层加玩家开关。
val wgpuRenderOptOut = providers.gradleProperty("eratwWgpuRender").orNull
    ?.trim()?.lowercase() in setOf("0", "false", "off", "no")
val wgpuRenderEnabled = !wgpuRenderOptOut

// 主链内核构建期开关：缺省 Rust；`-PeratwUseRustKernel=0`（或 false/off/no）改走 Kotlin 主链。
// 运行期仍可用系统属性 `rusera.kernel.boot=0/1` 覆盖这一缺省。
val useRustKernel = providers.gradleProperty("eratwUseRustKernel").orNull
    ?.trim()?.lowercase() !in setOf("0", "false", "off", "no")

// NativePlugin 装配层：逗号分隔的插件 id。
// **缺省 = 账本派生**（`specs/native-plugins.enabled.txt`，由 devtools/gen_native_plugins.py
// 从 native-plugins.input.yaml 的 `enabled` 生成）。Gradle 配置期读不到 core-vm 的 Kotlin
// 常量，但能读这份行式投影 —— 于是 app / erbcc / 出包脚本三处读的是同一账本，
// 不存在「账本加插件、app 忘同步」这类静默失效（PLUGIN-ENABLE-1）。
// 显式 -PeratwNativePlugins=none = 不注册任何适配器（CALLSHARP 未注册名走官方缺插件形态）。
// 禁载与装配已解耦：插件的禁载由账本 enabled=false 派生，本侧不掺和。
val engineHome: File = File(rootProject.projectDir, "Kotera")
val enabledIdsFile = listOf(
    File(engineHome, "specs/native-plugins.enabled.txt"),
    rootProject.file("specs/native-plugins.enabled.txt"),
).firstOrNull { it.isFile } ?: rootProject.file("specs/native-plugins.enabled.txt")
require(enabledIdsFile.isFile) {
    "缺少 $enabledIdsFile（NativePlugin 账本投影）：先跑 python devtools/gen_native_plugins.py"
}
val ledgerEnabledIds = enabledIdsFile.readLines()
    .map { it.trim() }
    .filter { it.isNotEmpty() && !it.startsWith("#") }
    .joinToString(",")
val nativePluginsRaw = providers.gradleProperty("eratwNativePlugins").orElse(ledgerEnabledIds).get().trim()

// python 解析链：-PeratwPython → ERATW_PYTHON → PATH 上的 python/python3。
// 配置期一次解析；ABI 兼容表任务、rustccCompileErbc、stageGameAssets 内的 Rust manifest 闸共用。
fun resolveEratwPython(): String? {
    val override = providers.gradleProperty("eratwPython").orNull
        ?: providers.environmentVariable("ERATW_PYTHON").orNull
    if (!override.isNullOrBlank()) return override.trim()
    val isWindows = providers.systemProperty("os.name").getOrElse("").lowercase().contains("win")
    val names = if (isWindows) listOf("python.exe", "python3.exe") else listOf("python3", "python")
    val pathVar = providers.environmentVariable("PATH").getOrElse("")
    for (dir in pathVar.split(File.pathSeparatorChar)) {
        if (dir.isBlank()) continue
        for (name in names) {
            val candidate = File(dir, name)
            if (candidate.isFile && candidate.canExecute()) return candidate.absolutePath
        }
    }
    return null
}

val eratwPython = resolveEratwPython()
val eratwPythonMissingHint =
    "找不到 python（试过 -PeratwPython、ERATW_PYTHON、PATH 上的 python/python3）。" +
        "本仓 devtools 出包链（rustcc_entry / rust_manifest_freshness / gen_abi_compat）依赖 python，" +
        "钉死版本请用 -PeratwPython=<python 可执行文件绝对路径>。"

val gameRootProp = providers.gradleProperty("eratwGameRoot").orNull
val gameRootEnv = providers.environmentVariable("ERATW_GAMEDIR").orNull
val erbcDirProp = providers.gradleProperty("eratwErbcDir").orNull
val erbcDirEnv = providers.environmentVariable("ERATW_ERBC_DIR").orNull

val bundledGameRoot: File? = when {
    skipBundledAssets -> null
    gameRootProp != null -> requireDir("eratwGameRoot", gameRootProp)
    gameRootEnv != null && File(gameRootEnv).isDirectory -> File(gameRootEnv)
    else -> null
}
val bundledErbcDir: File? = when {
    skipBundledAssets -> null
    erbcDirProp != null -> requireDir("eratwErbcDir", erbcDirProp)
    erbcDirEnv != null && File(erbcDirEnv).isDirectory -> File(erbcDirEnv)
    // 兜底找 erbcc 的输出：PK-1 起规范生产者是 `devtools/rustcc_entry.py`（默认 Rust 链，
    // 其 --out 缺省 = tools/erbcc/build/erbc-out，产物在其下 erbc.v1/）；旧 Gradle 链
    // `:tools:erbcc:compileCorpus`（入口 --legacy-kotlin）同样落 tools/erbcc/build/erbc-out/erbc.v1。
    // erbcc 自己的 `--out` 帮助文案写的是 `tools/erbcc/erbc-out/`（Main.kt:60）—— 两处都试，
    // 免得「明明编了却没随包」这种问题要靠人肉猜路径。
    else -> listOf(
        // 分仓出包工具的规范落点：<repo>/erbc-out/erbc.v1（devtools/pack_pocket.py --build-erbc 写这里）
        File(rootProject.projectDir, "erbc-out/erbc.v1"),
        File(projectDir, "../erbc-out/erbc.v1"),
        File(engineHome, "tools/erbcc/build/erbc-out/erbc.v1"),
        File(engineHome, "tools/erbcc/erbc-out/erbc.v1"),
        File(projectDir, "../tools/erbcc/build/erbc-out/erbc.v1"),
        File(projectDir, "../tools/erbcc/erbc-out/erbc.v1"),
    ).firstOrNull { it.isDirectory }
}
/**
 * 全量 KTX2 侧车目录（`ktx2_pack --out` 输出，内含 `resources/...` 镜像的 `.ktx2`）。
 *
 * 解析顺序：`-PeratwKtx2Dir` > `ERATW_KTX2_DIR` > 缺省 `build/ktx2-out`（存在才用）。
 * 给了 ⇒ staging 根 junction `ktx2/`（APK 条目 `assets/ktx2/...`），运行时图片全走 KTX2。
 * 都没有 ⇒ 不随包（正式包 `-PeratwRequireComplete` 会判缺 ktx2/）。
 */
val bundledKtx2Dir: File? = when {
    skipBundledAssets -> null
    providers.gradleProperty("eratwKtx2Dir").orNull?.trim()?.isNotEmpty() == true ->
        requireDir("eratwKtx2Dir", providers.gradleProperty("eratwKtx2Dir").get().trim())
    providers.environmentVariable("ERATW_KTX2_DIR").orNull?.trim()?.isNotEmpty() == true &&
        File(providers.environmentVariable("ERATW_KTX2_DIR").get().trim()).isDirectory ->
        File(providers.environmentVariable("ERATW_KTX2_DIR").get().trim())
    else -> rootProject.layout.buildDirectory.dir("ktx2-out").get().asFile.takeIf { it.isDirectory }
}

val erbcChunkMiB = providers.gradleProperty("eratwErbcChunkMb").orNull?.trim()?.toIntOrNull() ?: 0

/**
 * 出包期预置的 qol_data.db（`-PeratwSeedQolDb=<绝对路径>`，见文件头的「跳过首次建图」段）。
 *
 * 给了就必须是已存在的非空文件：空文件 / 路径写错会让 staging 静默「预置了空库」，
 * 首启照样建图却报告里留一条成功痕迹 —— 所以在配置期就挡（执行期任务里再挡一次）。
 * 生成器：`devtools/gen_qol_seeddb.py`。
 */
val bundledSeedQolDb: File? = providers.gradleProperty("eratwSeedQolDb").orNull
    ?.trim()
    ?.takeIf { it.isNotEmpty() }
    ?.let { raw ->
        val f = File(raw).absoluteFile
        if (!f.isFile || f.length() == 0L) {
            throw GradleException(
                "-PeratwSeedQolDb 指向的文件不存在或为空：$f；先跑 devtools/gen_qol_seeddb.py 生成预置库",
            )
        }
        SeedQolDbSqliteHeader.validate(f)?.let { reason ->
            throw GradleException(
                "-PeratwSeedQolDb 指向的文件不是 SQLite 库：$f（$reason）；"
                    + "先跑 devtools/gen_qol_seeddb.py 生成预置库",
            )
        }
        f
    }

/**
 * erbc 目录是不是**兜底找到的** erbcc 输出（既没给 `-PeratwErbcDir` 也没给有效的 `ERATW_ERBC_DIR`）。
 *
 * 兜底目录里的产物是「上一次谁编的」—— staged 任务的输入只是目录内容，**不会触发编译**，
 * 所以陈旧 `.erbc` 会被静默随包（`program.meta` 里的 `program-sha256` 只能证明 erbc/meta
 * 互相配对，证明不了它出自当前源码）。兜底档因此：正式包（`-PeratwRequireComplete`）直接
 * 拒绝，调试包留警告；显式 pin 的目录保持手动（跨 lane 复用同一份产物是刻意行为），
 * 三个档的来源与产物指纹都写进 `package.report`。
 */
val erbcDirIsFallback = bundledErbcDir != null && erbcDirProp == null &&
    (erbcDirEnv == null || !File(erbcDirEnv).isDirectory)

/**
 * 陈旧产物放行开关（**只给 fixture / 体积测算用**）：跳过下面对 manifest 的 version / 源 sha 对账。
 *
 * `tools/apkpack/make_fixture.py` 造的伪产物没有真 manifest（只有 `file ERB/... 12` 这种假行），
 * 而那个生成器不在本波可改面里；不开口子就会把文档里的 fixture 出包流程打断。
 * 与 `-PeratwRequireComplete` 互斥：正式包不许既要求完整、又放行无法证明新鲜的产物。
 */
val allowStaleErbc = providers.gradleProperty("eratwAllowStaleErbc").isPresent

val bundlingEnabled = !skipBundledAssets && (bundledGameRoot != null || bundledErbcDir != null)

// 随包目录/配置/后缀表的判据与实现搬到 buildSrc（BundledAssets）：bundledSuffixes 显式传参
// （gameRoot/dataDirs/configFiles），不再闭包读脚本全局。stagedSuffixes 仍留在脚本侧 ——
// androidResources 的 noCompress 在配置期就要它，任务类也在接线时复用同一份。
val stagedSuffixes: Set<String> =
    if (bundlingEnabled) bundledSuffixes(bundledGameRoot, stagedDataDirs(!skipBadFrames), stagedConfigFiles)
    else emptySet()

// 给了预置库却不随包（-PeratwSkipAssets / 既没游戏根也没 erbc）：说明它的开关意图落空了，
// 不静默（不失败：日常小包形态本来就允许只随 erbc 或什么都不随）。
if (!bundlingEnabled && bundledSeedQolDb != null) {
    logger.warn(
        "eratw: -PeratwSeedQolDb 已给但本次不随包（-PeratwSkipAssets 或没给游戏根/产物）" +
            "⇒ 预置 qol_data.db 不会进 APK",
    )
}

// ===========================================================================
// 上报链 / 自动更新三条通道：缺参数要大声，包内要留不含机密的读数（OBS2-L4 packguard）
// ===========================================================================
// ==== BEGIN channel-guard（ReportChannelBuildStampTest 按这对标记切片，改名要同步） ====
//
// 病（组长 2026-11-05 取证，L3 判读）：本地报告池里 17 份 `-dirty` 内测直发包在端点侧**一个都不在**
// —— 这些包的整条上报链当年就没接上。洞在本文件原来的写法：三个 `-Peratw*` 参数读成空串回退，
// 配置期零警告零失败 ⇒ 手敲 `:app:assembleRelease`（AGENTS 第 8 节点名禁止，但没有任何东西挡它）
// 照样编译全绿、包照出，只是玩家崩了没人收得到。
// `devtools/pack_release.py` 的 resValues/arsc 回读体检只护住**走脚本**的那条路，不走脚本没人管。
//
// 本闸只做两件事，两条都不许改成硬失败（`--offline` 与刻意内测是 AGENTS 第 8 节点的合法用法）：
//  1. 请求了 release 侧任务而通道是关的 ⇒ 配置期打一条 `logger.warn`（比 lifecycle 更响，
//     `--quiet` 之外任何日志级别都在屏上；要静音它只能不出 release 包）。
//  2. 无论开关，都往包里烙一条**不含机密**的通道读数 `reportChannelStamp`：
//     `v1;endpoint=<host|off>;token=<on|off>;mirrors=<host[+host]|off>`，
//     同时落 resValue 与 BuildConfig ⇒ 任意现成 APK 事后能被 `aapt2 dump resources`
//     或既有判读判出「当年带没带参数」（含只到 host 级的端点，认得出报的是哪个域）。
//
// 令牌的纪律：值只进既有的 `eratw_report_token` 那一条 resValue（运行期上传要用），
// 绝不进警告文案、绝不进读数、绝不写日志；本闸不读也不写 `local.report.properties`，
// 判定只看这三个键在不在（空 = 关），与凭据从哪来无关。

/** 读数里「这条通道没接」的取值；与 host 级读数同形（小写字母），所以整条 stamp 不需要转义。 */
val channelOff = "off"

/**
 * host 级读数的合法形状：DNS 名的字符集、总长 1..253（DNS 单名上限），且首字符必须是
 * 字母/数字（RFC 1123 单名约束）——首字符放宽到 `.`/`-` 的旧形状与 ReportChannelBuildStampTest
 * 的复算正则不同形，畸形参数（如以点开头）会原样进读数而复算侧判 invalid，两臂对账假红。
 * 两边必须逐字同形，改动要同步测试侧的 HOST_SHAPE。
 */
val channelHostPattern = Regex("^[a-z0-9][a-z0-9.-]{0,252}$")

/** 三条通道的原始读数（空串 = 整条关）。令牌单列，只以「有/无」形态往下走。 */
val reportEndpointRaw: String = providers.gradleProperty("eratwReportEndpoint").orNull ?: ""
val reportTokenRaw: String = providers.gradleProperty("eratwReportToken").orNull ?: ""

// 壳层品牌（SHELL-PROFILE）：pack_release.py --shell-profile 把这五项烙进 resources.arsc。
// 缺省值与「没有本机制时的字面量」逐字一致：app 名 eraTW、加载页空覆盖（走原三语表）、
// 教程 full（eraTW 原七页）。无配置路径因此与改动前逐字相同（I7 零干扰）。
val shellGameName = providers.gradleProperty("eratwShellGameName").orNull?.takeIf { it.isNotBlank() } ?: "eraTW"
val shellAppLabel = providers.gradleProperty("eratwAppLabel").orNull?.takeIf { it.isNotBlank() } ?: "eraTW"
val shellLoadingHeadline = providers.gradleProperty("eratwLoadingHeadline").orNull ?: ""
val shellLoadingDetail = providers.gradleProperty("eratwLoadingDetail").orNull ?: ""
val shellTutorialMode = providers.gradleProperty("eratwTutorialMode").orNull
    ?.takeIf { it in setOf("full", "basic") } ?: "full"
val updateMirrorsRaw: String = providers.gradleProperty("eratwUpdateMirrors").orNull
    ?: providers.environmentVariable("ERATW_UPDATE_MIRRORS").orNull
    ?: ""

/**
 * URL → host 级读数：协议、路径、查询、端口与任何内嵌的账号口令（`@` 之前的整段丢掉）
 * 一概不进产物。结果只允许 [a-z0-9.-] 且长度 1..253，否则给 `invalid` ——
 * 宁可读成一个没有信息量的标记，也不把没剥干净的东西写进 APK 与日志。
 */
fun channelHost(raw: String): String {
    val url = raw.trim()
    if (url.isEmpty()) return channelOff
    val authority = url.substringAfter("://", url)
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
    val host = authority.substringAfterLast('@', authority).substringBefore(':').lowercase()
    return if (channelHostPattern.matches(host)) host else "invalid"
}

/**
 * 镜像表（`|` 分隔，与 `UpdateManager.MIRROR_SEPARATOR` 同形）→ host 级读数。
 * 有界性：最多显示 4 个 host（内置源实际 2-3 个），超出只补 `+n<总数>`；
 * 于是整段上限 = 4×253 + 3 个分隔符 + 3 个字符的计数 ≈ 1.1 KiB 的**常量**，
 * 不是会随输入变大的表（契约 §0.10：容量写死 + 算术理由）。
 */
fun channelMirrorHosts(raw: String): String {
    val hosts = raw.split('|')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { channelHost(it) }
        .distinct()
    return when {
        hosts.isEmpty() -> channelOff
        hosts.size <= 4 -> hosts.joinToString("+")
        else -> hosts.take(4).joinToString("+") + "+n" + hosts.size
    }
}

/**
 * 写进包的那条读数（不含机密）。三个分量各自成形状，拼出来的字符集只有
 * 字母/数字/`.`/`-`/`;`/`=`/`+` ⇒ 既不用 XML 转义，也不可能带出引号、反斜杠或令牌。
 */
val reportChannelStamp = "v1;endpoint=" + channelHost(reportEndpointRaw) +
    ";token=" + (if (reportTokenRaw.isBlank()) channelOff else "on") +
    ";mirrors=" + channelMirrorHosts(updateMirrorsRaw)

/**
 * 「这次构建会不会产出 release 包」的保守判定：只认得出 release 字样与会连带跑 release 的
 * 聚合任务；认不出的一律不出警告（宁少喊一次，也不要在日常 debug 构建里把这条刷成背景噪音
 * —— 天天见的警告等于没有警告）。
 * 认识的写法：`:app:assembleRelease`、`assembleRelease`、`bundleRelease`、`packageRelease*`、
 * `installRelease`、`compileReleaseKotlin`，以及 `assemble` / `build` / `buildDependents` /
 * `buildNeeded` / 不带任务名（gradle 缺省跑 `assemble`，它含 release）。
 * 不认识：gradle 的驼峰缩写（`aRel` 之类）—— 那种调用拿不到警告，但读数照常烙进包，
 * 事后仍判得出（见回执的 TODO(verify)：精确判定要等 taskGraph，而它与配置缓存互斥）。
 */
val releaseBuildRequested: Boolean = gradle.startParameter.taskNames.let { names ->
    names.isEmpty() || names.any { task ->
        val name = task.substringAfterLast(':')
        name.contains("release", ignoreCase = true) ||
            name in setOf("assemble", "build", "buildDependents", "buildNeeded")
    }
}

if (releaseBuildRequested) {
    val closedChannels = listOfNotNull(
        if (reportEndpointRaw.isBlank()) "-eratwReportEndpoint（报错上报端点：没它 = 一份报告都发不出去）" else null,
        if (reportTokenRaw.isBlank()) "-eratwReportToken（上报令牌：没它与没端点同罪，端点会 401 全丢）" else null,
        if (updateMirrorsRaw.isBlank()) "-eratwUpdateMirrors（或环境变量 ERATW_UPDATE_MIRRORS：没它 = 自动更新整条通道关，一次网络请求都不发）" else null,
    )
    if (closedChannels.isNotEmpty()) {
        logger.warn(
            buildString {
                // 英文标记行先行：Windows 控制台（GBK）会把中文刷成乱码，这一行保证「屏上至少看得懂
                // 出事了」，与上面 -PeratwSkipAssets 那条同类警告的乱码教训同源。
                append("\n[eratw-channel] WARNING: report/update channels are OFF in this RELEASE build.\n")
                append("eratw-channel: 这次 release 构建没带这些参数：\n")
                closedChannels.forEach { append("  ").append(it).append('\n') }
                append("  后果：包照出、编译全绿，但玩家崩溃端点收不到任何东西、装上也不会自动更新；\n")
                append("        这类包只能自己内测，**不许发给玩家**（2026-11-05 的 17 份 -dirty 包就是这么漏的）。\n")
                append("  打开：-PeratwReportEndpoint=https://<worker 域名> -PeratwReportToken=<与 wrangler secret 同值>\n")
                append("        -PeratwUpdateMirrors=https://<镜像根>/eratw/（多条用 | 分隔；cmd 下走环境变量，| 是管道符）\n")
                append("        正式包请走唯一入口：python devtools/pack_release.py（它会回读 APK 逐项体检）。\n")
                append("  刻意不上报（--offline / 内测包）是合法用法：本条只是留痕，不会让构建失败。\n")
                append("  写进包的事后读数（不含令牌）：resValue eratw_report_channel_stamp = ").append(reportChannelStamp).append('\n')
            },
        )
    }
}
// ==== END channel-guard ====

// W3（CONTRACT-KMP-IOS-2 §3.3 K-1）版本面升级：minSdk 24（契约 §1.3 裁定，放弃 21，解除
// CMP 1.13.0 的下限约束）、compileSdk 37.1（CMP 1.13.0 必需的 minor API level）、
// AGP 9.5.3 + Gradle 9.6.0 + build-tools 36.0.0。targetSdk 按最小改动保留 36（契约未要求抬；
// 若 AGP 9.5.3 强制 targetSdk ≥ compileSdk 再抬到 37.1 并在回执记录「AGP 强制」+ 报错原文）。
//
// minSdk 24 后 core library desugaring 仍兜住 java.nio.file / java.time（java.time 原生要 API 26）。
// targetSdk 36 的两条行为变更对本外壳都是空：edge-to-edge 取消 opt-out（我们本来就是
// `setDecorFitsSystemWindows(false)` + 沉浸式，见 MainActivity.applyImmersiveMode），
// 以及 ≥600dp 屏忽略 `screenOrientation`（手机 411dp 不受影响；平板会自由旋转，
// 版面按屏宽反推列数因此不会崩，只是不再是横屏 199 列）。
android {
    namespace = "com.eratw.port.android"
    // W3（CONTRACT-KMP-IOS-2 §3.3 K-1）：compileSdk 37.1 带 minor API level，走 AGP 9 展开 DSL；
    // 主版本/minor 从 catalog 字符串解析，不散落字面量。minSdk/targetSdk 仍走 catalog 的 Int 域。
    val compileSdkVersion = libs.versions.compileSdk.get()
    compileSdk {
        version = release(compileSdkVersion.substringBefore('.').toInt()) {
            minorApiLevel = compileSdkVersion.substringAfter('.').toInt()
        }
    }


    defaultConfig {
        // SHELL-PROFILE：第三方移植目标各自成独立应用（见文件头的 appIdOverride 说明）。
        applicationId = appIdOverride
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        // 0.2.0：从「能跑」到「能装给人玩」的第一版 —— 带设置页导入已有存档。
        // 0.2.1：只收修复，不带新玩法 —— REF 形参同一函数递归丢目标、死循环闸改墙钟为主、
        //        内建变量形参绑定补齐（补丁设置页不再整页「未启动」）、WAIT 系页面「继续」脚钮、
        //        画布右栏预留修选项排版、「适应屏幕」字号换代防抖、选项按钮大小四档。
        // 0.2.2：只收修复 —— 0.2.1 真机启动即崩：扁平通道关（Android 生产）时数据节按语句
        //        实例查，而波次 C 之后没人实现这条路（UnsupportedOperationException）；
        //        补「实例 → 语句池下标」反查表。
        // 0.2.3：只收修复 —— 旧版本存档里已删除的变量只走标签不建数组（读档不再被 256 MiB
        //        分配预算误判成坏档）。
        // 出包带 signingConfigs.releaseLocal 的 -PeratwRelease* 四项 = 发布章（见其 KDoc：
        // 不带那四项会静默签成 debug keystore）。换章后老内测包不能覆盖升级（要先卸载、
        // 存档随之丢失），所以签名与版本号一起在放包前定死。
        // 0.2.31：收编 TRYC 动态名空名守卫（「高级列表功能」真机致命报错根修）与生产闸
        //        10 亿步确定性闸；随包语料首收群友口上（蕾米莉亚色情特化v1.3，K16 编号5
        //        变体，纯新增不改基线文件）。
        // 0.2.32：修「上次异常退出」每次冷启都弹 —— 后台被系统回收（vivo 真机退出记录全是
        //        从后台发出的 FORCE STOP）单列一态 `background`，不再当异常退出落报告/弹卡；
        //        真死在屏前（状态仍是 `running`）照旧补报。
        // 0.2.33：稳定化验证包 —— 收编 XML_GET 空输入解析（35d5bb6d）与 RAND 参数为 0
        //        守卫（e36e0de0），消掉 0.2.32 上报里 12 条 CodeEE 启动失败；设置页新增
        //        「运行诊断」卡，玩家可导出最近 64 行内存轨迹 + 死因判读（静默退出那一桶
        //        从此有读数）。
        // 0.2.35：R7 补丁/mod 底座（补丁格式/base 身份绑定、ModStore、Symbols 下沉、
        //        LineTable/ConstantPool 组合形态）+ 稳定性总波 L1–L18 + 应用内自动更新
        //        通道（内置镜像源）+ OBS 观察性波（三路心跳/翻页分位/输入序号）；
        //        随包语料继续收群友口上（蕾米莉亚色情特化v1.3，K16 编号5 变体）。
        // 0.2.36：稳定性/性能收口包 —— 图形池与精灵池的像素预算（Java 堆侧主动回收，
        //        解 0.2.35 真机堆贴顶 OOM）+ 地图右侧残缺（列数 110→136）与重印抖动；
        //        挖虫波 W10/W12 与 R7-D 收官（补丁 privateDims 载体、PRINTDATA 执行面、
        //        编译器三 TODO）+ Rust 侧 erbcc 并入（RUST1 全波，与 Kotlin 腿逐字节对拍）；
        //        报告取证增强（OOM 内存分项/图像簿记/约会读数/失败屏按族讲）。
        // 0.2.37 (12)：止血包 —— 语句级脚本错误不再升成「启动失败」（可恢复终局）+
        //        指令收尾的按键等待收窄到「清掃被拒」+ 自产 HTML 串往返不再自产脏串
        //        （`HTML_GETPRINTEDSTR` 交回前剥掉行级 p/nobr 外壳）+ 报错节流与堆账面。
        // 0.2.38 (13)：随包语料换 eraTW4.981-261017 根 + 群友整合口上三件套收编
        //        （摩卡橙 ver0.05 已在根内保留根版；蕾米莉亚色情特化v1.3 K16_5 变体、
        //        风神少女v0.01 K29_1 本次新入）。
        // 0.2.40 (16)：erbcc 双修后语料重编（#DIM CONST 接按位 & | ^ ~、POWER 浮点
        //        实参返回浮点）+ CLICKQ 复核加固等 11-04 收编 + 收编对面线的内存档位
        //        放开档（API≥26 且堆≥512MiB 抬内存闸，OOM 簇）与更新弹窗两修；线上
        //        code 15 已被 0.2.39+15 占用，本版从 14 直接跳 16 防单调闸回退。随包
        //        语料继续含群友口上整合三件套（摩卡橙 / 蕾米莉亚色情特化 / 风神少女）。
        //        11-04 末次重出前再收编：每日起床 Palam/Status/USERCOM/LOOK 折叠开关
        //        跨 BEGIN TRAIN 保留、方向锁解锁改回 sensorLandscape、出包数据源同源闸。
        //        语料按当前 erbcc 以 compat 档重编（4,324 文件 / 13 条已登记降级）。
        //        同日重出（仍是 0.2.40 / 16，对外只算一个版本）：竖屏模式收口 —— 首版把
        //        方向缺省写成「跟随机转」（FULL_SENSOR）又删了 manifest 的
        //        sensorLandscape，手机竖着拿启动会直接进竖屏三区壳（玩家实测即报 bug，
        //        镜像已撤回重出）。方向只剩横/竖两态：缺省锁横屏（与原版一致），竖屏
        //        改为设置页「操作与显示」里的显式开关（缺省关）；方向锁按钮解锁按本局
        //        方向回位（竖屏局回 SENSOR_PORTRAIT）；改开关后返回会问「现在重开」。
        // 0.2.43 / 19（2026-11-07）：收 rt2 契约层（EntityContracts/SymbolCatalog/SidecarSaveBundle/
        //        ModuleDescriptor 等）+ 立绘脸黑修复（blendPixel 直通域 + 非预乘解码）+ 存档求援
        //        回收量口径 + CBG 绘序/图层精确几何/尺寸源 miss 单出口 + OOM 账本载荷记账等合流面。
        // 0.2.44 / 20（2026-11-10）：收 RT2 §20 通用能力核心（Hook Pipeline / GameClock 调度 /
        //        多目标 Interaction / Mod 链装配 RT2MANIFEST/2 / 实体内建 23 条 / 跨设备身份重映射
        //        原型）+ 错误报告 ERB 帧栈与行号双标 + 首启教程新文风长文案 + MAPID/CHKDATENOW
        //        内联默认开 + ART MappedByteBuffer 兼容 + CALLSHARP 通用处置。
        // 0.2.45 / 21（2026-11-11）：一键出包工具按发版要求自动抬号。
        // 0.2.46 / 22（2026-11-15）：一键出包工具按发版要求自动抬号。
        // 0.2.47 / 23（2026-11-15）：一键出包工具按发版要求自动抬号。
        // 0.2.48 / 24（2026-11-19）：一键出包工具按发版要求自动抬号。
        // 0.2.481 / 25（2026-11-20）：一键出包工具按发版要求自动抬号。
        // 0.2.484 / 28（2026-11-26）：一键出包工具按发版要求自动抬号。
        // 0.2.486 / 30（2026-11-27）：一键出包工具按发版要求自动抬号。
        // 0.2.487 / 31（2026-12-02）：一键出包工具按发版要求自动抬号。
        // 0.2.488 / 32（2026-12-03）：一键出包工具按发版要求自动抬号。
        // 0.2.489 / 33（2026-12-03）：一键出包工具按发版要求自动抬号。
        // 0.2.490 / 34（2026-12-07）：一键出包工具按发版要求自动抬号。
        // 0.2.491 / 35（2026-12-11）：代码缓存回收策略四件套 + 回合取指画像（turn.end.prof）。
        // 0.2.492 / 36（2026-12-11）：运行期语句物化默认关逐条 interning（单条 536→222us）。
        // 0.2.493 / 37（2026-12-11）：物化单价再削 —— 枚举名解析表 + 惰性档短串备忘
        // （探针顺序段 212→3.8us/条），回合触及块数读数 tch 随 turn.end.prof 上报。
        // 0.2.494 / 38（2026-12-15）：wgpu 渲染缺省开启（构建期 opt-out 保留 -PeratwWgpuRender=0），
        // 玩家用 surface 下沉出图，Canvas 退为自动降级兜底（WgpuRenderWatchdog）。
        versionCode = 38
        versionName = "0.2.494"
        // SHELL-PROFILE：第三方包用版本账本的值覆盖上面的 eraTW 号段（缺省 -P 时空 ⇒ 不覆盖）。
        // 覆盖写在字面量之后，pack_one 仍按第一处 `versionCode = <n>` 抬 eraTW 的号，互不干扰。
        if (versionCodeOverride > 0) versionCode = versionCodeOverride
        if (versionNameOverride.isNotEmpty()) versionName = versionNameOverride

        // 方案③ 报错上报端点（Cloudflare Worker + KV，tools/report-endpoint/）：缺省空 =
        // 上报通道整体关闭（零网络行为）；要启用在出包时带这两个 -P 参数：
        //   -PeratwReportEndpoint=https://<worker 域名> -PeratwReportToken=<wrangler secret 同值>
        // 「缺参数就静默关闭」这件事由文件头的 channel-guard 兜：release 构建缺它会打一条大声警告，
        // 并且无论开不开，包内都留一条不含机密的读数 eratw_report_channel_stamp（见 reportChannelStamp）。
        // 壳层品牌资源（SHELL-PROFILE）：app label 与运行期取品牌值的唯一构建期落点。
        // strings.xml 不再定义 app_name，避免 duplicate resource；Manifest 仍引 @string/app_name。
        resValue("string", "app_name", shellAppLabel)
        resValue("string", "shell_game_name", shellGameName)
        resValue("string", "shell_loading_headline", shellLoadingHeadline)
        resValue("string", "shell_loading_detail", shellLoadingDetail)
        resValue("string", "shell_tutorial_mode", shellTutorialMode)

        resValue("string", "eratw_report_endpoint", reportEndpointRaw)
        resValue("string", "eratw_report_token", reportTokenRaw)

        // 国内镜像仓自动更新：镜像基址表（`|` 分隔，见 UpdateManager.MIRROR_SEPARATOR）。
        // 缺省空 = **整条通道关**：一次网络请求都不发，与上报端点同一套「不带参数就静默关闭」
        // 的口径 —— 也正因为会静默关闭，devtools/pack_release.py 把它当成必须体检的一项，
        // channel-guard 把它一起纳进警告与读数（三个参数一个闸，别只结两个）。
        //   -PeratwUpdateMirrors=https://oss.example/eratw/|https://mirror2.example/eratw/
        // 也可以走环境变量 ERATW_UPDATE_MIRRORS（同值）。出包脚本**走的是环境变量这一条**：
        // Windows 下 gradlew 必须经 `cmd /c` 拉起，而 `|` 在 cmd 里是管道符 —— 同一个 -P 参数
        // 在 PowerShell/Git-Bash 下好好的，到 cmd 就被拆成「管道给 https:」，实测退出码 255。
        // 地址必须 https（明文由 core 的 UpdatePolicy.normalizeMirror 拒掉）。
        resValue("string", "eratw_update_mirrors", updateMirrorsRaw)

        // 事后判读用的通道读数（**不含任何机密**：只有有/无与 host 级域名）。
        // 为什么 resValue 与 BuildConfig 各落一份：resValue 进 resources.arsc，能被
        // `aapt2 dump resources` 与 pack_release.py 那套回读判据拿到（判现成的包）；
        // BuildConfig 进 dex 与错误报告侧的取证面，且是纯 JVM 单测唯一能直接读到的落点
        // （ReportChannelBuildStampTest 钉的就是它）。两边必须逐字相同，测试会互相对账。
        resValue("string", "eratw_report_channel_stamp", reportChannelStamp)
        buildConfigField("String", "eratwReportChannelStamp", "\"$reportChannelStamp\"")

        // 构建标识（2026-10-28）：同一个 0.2.0 (2) 一小时内出过三个互不相同的包，
        // 报错报告只带 versionName 根本分不清崩的是哪个 APK。出包工具（devtools/
        // pack_release.py）把 git sha 以 -PeratwBuildStamp=<sha> 传进来，编译期烙进
        // BuildConfig，由 ErrorReportCollector 写进每份报告的「构建与产物标识」节。
        // 这里是**刻意的常量注入**，构建脚本绝不去调 git：配置期跑 git 会污染
        // configuration cache 的输入、离线/CI 直接挂掉。不带参数 = "unknown"，
        // 报告照写（写 unknown 也比没这行强）。
        val buildStamp = (providers.gradleProperty("eratwBuildStamp").orNull ?: "unknown")
            .replace("\\", "\\\\").replace("\"", "\\\"")
        buildConfigField("String", "eratwBuildStamp", "\"$buildStamp\"")

        // NativePlugin 启用集合：宿主装配与设置页动态卡片共用这一个构建期读数。
        // 不写进 resValue —— 它不是玩家配置，只有 dex 内的唯一真相；格式由
        // NativePluginAssembly.parseEnabledIds 统一解析（none/off/0/false = 空表）。
        val nativePluginsLiteral = nativePluginsRaw.replace("\\", "\\\\").replace("\"", "\\\"")
        buildConfigField("String", "eratwNativePlugins", "\"$nativePluginsLiteral\"")

        // WGPU-RENDER 总开关（见脚本前部 wgpuRenderEnabled 的口径）：构建期常量，
        // 运行时只读一次 —— 关态连 WgpuConsoleMount 都不构造。
        buildConfigField("boolean", "eratwWgpuRender", wgpuRenderEnabled.toString())

        // 主链内核读数（见脚本前部 useRustKernel）：KernelBoot 读 BuildConfig 决定缺省主链，
        // resValue 供出包体检回读。
        buildConfigField("boolean", "eratwUseRustKernel", useRustKernel.toString())
        resValue("string", "eratw_kernel", if (useRustKernel) "rust" else "kotlin")


        // M10-CLOUD 取证装置（androidTest）需要；uiautomator 钉 2.3.0（W3 前因 2.4.0 的 minSdk 23
        // 挡住旧 minSdk 21 而锁版）。W3 已把 minSdk 抬到 24，2.4.0 的 minSdk 23 不再构成合并阻挡，
        // 但测试依赖升级不属 K-1 版本面，本波不夹带，版本仍走 catalog。
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // 资源收紧：本 APK 自带资源只有字体、主题、一张图标和设置页「关于」卡的那张开发者头像，
        // 没有任何 locale/密度变体。
        // locale 过滤在 aapt2 merge 阶段就丢，依赖将来带进来的多语言资源不会进包。
        // （AGP 8.8 的 defaultConfig.resourceConfigurations 已废弃，等价物是 androidResources.localeFilters。）
        // 密度：本工程没有任何 -hdpi/-xhdpi 限定目录，故无需 density 过滤，也不开 APK 分包
        // （目标是单个通用包，splits.density 会把安装步骤变复杂、收益为 0）。

        // ABI 收紧：本工程唯一的 .so 是 liberatw_wgpu.so（R14 起由本模块打包，见文件下半部
        // 的 syncWgpuJniLibs），其余依赖不带任何原生库。这两条同时把「将来某个 AAR 带进
        // x86/mips」一起挡掉。要跑 x86_64 模拟器时加 -PeratwAbi=x86_64（逗号分隔可写多个）。
        ndk {
            abiFilters += abiList
        }
    }

    /**
     * 自用 release 签名（PERF 2026-10-26）。
     *
     * ## 为什么必须能出 release 包
     *
     * `debuggable=true` 的包在 ART 上走「解释执行 + 有限 JIT」路径：dex2oat 以
     * `verify-none` 落地、不做 AOT 编译，热循环（本工程的 ERB 脚本 VM）吞吐比
     * `debuggable=false` 低一个数量级。真机实测「点一个选项等 3~4 秒」的主因就在这里 ——
     * 脚本侧一回合要跑上千万条 VM 指令，解释器模式下每条多花几十纳秒，累起来就是秒级。
     *
     * 本工程此前**没有任何 signingConfig** ⇒ `assembleRelease` 产出的是未签名包，
     * 装不上；能装的只有 debug 包 ⇒ 用户从来没跑过 AOT 编译的代码。
     *
     * ## 为什么复用 debug keystore
     *
     * 与 `assembleDebug` 同签名 ⇒ 可以直接覆盖安装、**存档与设置原样保留**（不用卸载）。
     * 密钥不进仓（`~/.android/debug.keystore` 是 SDK 自动生成的），也不引入新的凭据。
     * 要出正式分发包时用 `-PeratwReleaseStoreFile/-PeratwReleaseStorePassword/
     * -PeratwReleaseKeyAlias/-PeratwReleaseKeyPassword` 换成自己的 keystore。
     */
    signingConfigs {
        create("releaseLocal") {
            fun prop(key: String, def: String): String =
                (providers.gradleProperty(key).orNull ?: def)
            storeFile = file(prop("eratwReleaseStoreFile", System.getProperty("user.home") + "/.android/debug.keystore"))
            storePassword = prop("eratwReleaseStorePassword", "android")
            keyAlias = prop("eratwReleaseKeyAlias", "androiddebugkey")
            keyPassword = prop("eratwReleaseKeyPassword", "android")
        }
    }

    buildTypes {
        release {
            // R8 关掉：本工程没有反射密集的第三方库，混淆对性能没有正收益，
            // 反而会让真机 trace / `sample` 采样里的方法名不可读（排障口径优先）。
            isMinifyEnabled = false
            isDebuggable = false
            signingConfig = signingConfigs.getByName("releaseLocal")
        }
        debug {
            // 显式写死，防将来有人把缺省改成 true 之后又踩回解释器路径。
            isDebuggable = true
        }
    }

    compileOptions {
        // A-5：17 走 catalog 的 versions.jvmTarget（与纯 JVM 模块的 jvmToolchain 同源）。
        sourceCompatibility = JavaVersion.toVersion(libs.versions.jvmTarget.get())
        targetCompatibility = JavaVersion.toVersion(libs.versions.jvmTarget.get())
        // core-vm 的 java.nio.file（Files/Path）与 java.time 在 API 21 上靠它补齐
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        // 错误报告的「构建标识」来自生成的 BuildConfig（见 defaultConfig 的
        // buildConfigField("String", "eratwBuildStamp", ...)），必须开。
        buildConfig = true
        // 壳层 Compose（2026-10-23）：游戏画面仍走 CanvasConsoleView，只壳层用 Composable。
        compose = true
        // W3（AGP 9）：resValues 特性在 AGP 9 默认关闭（android.defaults.buildfeatures.resvalues
        // 由 true 改 false），但 defaultConfig 有大量 resValue(...)（app_name / 上报通道 / 镜像表等），
        // 必须显式开启，否则配置期报 "defaultConfig contains custom resource values, but the feature is disabled."
        // 官方锚：AGP 9.0 release notes 行为变更表（developer.android.com/build/releases/agp-9-0-0-release-notes）。
        resValues = true
    }

    // lintVital 缺省关（PERF-PACK-SPEED R1）。它是 `assembleRelease` 的隐式依赖，本机实测
    // **225.6 s**，而它查的是「会让 release 崩掉」的那一小撮（缺资源引用、manifest 冲突等），
    // 这些面本仓另有闸：aapt2 link 已经拒掉资源引用错误、`:app:mergeReleaseManifest` 拒掉
    // manifest 合并冲突、源码闸走 detekt（`DetektDiffGate`）+ 定向单测，出包后还有五步体检
    // 回读 APK。要临时恢复旧行为（发版前全量体检）加 `-PeratwLintVital=1` 即可，不必改文件。
    val lintVitalEnabled = providers.gradleProperty("eratwLintVital").orNull
        ?.trim()?.lowercase() in setOf("1", "true")
    lint {
        checkReleaseBuilds = lintVitalEnabled
        // 报告本身不参与出包判据（见上），关掉省一次全量扫描的产物落盘。
        abortOnError = lintVitalEnabled
    }

    // 打包口径（AGP 8.8 起 aaptOptions 已废弃，等价项都落在 androidResources / packaging）。
    androidResources {
        // 只要中文/英文资源（系统 locale 之外的兜底）。当前工程没有多语言资源，此条对体积是零收益，
        // 作用是把「依赖不许带进整张 locale 表」写死在构建里。
        localeFilters += listOf("zh", "en")
        // 随包条目一律 STORED：图片（webp/png/jpg）与音频（mp3/ogg）本来就已压缩，
        // 二次压缩只白涨构建时间；程序产物按上面的测算缺省也 STORED（首启纯拷贝、
        // 且解包侧能用 `openFd` 拿到字节数做「按大小判重拷」）。
        // webp/ogg 在 aapt2 默认表里本来就不压，这里显式写出，防止 AGP 换默认表后悄悄回退。
        // 字体不进来（见 alwaysCompress）；后缀表来自配置期真实扫描（见 bundledSuffixes）。
        val noCompressList = linkedSetOf("webp", "ogg")
        if (!erbcCompressed) noCompressList += listOf("erbc", "meta")
        noCompressList += stagedSuffixes
        noCompress += noCompressList.toList()
        // aapt2 的默认忽略表（不改行为，只把口径钉在这里，避免升级后默认值漂移）。
        // 注意 `<dir>_*` 只挡**目录**：语料里 `CSV/_default.config`、`resources/isaac/cg/_cg.xml`
        // 这类下划线开头的**文件**是游戏要读的，2026-10-21 实包验证它们照常进 assets。
        ignoreAssetsPattern =
            "!.svn:!.git:!.ds_store:!*.scc:.*:<dir>_*:!CVS:!thumbs.db:!picasa.ini:!*~"
    }

    packaging {
        resources {
            // 许可证/构建期元数据不进包：debug 包 26 条 entry 里这类占的是零头，
            // 但 release 打开 minify 后它们会是仅剩的可去掉项。
            excludes += listOf(
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.version",
                "kotlin/**",
                "**/*.kotlin_builtins",
                // `:render` 的 classpath 字体资源会被打进 APK 根（fonts/*.ttf），与
                // `syncRenderFonts` 同步到 assets/fonts 的同一批文件重复。Android 运行期只用
                // `assets/fonts`（Typeface.createFromAsset + AndroidFontWidthRuler 的资产读取口），
                // 根下这份只服务 JVM 单测/桌面工具；不进包省约 8.7 MiB（实测 8 条 ttf 的
                // 压缩后体积）。advance.txt 保留，不赌任何一处 classpath 读取口。
                "fonts/*.ttf",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.fromTarget(libs.versions.jvmTarget.get()))
    }
}

// ── liberatw_wgpu.so 的打包口（R14 迁入）─────────────────────────────────────────────
// 为什么在 app 而不是 :render-wgpu：R14 把 :render-wgpu 改成纯 KMP 门面（commonMain 门面 +
// jvmMain JNI 出口，Android 消费 jvm 变体），它不再有 Android 变体，也就没有 AAR 可承载
// jniLibs。**原生产物随壳层走**：:app 是唯一装配 Android 产物的模块，.so 从这里进包。
// 桌面（:desktop 将来）自取 dylib/so，iOS 走 framework，同一份口径。
//
// 源目录在 Rust 侧尚未构建时可能不存在：Sync 用 onlyIf 跳过，Sync 与 assembleDebug 都不得因此失败。
// 路径基准 = Gradle 根 eratw-android/（crates/ 就在其下）。
val wgpuJniLibsSrc = project.layout.projectDirectory.dir("../Kotera/crates/android-jni/jniLibs")
val wgpuJniLibsOut = layout.buildDirectory.dir("generated/wgpuJniLibs")

// ── liberatw_vm_native.so 的打包口（VM 原生快路径 H1-H7/H10）──────────────────────────
// 与 wgpu 同口径：源目录由 devtools/build_vm_native_android.py 交叉编译产出
// （arm64-v8a / armeabi-v7a / x86_64 三 ABI），缺目录时 Sync onlyIf 跳过、不阻断构建；
// 运行期 core-vm 的 NativeFlatBridge 通过 System.loadLibrary("eratw_vm_native") 加载，
// 加载失败或解析异常时自动回退 Kotlin 原路径（strict 仅测试显式开启）。
val vmNativeJniLibsSrc = project.layout.projectDirectory.dir("../Kotera/crates/vm-native/jniLibs")
val vmNativeJniLibsOut = layout.buildDirectory.dir("generated/vmNativeJniLibs")

// 生成目录即使为空也必须存在：onlyIf 跳过时 Sync 的 doFirst 不会执行，故配置期先 mkdirs 兜底，
// 保证 addStaticSourceDirectory 指向的绝对路径始终存在。
wgpuJniLibsOut.get().asFile.mkdirs()
vmNativeJniLibsOut.get().asFile.mkdirs()

val syncWgpuJniLibs = tasks.register<Sync>("syncWgpuJniLibs") {
    // 配置缓存（Gradle 9 默认开）只认序列化得动的捕获：`onlyIf` / `doFirst` 直接引用脚本作用域里的
    // `wgpuJniLibsSrc` / `wgpuJniLibsOut` 会把整个 build script 对象拖进任务状态，构建在
    // 「Configuration cache problems found」处整轮判失败 —— assembleRelease 已经把 APK 打出来了也白搭
    // （2026-12-15 出正式包实测，连挂两轮）。下沉成 File 局部值后任务状态里只剩路径。
    val srcDir = wgpuJniLibsSrc.asFile
    val outDir = wgpuJniLibsOut.get().asFile
    from(srcDir)
    into(outDir)
    onlyIf { srcDir.exists() }
    doFirst { outDir.mkdirs() }
}

val syncVmNativeJniLibs = tasks.register<Sync>("syncVmNativeJniLibs") {
    // 与 syncWgpuJniLibs 同口径：闭包只捕获 File 局部值，不捕获脚本对象，保证 --configuration-cache 可序列化。
    val srcDir = vmNativeJniLibsSrc.asFile
    val outDir = vmNativeJniLibsOut.get().asFile
    from(srcDir)
    into(outDir)
    onlyIf { srcDir.exists() }
    doFirst { outDir.mkdirs() }
}

// AGP 9 禁止给 Android SourceSet API 塞 Provider（"You cannot add Provider instances to the
// Android SourceSet API"），用 Variant Sources API 注册生成目录的绝对路径；
// 任务先后顺序由下面 preBuild.dependsOn(...) 显式保证。
androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addStaticSourceDirectory(wgpuJniLibsOut.get().asFile.absolutePath)
        variant.sources.jniLibs?.addStaticSourceDirectory(vmNativeJniLibsOut.get().asFile.absolutePath)
    }
}

tasks.named("preBuild").configure {
    dependsOn(syncWgpuJniLibs)
    dependsOn(syncVmNativeJniLibs)
}

dependencies {
    implementation("com.kotera.port:core-vm")
    // PLATFORM-SPLIT-A：app 源码直接 import 端口实现（`ModStore` / `AtomicFiles` / `HttpsRedirects`
    // 现居 core-platform/jvmMain），不再靠 core-vm 的 api 链搭便车——直接用的 API 就直连声明。
    implementation("com.kotera.port:core-platform")
    // ASYNC-C 第一期：宿主侧帧泵 / 心跳诊断 / 异步存档只用 core-async 的 P0 公开面
    // （EngineAsyncRuntime / JobSystem / VmMailbox / TimerQueue / EngineClock）。
    implementation("com.kotera.port:core-async")
    // M4 / kmp3-m4：壳层 UI 契约（纯 JVM，零 UI 框架 import）；app 是消费方，方向 app -> ui-contract。
    implementation(project(":ui-contract"))
    implementation(project(":render-canvas"))
    // WGPU-RENDER M1b：控制台呈现后端的装配口（WgpuConsoleMount，SurfaceView 下沉出图）。
    // 受 BuildConfig.eratwWgpuRender 门控（缺省开；opt-out 构建 ⇒ 不进装配，零 surface / 零线程）。
    implementation("com.kotera.port:render-wgpu")
    // I3 方案 A（CONTRACT-PLATFORM-SPLIT-A）：原 `:platform` 拆成 android/通用两半；
    // 本模块只点名 `:platform-android`（它 api 再导出 `:platform-common`），import 零变动。
    implementation(project(":platform-android"))
    // 引擎侧 Mod 框架运行时（HIMERA-W1 把宿主机 + 载体注册表合成一个模块；MODAPI-UNBRAND
    // 2026-12-08 去品牌名 `himera-runtime` → `mod-runtime`）。
    // 2026-11-16 起载体名单由构建期扫 @ModCarrier 生成（ModRegistry.carriers），不在 app 里
    // 逐个点名载体模块；各载体模块仍只 api :mod-api（F1 判据），core-vm 不从它们漏进宿主。
    // 2026-12-07 HIMERA-W1 合流：原宿主机与载体注册表是两个模块、两行依赖，现在只认一个组合根。
    implementation(project(":mod-runtime"))
    coreLibraryDesugaring(libs.desugar.jdk.libs.nio)
    // 壳层 Compose：只用于输入条 / 右侧选项栏 / 覆盖层 / 设置入口；游戏画面仍是
    // CanvasConsoleView（经 AndroidView 嵌入），渲染与命中路径零改动。
    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)
    // M10-CLOUD 取证装置。uiautomator 钉 2.3.0（W3 前因 2.4.0 的 minSdk 23 挡旧 minSdk 21）；
    // W3 minSdk 抬到 24 后该阻挡消失，但测试依赖升级不属 K-1，本波不夹带。
    // runner 1.7.0 以 compile 作用域带入 junit，故不单独声明。
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.uiautomator)
    // 壳层布局回归（如右侧选项栏的画布预留宽）：纯 JVM 单测即可覆盖，不需要设备。
    testImplementation(libs.junit4)
    // F3 口上内容 e2e（ModChainAssemblyKojoContentEndToEndTest）：从真 kojo 源编译模块，
    // 签名规范串必须由写侧同一对象 SignatureExport 产出（禁手写），故测试类路径要见
    // :tools:erbcc 的 ErbModuleCompiler / SignatureExport。test-only，不进 APK。
    testImplementation("com.kotera.port:erbcc")
    // 载体白盒集成测试（ModCarrierRegistryTest / ModHeirWireTest / ModArbitrationRoundWireTest
    // 等直读 FamilyMod / CharacterMod 的实例面）：:mod-runtime 的载体依赖已改 implementation
    // 做生产面编译期隔断，测试源集要自己点名。test-only：不进 APK，也不进生产编译面。
    testImplementation("com.kotera.port:samples-family")
    testImplementation("com.kotera.port:samples-memory")
    testImplementation("com.kotera.port:samples-livingworld")
    // T2-63：把随包的 baseline profile 在「非 Android 12」机型上真正落地。
    //
    // APK 里的 `assets/dexopt/baseline.prof` 只有 API 31+（Android 12）由 dex2oat 在**安装时**
    // 自动消费；API 24~30 上系统不会去读它。profileinstaller 在首启后把 profile 写进
    // `<app>/files/profileinstaller/` 并触发一次后台 dexopt，让 24~30 也能拿到同一份热点表。
    // API 21~23 没有 profile 支持的 ART 通道，库自身会空转（不影响启动）。
    implementation(libs.androidx.profileinstaller)
}

// 两臂自证的钉子（ReportChannelBuildStampTest）：把「构建期这三条通道到底带没带参数」以
// **不含令牌**的形态传给单测 JVM —— 用例据此独立复算读数，再与包的两个落点
// （BuildConfig.eratwReportChannelStamp、生成的 resValues）三方对账：
//   不带参数跑一次 ⇒ 期望 endpoint=off;token=off;mirrors=off；
//   带参数跑同一条命令 ⇒ 期望端点变成 host、token 变 on、mirrors 变成 host 表。
// 传的是原始端点/镜像串（它们本来就是包内明文资源，不是机密）；令牌只传布尔「有/无」，
// 值绝不出现在系统属性、测试输出或任何产物里。
tasks.withType<Test>().configureEach {
    // 2026-11-26 判词 20 收口时接线：本模块测试此前无 maxHeapSize ⇒ 吃 Gradle 缺省 512 MB，
    // 真口上整包导入链（KojoTranscodeChainEndToEndTest 判据3-3）在 30.02s 处以「补丁产物编码失败：Java heap space」中止。
    // 同一条命令把堆抬到 2 GB 后该格 46.691s 真跑完、整套件 5/0 绿（读数归档于本机验证记录，
    // XML sha256 ad17c68ca5…；改前红 XML 快照见本机验证记录）。
    // 这是容量配置不是语义：堆上限抬高的同时把「真包体积」这条测得动，缺省值不动 core-vm/render 各模块的 3g/1g 口径。
    maxHeapSize = "2g"
    systemProperty("eratw.build.reportEndpoint", reportEndpointRaw)
    systemProperty("eratw.build.reportTokenPresent", reportTokenRaw.isNotBlank().toString())
    systemProperty("eratw.build.updateMirrors", updateMirrorsRaw)
    // RT2 闭环夹具自刷新旋钮（与 :tools:modgen 同一口径）：命令行 -D 进不了 test worker JVM，
    // 这里转发；缺省 "false" ⇒ 未指定时照旧逐字节比对。
    systemProperty(
        "eratw.refreshPackFixture",
        System.getProperty("eratw.refreshPackFixture") ?: "false",
    )
}

// T2-63 的 ConvertArtProfileTask 类已抽到 buildSrc（com.eratw.port.buildlogic.ConvertArtProfileTask）：
// 逐字搬运 + loader 发现适配（buildSrc 任务类不天然持有 buildscript classloader，改候选链探测）。
// 语义说明全在任务类 KDoc；这里只做注册与参数接线。
tasks.register<ConvertArtProfileTask>("convertArtProfile") {
    group = "eratw"
    description = "把真机采到的 ART .prof 还原成 src/main/baseline-prof.txt（T2-63）"
    // 惰性：只有真的请求这个任务时才要 -PeratwArtProfile，日常 assemble 不受影响。
    val profPath = providers.gradleProperty("eratwArtProfile").orNull
        ?: throw GradleException(
                "convertArtProfile 需要 -PeratwArtProfile=<设备上拉回来的 .prof>；" +
                "采集方法见 devtools/t63_profile.py 的 collect 子命令",
        )
    profileFile.set(file(profPath))
    val apkOverride = providers.gradleProperty("eratwArtApk").orNull
    if (apkOverride != null) {
        apkFile.set(file(apkOverride))
    } else {
        apkFile.set(layout.buildDirectory.file("outputs/apk/release/app-release.apk"))
    }
    // 缺省直接覆盖 `src/main/baseline-prof.txt`（真机采集的正式用法）；
    // `-PeratwArtOut` 是给**闭环自检**用的出口：把已打进包的 baseline.prof 反解到临时文件，
    // 与源 txt 比对，不必污染工作区。
    val outOverride = providers.gradleProperty("eratwArtOut").orNull
    if (outOverride != null) {
        outFile.set(file(outOverride))
    } else {
        outFile.set(layout.projectDirectory.file("src/main/baseline-prof.txt"))
    }
}

// ---------------------------------------------------------------------------
// staging：把随包件搬到 `build/generated/gameAssets`，再由 AGP 当 assets 根打进 APK。
//
// 为什么必须拷（而不是把游戏根直接当 assets 源）：AGP 的 `assets.srcDir` 会把目录内容
// **摊平到 assets 根**，路径前缀 `resources/`、`CSV/` 就没了，而装载侧按相对路径找图；
// 游戏根里又不能用的东西更多（ERB 源、exe/dll、sav 存档、readme 集）。所以这里做一层
// 「链接农场」：只把要的四类目录（见 `stagedDataDirs`）+ 三个配置按原相对路径落进 staging，其余一概不进。
//
// 335 MB 的语料用**同卷硬链接**落 staging（`Files.createLink`），staging 侧对链接项只读不写
// —— 语料在共享根是只读的（AGENTS 第 1 节），链接不复制内容也不改内容；跨卷或链接被拒时
// 自动退回 1 MiB 流式拷贝，日志分别给出 linked/copied 两个计数。
//
// 程序侧沿用既有机制：`program.erbc` 单条，或按 `-PeratwErbcChunkMb` 切成
// `program.partNNN.erbc` + `program.parts` 清单（每行「文件名 TAB 字节数」）。
// **分片是裸字节切片、不是独立容器**（CMP-74：规约 §7 已按实产口径改正）：拼接只认
// program.parts 的行序，拼回的字节必须与切分前的 program.erbc 逐字节相同；每片不带头、
// 不保证落在指令边界。`program.parts` 保持两列是为了兼容设备侧解析器
// （platform/GameAssetInstaller.readPartsManifest），每片 sha256 记在随包 manifest 的
// `shard` 行里（本任务追加的 package 段）。
// 分片名保留 .erbc 后缀是有意的：aapt2 的 noCompress 按后缀匹配，叫
// program.erbc.part000 会掉进压缩、STORED 口径失效（2026-10-21 实测：3 片全变 DEFLATE）。
//
// 额外写一份 `erbc.v1/package.report`（解包器只按固定名字取 program/meta/parts/manifest，
// 不会碰它）：随包条目数、各类字节数、程序压缩口径、后缀表、APK 体积上限、清单自身的
// sha256（`manifest-sha256`，CMP-74 的「报告 ↔ 清单」对账锚点）。
// `tools/apkpack/inspect_apk.py` 读它并与真实 zip 逐类对账 —— APK 自此**自描述**，
// 核验不必猜「这个包本该多大」。
// ---------------------------------------------------------------------------

val gameAssetsRoot = layout.buildDirectory.dir("generated/gameAssets")

// R3（PERF-PACK-SPEED）：「大块只读资产」的第二根。
// 开了 `-PeratwFatApk` 时 `resources` / `sound` / `bad` 落在这里的目录 junction，不进 AGP 的
// assets.srcDir —— AGP 于是只打包约 257 个小件，833 MiB / 11,220 件的素材由 `:app:fatApk`
// 调 `devtools/apk_fat.py` 一次流式追加进 APK，省掉 merge/compress/package 三段各复制一遍。
val fatApkEnabled = providers.gradleProperty("eratwFatApk").orNull
    ?.trim()?.lowercase() in setOf("1", "true")
val bigAssetsRoot = layout.buildDirectory.dir("generated/gameAssetsBig")

// `-PeratwAllowStaleErbc` 是 fixture 口子，`-PeratwRequireComplete` 是正式包闸：两者同给
// = 自相矛盾（要求完整却放行无法证明新鲜的产物），配置期直接拒（同 skipAssets 那条的精神）。
if (allowStaleErbc && requireComplete) {
    throw GradleException(
        "-PeratwAllowStaleErbc 与 -PeratwRequireComplete 互斥：正式包必须能证明 erbc 产物新鲜" +
            "（PK-3 Rust manifest 新鲜度闸：corpus-root/source/digest/补丁留痕/artifact），fixture 才用放行开关。",
    )
}

if (bundlingEnabled) {
    // stageGameAssets 的任务类与执行体在 buildSrc（StageGameAssetsTask / BundledAssets），
    // 这里只做配置期接线：算好的参数逐个注入，不读 project 全局态。
    // 输入指纹由任务类注解声明，与旧 inputs.dir/file/property 逐条同义；属性名从
    // 位置序号改成实名 —— 增量键改名会让本次改动后的首次构建重跑一次 staging，产物不变。
    // 注：cfg* 中转变量是必须的 —— 注册 lambda 的隐式接收者是任务实例，Kotlin 里
    // 接收者成员会遮蔽外层同名 val（requireComplete/allowStaleErbc 都重名），

    // 裸名引用会拿到 Property 而不是脚本侧的布尔值。
    val cfgChunkMiB = erbcChunkMiB
    val cfgRequireComplete = requireComplete
    val cfgAllowStaleErbc = allowStaleErbc
    val cfgProgramStored = !erbcCompressed
    val cfgGameRoot = bundledGameRoot
    val cfgErbcDir = bundledErbcDir
    val cfgIsFallback = erbcDirIsFallback
    val cfgDataDirs = stagedDataDirs(!skipBadFrames)
    val cfgConfigFiles = stagedConfigFiles
    val cfgSuffixes = stagedSuffixes
    // 随包落盘并行度：缺省按物理核口径（逻辑核/2，本机 88 线程 → 44），封顶 32 条线程
    // 免得 10k 个小文件把文件系统压死；-PeratwStageWorkers=1 一键退回串行做 A/B。
    val cfgStageWorkers = providers.gradleProperty("eratwStageWorkers").orNull?.toIntOrNull()
        ?: (Runtime.getRuntime().availableProcessors() / 2).coerceIn(4, 32)
    // apkOverheadAllowance 与任务属性重名，必须中转（同上遮蔽规则）；set 自己 = 循环解析
    val cfgApkOverhead = apkOverheadAllowance
    // ENGC-6 构建期通道（CONTRACT §8.0.4）：`-PeratwEngineStampFile`（pack 配置模式生成的
    // 印章文件）有值时接进 staging 任务；缺省不设置（Optional 语义 ⇒ 不写印章）。
    // 印章的 profile/engine/version 语义都在印章字节里，staging 只拷字节；
    // `-PeratwEngineProfile` 的接线点是 :tools:erbcc:compileCorpus（erbcc --engine-profile 透传）。
    val cfgEngineStampFile = providers.gradleProperty("eratwEngineStampFile").orNull?.takeIf { it.isNotBlank() }
    // `-PeratwForeignCorpus=1`（pack `--foreign-corpus`）：声明随包游戏根不是 eraTW 语料补丁表的根
    // ⇒ root=game 补丁整表不适用。缺省关（任何其它写法也算关，宁可按旧口径判红也不静默放行）。
    val cfgForeignCorpus = providers.gradleProperty("eratwForeignCorpus").orNull
        ?.trim()?.lowercase() in setOf("1", "true")
    // 「跳过首次建图」预置库（可选）：配置期已校验存在/非空，这里只做接线。
    // 任务侧 @InputFile 会把它算进增量指纹（换了 seed 必重跑 staging）。
    val cfgSeedQolDb = bundledSeedQolDb
    val cfgKtx2Dir = bundledKtx2Dir
    val stageGameAssets = tasks.register<StageGameAssetsTask>("stageGameAssets") {
        group = "eratw"
        description = "把 erbc 产物 + CSV/resources/sound/plugins/配置搬进 assets staging（装机即玩随包）"
        chunkMiB.set(cfgChunkMiB)
        chunkBytes.set(cfgChunkMiB.toLong() * 1024L * 1024L)
        programStored.set(cfgProgramStored)
        requireComplete.set(cfgRequireComplete)
        allowStaleErbc.set(cfgAllowStaleErbc)
        erbcDirIsFallback.set(cfgIsFallback)
        gameRoot.set(cfgGameRoot)
        erbcDir.set(cfgErbcDir)
        dataDirs.set(cfgDataDirs)
        configFiles.set(cfgConfigFiles)
        noCompressSuffixes.set(cfgSuffixes.toList())
        stageWorkers.set(cfgStageWorkers)
        foreignCorpus.set(cfgForeignCorpus)
        apkOverheadAllowance.set(cfgApkOverhead)
        cfgEngineStampFile?.let { engineStampFile.set(File(it)) }
        cfgSeedQolDb?.let { seedQolDb.set(it) }
        cfgKtx2Dir?.let { ktx2Dir.set(it) }
        outRoot.set(gameAssetsRoot)
        if (fatApkEnabled) bigRoot.set(bigAssetsRoot)
        // 输入指纹（与旧 inputs.dir/file 逐条同义）：erbcDir 已在上面 set（@Optional @InputDirectory），
        // 这里补语料目录/配置文件；语料是 335 MB，Gradle 每次要 xxhash 一遍（实测几十秒内）；
        // 不改这条的代价是「改了 CSV 却命中 UP-TO-DATE」出旧包，不能省。
        cfgGameRoot?.let { root ->
            cfgDataDirs.forEach { name -> File(root, name).takeIf { it.isDirectory }?.let { corpusDirInputs.from(it) } }
            cfgConfigFiles.forEach { name -> File(root, name).takeIf { it.isFile }?.let { configFileInputs.from(it) } }
            // 语料根本身也是输入 —— 否则「ERB 改了、erbc 没重编」会被 UP-TO-DATE 整个跳过，
            // Rust manifest 新鲜度闸根本没机会跑（实测：只改 ERB 再跑，`stageGameAssets UP-TO-DATE`）。
            File(root, "ERB").takeIf { it.isDirectory }?.let { corpusErb.set(it) }
        }
        // root=game 的语料补丁（CSV/_Rename.csv 等）在 staging 时改随包字节；索引改了必须重跑。
        // 补丁与编译器同源归引擎仓：优先取 Kotera/devtools/corpus-patches，避免与 erbcc 编译期补丁集漂移。
        (File(engineHome, "devtools/corpus-patches").takeIf { it.isDirectory }
            ?: rootProject.file("devtools/corpus-patches").takeIf { it.isDirectory })?.let { corpusPatchesDir.set(it) }
        erbccVersionSource.set(File(engineHome, "core-vm/src/main/kotlin/com/kotera/port/core/Version.kt"))
        // compilerSources 保守增量指纹 = `ErbcFreshness.COMPILER_SOURCE_ROOTS` 与 Rust
        // `compiler-digest` 同一三根：core-vm commonMain + jvmMain 两棵整树 + erbcc 驱动整树。
        // 漏任一根都会让「改了编译器实现却命中 UP-TO-DATE」拿旧产物；运行期 manifest 闸只是
        // 事后拦，不能替代输入面。
        compilerSources.from(rootProject.fileTree(File(engineHome, "core-vm/src/main/kotlin")) { include("**/*.kt") })
        
        compilerSources.from(rootProject.fileTree(File(engineHome, "tools/erbcc/src/main/kotlin")) { include("**/*.kt") })
        repoRoot.set(engineHome)
        // PK-3：stageGameAssets 执行体内的 Rust manifest 新鲜度闸（buildSrc 调
        // devtools/rust_manifest_freshness.py）共用配置期解析出的 python；跨机复用 pin 产物时
        // 可用 -PeratwErbcCorpusRoot=<本机 ERB 根> 覆盖 manifest 里的 corpus-root。
        pythonExecutable.set(eratwPython ?: "python")
        providers.gradleProperty("eratwErbcCorpusRoot").orNull?.takeIf { it.isNotBlank() }
            ?.let { corpusRootOverride.set(it) }
    }

    // W3（AGP 9）：legacy sourceSet `assets.srcDir(Provider<Directory>)` 被禁
    // （android.sourceset.disallowProvider 默认 true），迁移到 Variant Sources API。
    // stageGameAssets.outRoot 是 DirectoryProperty（buildSrc StageGameAssetsTask.kt:77），
    // 走 addGeneratedSourceDirectory 由 AGP 把 stageGameAssets 接到各变体 assets 合并任务；
    // 下面 preBuild 钩子保留作双保险（Gradle 对同一 task 的重复依赖去重，无副作用）。
    androidComponents {
        onVariants { variant ->
            variant.sources.assets?.addGeneratedSourceDirectory(stageGameAssets) { it.outRoot }
        }
    }
    tasks.named("preBuild").configure { dependsOn(stageGameAssets) }
} else if (skipBundledAssets) {
    // 两个开关同时给 = 自相矛盾：随包全关时 `stageGameAssets` 根本没注册，
    // 「缺任一类条目就挡住」那条闸没人执行，结果是一个自称「要求完整」却只有 4 MiB 的包。
    if (requireComplete) {
        throw GradleException(
            "-PeratwRequireComplete 与 -PeratwSkipAssets 互斥：随包已关闭，完整度无从校验。" +
                "出正式包请去掉 -PeratwSkipAssets（游戏根取 -PeratwGameRoot 或 ERATW_GAMEDIR）。",
        )
    }
    logger.lifecycle(
        "eratw: -PeratwSkipAssets ⇒ 不随包（日常开发口径，APK 约 4 MiB；" +
            "装机即玩的正式包去掉这个开关，或 -PeratwRequireComplete=1）",
    )
}

// 旧任务名的空壳：别的会话/脚本里可能还写着 `stageErbcAssets`，让它指向新任务而不是「task not found」。
tasks.register("stageErbcAssets") {
    group = "deprecated"
    description = "已并入 stageGameAssets（随包口径见 app/build.gradle.kts 文件头）"
    if (bundlingEnabled) dependsOn("stageGameAssets") else doLast { logger.lifecycle("stageErbcAssets: 随包已关闭，无事可做（-PeratwSkipAssets 或未给游戏根/产物）") }
}

// ---------------------------------------------------------------------------
// R3（PERF-PACK-SPEED）：大块资产后置追加。
//
// 为什么：本机文件系统单文件创建固定 ~4-5 ms（与体积无关），AGP 的资产链把 833 MiB 拆成
// 11,220 个文件在 merge / compress / package 三段各写一遍 = 408 s，而其中 95% 是文件元数据
// 开销而不是字节搬运。这一支让 AGP 只打小件（约 257 件），大块素材由 `devtools/apk_fat.py`
// 一次流式追加进 zip（薄 APK 的条目原样搬运、不解压不重压），再交 build-tools 的
// zipalign + apksigner。
//
// 缺省不开（`-PeratwFatApk=1` 才开）：`assembleRelease` 的语义保持「一个开关都不用给就是
// 完整包」，免得日常调试出出个缺素材的包。出包脚本（pack_release.py）会带上它。
// ---------------------------------------------------------------------------
if (fatApkEnabled && bundlingEnabled) {
    // build-tools 定位：ANDROID_HOME 下取版本号最大的那套（与 AGP 自己的选择同向）。
    fun resolveBuildTools(): File? {
        val sdk = providers.environmentVariable("ANDROID_HOME").orNull
            ?: providers.environmentVariable("ANDROID_SDK_ROOT").orNull
            ?: return null
        val root = File(sdk, "build-tools")
        if (!root.isDirectory) return null
        return root.listFiles { f -> f.isDirectory }
            ?.maxByOrNull { it.name.split('.').mapNotNull { p -> p.toIntOrNull() }
                .let { v -> v.fold(0L) { acc, x -> acc * 1000 + x } } }
    }
    val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
    val buildTools = resolveBuildTools()
    val zipalign = buildTools?.let { File(it, if (isWindows) "zipalign.exe" else "zipalign") }
    val apksignerJar = buildTools?.let { File(it, "lib/apksigner.jar") }
    val javaExe = File(System.getProperty("java.home"), if (isWindows) "bin/java.exe" else "bin/java")

    val thinApk = layout.buildDirectory.file("outputs/apk/release/app-release.apk")
    val fatApk = layout.buildDirectory.file("outputs/apk/release/app-release-fat.apk")
    val ksFile = providers.gradleProperty("eratwReleaseStoreFile").orNull
    val ksAlias = providers.gradleProperty("eratwReleaseKeyAlias").orNull ?: "eratw-release"
    val ksStorePass = providers.gradleProperty("eratwReleaseStorePassword").orNull
    val ksKeyPass = providers.gradleProperty("eratwReleaseKeyPassword").orNull

    val fatApkTask = tasks.register<Exec>("fatApk") {
        group = "eratw"
        description = "把 resources/sound/bad 追加进薄 APK 并重签（R3：绕开 AGP 资产三连复制）"
        dependsOn("packageRelease")
        inputs.file(thinApk)
        inputs.dir(bigAssetsRoot)
        inputs.file(rootProject.file("devtools/apk_fat.py"))
        inputs.property("ksAlias", ksAlias)
        // 发布章文件本身也是增量键：换了章不重跑 fatApk 会拿旧章的签名缓存出去。
        if (ksFile != null) inputs.file(File(ksFile))
        outputs.file(fatApk)
        executable = eratwPython ?: "python"
        workingDir = rootProject.projectDir
        val fatDirs = buildList {
            add("resources"); add("sound"); add("bad")
            if (bundledKtx2Dir != null) add("ktx2")
        }.joinToString(",")
        val argv = mutableListOf(
            "devtools/apk_fat.py",
            "--thin", thinApk.get().asFile.absolutePath,
            "--assets", bigAssetsRoot.get().asFile.absolutePath,
            "--dirs", fatDirs,
            "--out", fatApk.get().asFile.absolutePath,
            "--workers", (Runtime.getRuntime().availableProcessors()).toString(),
        )
        if (zipalign != null && zipalign.isFile) argv += listOf("--zipalign", zipalign.absolutePath)
        if (apksignerJar != null && apksignerJar.isFile) {
            argv += listOf("--apksigner-jar", apksignerJar.absolutePath, "--java", javaExe.absolutePath)
        }
        if (ksFile != null && File(ksFile).isFile) {
            argv += listOf("--keystore", ksFile, "--key-alias", ksAlias)
            // 口令走环境变量：Gradle 的 --info 会打印命令行，口令不能落在构建日志里。
            environment("ERATW_KS_PASS", ksStorePass ?: "")
            environment("ERATW_KEY_PASS", ksKeyPass ?: ksStorePass ?: "")
        } else {
            argv += "--unsigned-only"
            logger.lifecycle("eratw: fatApk 没找到发布章（eratwReleaseStoreFile）⇒ 只追加素材，不签名（自测档）")
        }
        args = argv
    }
    // `assembleRelease` 由 AGP 在脚本之后创建（`--configure-on-demand` 下更晚），
    // 所以用 matching 规则挂依赖，不能用 tasks.named 硬取。
    tasks.matching { it.name == "assembleRelease" }.configureEach { dependsOn(fatApkTask) }
    logger.lifecycle(
        "eratw: -PeratwFatApk ⇒ AGP 只打包小件，resources/sound/bad 由 :app:fatApk 后置追加" +
            "（build-tools=${buildTools?.name ?: "未定位"}）",
    )
}

// PK-3：erbc 编译段收口到唯一入口 devtools/rustcc_entry.py。命令构造（cargo build --release +
// erbcc.exe compile；--legacy-kotlin 逐字保留旧 :tools:erbcc:compileCorpus Gradle 链）只在
// rustcc_entry.py 一处，本任务不重复抄参数。
//
// 链选择与 devtools/pack_one/src/main.rs 的 step_erbc **同型**（一致性优先，不另发明一套）：
//   · 生产出包恒走 rustcc_entry 默认链（cargo build + erbcc.exe compile）；
//   · devtools/erbc-degraded-allowlist.tsv 在册降级 0 条 → 入口内 --mode strict；
//     在册 >0 条 → 入口内自动 --mode compat --allow-parse-failures <在册清单>（K10 起 Rust 链
//     承接 compat，不再改走旧 --legacy-kotlin Gradle 链；旧链仅供显式双跑/应急参照）。
//
// 本任务保持显式 opt-in，**不**挂进 preBuild / stageGameAssets 依赖图：stageGameAssets 只消费
// 已产出的 erbc.v1（其新鲜度闸在任务执行体内调 devtools/rust_manifest_freshness.py，见
// buildSrc StageGameAssetsTask）；把一次数分钟的编译挂进每次 staging 会让日常打包被迫重编。
// 用法：./gradlew :app:rustccCompileErbc [-PeratwGameRoot=<游戏根>] [-PeratwErbcDir=<erbc.v1 父目录>]
//       [-PeratwNativePlugins=id,id]
val degradedAllowlistFile = rootProject.file("devtools/erbc-degraded-allowlist.tsv")
val degradedActiveCount: Int = if (degradedAllowlistFile.isFile) {
    degradedAllowlistFile.readLines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .size
} else {
    0
}
logger.lifecycle(
    "eratw: erbc 编译链选择：degraded 在册 $degradedActiveCount 条 → " +
        "rustcc_entry 默认链（" +
        (if (degradedActiveCount > 0) "compat：--mode compat --allow-parse-failures 在册清单" else "strict") +
        "；cargo build + erbcc.exe compile，入口内建 staging）",
)
tasks.register<Exec>("rustccCompileErbc") {
    group = "eratw"
    description = "经 devtools/rustcc_entry.py 编译 erbc.v1 四件套（唯一编译入口；degraded>0 入口内自动切 compat）"
    executable = eratwPython ?: "python"
    val gameRoot = providers.gradleProperty("eratwGameRoot").orNull?.takeIf { it.isNotBlank() }
        ?: providers.environmentVariable("ERATW_GAMEDIR").orNull?.takeIf { it.isNotBlank() }
    val corpusArgs = if (gameRoot != null) listOf("--corpus", File(gameRoot, "ERB").absolutePath) else emptyList()
    val outArgs = providers.gradleProperty("eratwErbcDir").orNull?.takeIf { it.isNotBlank() }
        ?.let { listOf("--out", File(it).absolutePath) } ?: emptyList()
    // 与 pack_one step_erbc 同型：恒走默认链，strict/compat 由入口按在册降级条数决定。
    // 编译器与 rustcc_entry 都在引擎仓（Kotera），脚本按自身路径锚定引擎根（tools/erbcc-rs、specs/）。
    val rustccScript = File(engineHome, "devtools/rustcc_entry.py").takeIf { it.isFile }
        ?: rootProject.file("devtools/rustcc_entry.py")
    args = listOf(rustccScript.absolutePath) + corpusArgs + outArgs +
        listOf("--native-plugins", nativePluginsRaw)
    workingDir = rootProject.projectDir
    doFirst {
        if (degradedActiveCount > 0) {
            logger.lifecycle(
                "eratw: rustccCompileErbc 执行档=compat（degraded 在册 $degradedActiveCount 条）→ " +
                    "rustcc_entry 默认链（--mode compat --allow-parse-failures 在册清单）",
            )
        } else {
            logger.lifecycle(
                "eratw: rustccCompileErbc 执行档=strict（degraded 在册 0 条）→ rustcc_entry 默认链" +
                    "（cargo build --release + erbcc.exe compile，入口内建语料 staging 与 manifest 追记）",
            )
        }
    }
}


// ---------------------------------------------------------------------------
// ABI 兼容表（assets/mod-api-abi-compat.tsv）生成与漂移闸（ADR-013 D2 信息面）
//
// 那张表原先**手写**：表头 + 29 组「# vN = 人工摘要」+ `N<TAB>N` 恒等行，靠 ModCompatTableTest
// 断言「行恰为 1..MOD_ENGINE_API_VERSION」兜底。手写的失效模式是「bump 了版本、忘了补行」——
// 测试只在人跑测试时报红，构建本身不拦，表就悄悄落后于引擎 API。
//
// 现在唯一真源是 `himera-api/src/main/kotlin/com/kotera/port/modapi/ModApi.kt`：
//   · 行集合 = 该文件 `object ModApi` 的 `const val VERSION`（= :app 侧 MOD_ENGINE_API_VERSION，
//     见 app/src/main/kotlin/com/eratw/port/android/ModVersionReadout.kt:23 的转发常数）；
//   · 每行说明 = 该对象 KDoc 里「`N` = …」版本条目的首段逐字截取 + 条目行号区间。
// 生成器 `devtools/gen_abi_compat.py` 只认这一个文件，脚本里**不抄任何版本号**（ADR-013 D2：
// 表是信息面、不是第二真源；真源只能是 ModApi.kt）。
//
// 接线口径：
//   · `:app:genAbiCompatTsv` —— 重写那份资产（bump ModApi.VERSION 后跑一次，产物随提交入库）；
//   · `:app:checkAbiCompatTsv` —— `--check` 逐字节比对，漂移即失败；它挂在 `:app:check` 上，
//     所以 `./gradlew check` / CI 在「改了 VERSION 没重新生成」时直接报红，不必等人记得跑测试。
//     app/src/test/.../ModCompatTableGeneratedTest.kt 再独立复核一遍（测试面也拦得住）。
// 缺 python 时**不静默放行**：闸与测试都会明确报错并给出接线办法（-PeratwPython / ERATW_PYTHON），
// 放行等于把闸关掉，比不放闸更糟。
// ---------------------------------------------------------------------------

val abiCompatRepoRoot = engineHome
val abiCompatGenerator = rootProject.file("devtools/gen_abi_compat.py")
// KMP 步 2 后 ModApi.kt 落在 commonMain（保留 jvmMain/main 候选）：候选链全缺即**配置期硬失败**，
// 绝不因为搬了源集就让 ABI 闸读到不存在的文件、静默对空集放行。
val abiCompatModApiSource = listOf(
    "himera-api/src/main/kotlin/com/kotera/port/modapi/ModApi.kt",
    "mod-api/src/jvmMain/kotlin/com/kotera/port/modapi/ModApi.kt",
    "mod-api/src/main/kotlin/com/kotera/port/modapi/ModApi.kt",
).map { File(engineHome, it) }.firstOrNull { it.exists() }
    ?: throw GradleException(
        "abiCompatModApiSource：mod-api 的 ModApi.kt 在 commonMain / jvmMain / main 下都不存在。" +
            "ABI 兼容表不许静默对空集生成——搬源集后请同步本候选链。",
    )
val abiCompatAssetFile = file("src/main/assets/mod-api-abi-compat.tsv")

// python 解析链（resolveEratwPython / eratwPython / eratwPythonMissingHint）已上移到脚本前部，
// 供 stageGameAssets 内的 Rust manifest 闸、rustccCompileErbc 与下面两个 ABI 兼容表任务共用。

val genAbiCompatTsv = tasks.register<Exec>("genAbiCompatTsv") {
    group = "eratw"
    description = "从 ModApi.kt 的 VERSION 与版本表 KDoc 重写 assets/mod-api-abi-compat.tsv（禁止手改）"
    val py = eratwPython
    val generator = abiCompatGenerator
    val repoRootDir = abiCompatRepoRoot
    val assetFile = abiCompatAssetFile
    executable = py ?: "python"
    args(generator.absolutePath, "--root", repoRootDir.absolutePath, "--out", assetFile.absolutePath)
    inputs.file(generator)
    inputs.file(abiCompatModApiSource)
    outputs.file(assetFile)
    doFirst {
        if (py == null) throw GradleException("genAbiCompatTsv: $eratwPythonMissingHint")
    }
}

val checkAbiCompatTsv = tasks.register<Exec>("checkAbiCompatTsv") {
    group = "eratw"
    description = "ABI 兼容表漂移闸：ModApi.kt 与 assets/mod-api-abi-compat.tsv 不一致即失败（挂 :app:check）"
    val py = eratwPython
    val generator = abiCompatGenerator
    val repoRootDir = abiCompatRepoRoot
    val assetFile = abiCompatAssetFile
    executable = py ?: "python"
    args(generator.absolutePath, "--root", repoRootDir.absolutePath, "--out", assetFile.absolutePath, "--check")
    inputs.file(generator)
    inputs.file(abiCompatModApiSource)
    // 不声明 assetFile 为输入：它同时是 genAbiCompatTsv 的声明输出，而 check 必须在 gen 重写**之后**
    // 才读得到新内容、又绝不能 dependsOn(gen)（那会让闸恒绿）。Gradle 对「同一文件既是 A 的输出又是
    // B 的未声明输入」会在两者同一次调用时判 configuration 冲突；本任务无 outputs、每次真跑，
    // 少了这条 inputs 只丢 UP-TO-DATE 判据（本来就没有），换来 gen + check 同调用可跑。
    // 无 outputs ⇒ 每次 check 都真跑（秒级），不吃 UP-TO-DATE。
    doFirst {
        if (py == null) throw GradleException("checkAbiCompatTsv: $eratwPythonMissingHint")
    }
}

// 挂闸：`tasks.matching{}.configureEach` 而不是 `named("check")` —— 后者在任务缺失时配置期就炸，
// 而本脚本有 `-PeratwSkipAssets` 之类会改变任务图的开关。
tasks.matching { it.name == "check" }.configureEach { dependsOn(checkAbiCompatTsv) }

// ---------------------------------------------------------------------------
// PK-3：Rust manifest 新鲜度/对账闸（轻量独立入口）
//
// 判据本体 = devtools/rust_manifest_freshness.py：读 Rust 侧 manifest.txt 的 corpus-root /
// source 逐文件 sha / corpus-patches-digest / corpus-patch 留痕 / artifact 自证，替代旧 CMP-66
// 口径。stageGameAssets 任务执行体内部调的是**同一个脚本**（buildSrc StageGameAssetsTask），
// 本任务只提供「不跑整段 staging、秒级直跑闸」的入口，供取证 / CI / 手动对账。
// 用法：./gradlew --configure-on-demand :app:checkRustManifestFreshness [-PeratwErbcDir=<erbc.v1 父目录>]
//       [-PeratwErbcCorpusRoot=<本机 ERB 根>] [-PeratwForeignCorpus=1]
// ---------------------------------------------------------------------------
tasks.register<Exec>("checkRustManifestFreshness") {
    group = "eratw"
    description = "Rust manifest.txt 新鲜度/对账闸（corpus-root/source/digest/补丁留痕/artifact）"
    executable = eratwPython ?: "python"
    val erbcDir = bundledErbcDir
    val manifestFile = erbcDir?.let { File(it, "manifest.txt") }
    // 必须绝对路径：Exec 工作目录是 :app projectDir（eratw-android/app），相对路径会被
    // 解析成 app/devtools/... 而找不到脚本。
    val gateScript = File(engineHome, "devtools/rust_manifest_freshness.py").takeIf { it.isFile }
        ?: rootProject.file("devtools/rust_manifest_freshness.py")
    val patchesDir = File(engineHome, "devtools/corpus-patches").takeIf { it.isDirectory }
        ?: rootProject.file("devtools/corpus-patches")
    val foreignCorpus = providers.gradleProperty("eratwForeignCorpus").orNull
        ?.trim()?.lowercase() in setOf("1", "true")
    args = buildList {
        add(gateScript.absolutePath)
        if (erbcDir != null) {
            addAll(listOf("--manifest", File(erbcDir, "manifest.txt").absolutePath, "--erbc-dir", erbcDir.absolutePath))
        }
        addAll(listOf("--patches-dir", patchesDir.absolutePath, "--repo-root", engineHome.absolutePath))
        if (foreignCorpus) add("--foreign-corpus")
    }
    doFirst {
        if (eratwPython == null) throw GradleException("checkRustManifestFreshness: $eratwPythonMissingHint")
        if (!gateScript.isFile) {
            throw GradleException("checkRustManifestFreshness: 缺闸脚本：${gateScript.absolutePath}")
        }
        if (erbcDir == null) {
            throw GradleException(
                "checkRustManifestFreshness: 未解析到 erbc.v1 目录（先跑 :app:rustccCompileErbc，" +
                    "或用 -PeratwErbcDir=<erbc.v1 父目录> 指定；-PeratwSkipAssets=1 时随包口径关闭）",
            )
        }
        if (manifestFile == null || !manifestFile.isFile) {
            throw GradleException("checkRustManifestFreshness: 缺 manifest.txt：${manifestFile?.absolutePath}")
        }
    }
}
