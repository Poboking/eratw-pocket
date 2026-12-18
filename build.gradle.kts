import com.eratw.port.buildlogic.DiffGateInput
import com.eratw.port.buildlogic.collectChangedSourceFiles
import com.eratw.port.buildlogic.runDetektDiffGate
import io.gitlab.arturbosch.detekt.Detekt
import io.gitlab.arturbosch.detekt.DetektCreateBaselineTask

// 根构建脚本：仅做插件版本声明与全模块公共配置
//
// 插件版本一律走 gradle/libs.versions.toml（A-5 版本目录），本脚本不再出现字面版本。
// AGP 9.5.3 配 Gradle 9.6.0（本仓 wrapper 正是该版本；值在 catalog 的 versions.agp）；
// 升 AGP 前先看 wrapper 与 .tooling 固定工具链纪律，不夹带版本面漂移。
plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    // 内核 KMP 化（2026-12-11）：内核模块一律走 multiplatform，壳层仍走 kotlin.jvm。
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.android) apply false
    // 壳层 Compose（2026-10-23）：编译器插件版本必须与 Kotlin 同版（catalog 里同 ref）。
    alias(libs.plugins.kotlin.compose) apply false
    // 壳层预览（uipreview 的 Compose Desktop 渲染口，2026-11-11）
    alias(libs.plugins.compose.multiplatform) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    // A-6 质量闸：detekt 只应用在根工程，`gradlew detekt` 单任务扫全仓，
    // 扫描面由下面的 detektSourceDirs 收集，不需要动任何子模块构建脚本。
    alias(libs.plugins.detekt)
}

allprojects {
    group = "com.eratw.port"
    version = "0.1.0-SNAPSHOT"
}

// A-6 detekt 扫描面：全部子模块的 main + test Kotlin 目录。
// 取 main + test 两面的依据：闸门改增量口径后，历史存量只登记不拦人，两面对闸门成本同为零；
// 而测试代码里的空 catch 与泛型异常捕获同样会进仓库，没有理由只闸 main。
// 这里只读各子项目的路径做文件收集，不触发子项目配置；新增模块自动纳入。
// KMP 步 1 物理切换后 core-vm 走 src/jvmMain + src/jvmTest（只声明 jvm target），
// 故把这四个 KMP 目录并列加入；不存在的目录由 files() 忽略，普通 JVM/Android 模块仍命中 main/test。
val detektSourceDirs = files(
    subprojects.flatMap { sub ->
        // KMP 布局（core-platform / core-vm 等已切换模块）：commonMain/jvmMain/commonTest/jvmTest
        // 四类目录一并纳入，否则该模块在全仓审计档（-PdetektFull=true）与增量闸面整体消失、静默不扫。
        // 不存在的目录由 files() 忽略，普通 JVM/Android 模块仍命中 main/test。
        listOf(
            "src/main/kotlin", "src/main/java", "src/test/kotlin", "src/test/java",
            "src/commonMain/kotlin", "src/commonMain/java", "src/jvmMain/kotlin", "src/jvmMain/java",
            "src/commonTest/kotlin", "src/commonTest/java", "src/jvmTest/kotlin", "src/jvmTest/java",
        ).map { sub.file(it) }
    }
)

// detekt 面（2026-11-28 改增量闸）：不再用 baseline.xml 抑制存量 —— 那份 9,604 行是静态墓碑，
// 签名一漂移就失配成假红，各 lane 只能继续追加。
// 现在判据换成 git diff：常规 `gradlew detekt` 的扫描面本身就是本次改动面（秒级、不刷屏），
// 末尾的闸门只对「本次 diff 触碰到的行」判红；要全仓存量读数时显式 `-PdetektFull=true`
// （全仓一遍 5–6 分钟，且会刷出 9,600 条存量 finding —— 这是审计跑，不是日常跑）。
// 判据实现见 buildSrc 的 DetektDiffGate.kt；口径切换记在 AGENTS.md §5 与 BOARD 质量债条。
detekt {
    buildUponDefaultConfig = true
    parallel = true
    config.setFrom(files("$rootDir/config/detekt/detekt.yml"))
    ignoreFailures = true // 违例判红交给增量闸，原始扫描本身不拦构建
}

val detektDiffBase = (project.findProperty("detektDiffBase") as String?) ?: "origin/main"
val detektDiffDeclarationSpan = (project.findProperty("detektDiffDeclarationSpan") as String?)?.toBoolean() ?: false
val detektFullScan = (project.findProperty("detektFull") as String?)?.toBoolean() ?: false
val detektGitPath = project.findProperty("detektGit") as String?

// 日常扫描面 = 本次 diff 触碰到的源文件（含未跟踪新文件）。空改动面时 detekt 判 NO-SOURCE
// 直接跳过，闸门也就不判红 —— 没有 diff 就没有增量可言。
val detektScanSources = if (detektFullScan) {
    detektSourceDirs
} else {
    files(provider { collectChangedSourceFiles(rootDir, detektDiffBase, detektGitPath, logger) })
}

tasks.withType<Detekt>().configureEach {
    setSource(detektScanSources.asFileTree)
}

// baseline 已退休：留着这个任务只会让人把债重新写回一个静态文件。
tasks.named<DetektCreateBaselineTask>("detektBaseline") {
    setSource(detektSourceDirs.asFileTree)
    enabled = false
}

tasks.named<Detekt>("detekt") {
    // 增量闸的判据是工作树 diff，Gradle 的输入指纹看不见它：必须每次真跑。
    // 否则源码没变就 UP-TO-DATE，闸门被静默跳过（本仓历史上吃过「BUILD SUCCESSFUL 但没跑」的亏）。
    outputs.upToDateWhen { false }
    // 报告要挂在任务上而不是 detekt{} 扩展上：扩展里的 outputLocation 对 detekt 任务无效（1.23.8 行为）。
    reports {
        xml {
            required.set(true)
            outputLocation.set(layout.buildDirectory.file("reports/detekt/detekt.xml"))
        }
        html.required.set(false)
        sarif.required.set(false)
        txt.required.set(false)
        md.required.set(false)
    }
    doLast {
        runDetektDiffGate(
            DiffGateInput(
                repoRoot = rootDir,
                reportXml = layout.buildDirectory.file("reports/detekt/detekt.xml").get().asFile,
                reportTarget = layout.buildDirectory.file("reports/detekt/diff-gate.md").get().asFile,
                baseRef = detektDiffBase,
                declarationSpan = detektDiffDeclarationSpan,
                logger = logger,
                gitPath = detektGitPath,
                fullScan = detektFullScan,
            )
        )
    }
}

// ---------------------------------------------------------------------------
// 公开仓档位：壳层仓独立检出时的用例范围
//
// 下面这批用例断言的是**单仓检出的目录形状**——app 与 core-vm / render / himera-api
// 同级、夹具树在仓根 fixtures/ 下，靠 `../core-vm/src/main/kotlin/...` 这类相对路径
// 直接读引擎源码与夹具。壳层与引擎拆成两个仓后这些路径不成立，整类不生成；
// 引擎侧同名语义由 Kotera 自己的用例覆盖，这里不重复。
//
// 单仓检出（仓根下同时有 core-vm/ 与 fixtures/，即 app 与引擎同源）或加
// `-PeratwFullTests` 时照常生成、照常跑。
// ---------------------------------------------------------------------------
val monorepoLayout =
    file("core-vm/src/main/kotlin").isDirectory && file("fixtures").isDirectory
val layoutEvidenceTests = listOf(
    "com.eratw.port.android.BootUnpackWireTest",
    "com.eratw.port.android.BootViewMetricsWireTest",
    "com.eratw.port.android.CommandEndWaitWiringTest",
    "com.eratw.port.android.EraA2CharaTemplateTrackTest",
    "com.eratw.port.android.EraW1AssetOverlayWiringTest",
    "com.eratw.port.android.EraW1CharaLinkOrderTest",
    "com.eratw.port.android.GameHostFrameWireTest",
    "com.eratw.port.android.GameHostGenerationGateWireTest",
    "com.eratw.port.android.GameHostMeasureWireTest",
    "com.eratw.port.android.MetricsSingleSourceTest",
    "com.eratw.port.android.ModContextFaceGateTest",
    "com.eratw.port.android.ModCsvPlanWireTest",
    "com.eratw.port.android.ModDx3CharaTrackProbeTest",
    "com.eratw.port.android.ModImportAssetsTest",
    "com.eratw.port.android.ModSessionTeardownInventoryTest",
    "com.eratw.port.android.SaveCheckpointWiringTest",
)
if (!monorepoLayout && !providers.gradleProperty("eratwFullTests").isPresent) {
    subprojects {
        tasks.withType<Test>().configureEach {
            filter { layoutEvidenceTests.forEach { excludeTestsMatching(it) } }
        }
    }
}


