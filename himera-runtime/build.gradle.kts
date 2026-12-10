import com.eratw.port.buildlogic.GenerateModRegistryTask

plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Himera Mod Framework 运行时（HIMERA-W1：原宿主机层 + 载体注册表两个模块合流，2026-12-07）。
//
// 两件事本来就该同住：宿主机（ModStore / 三语文案 / zip 闸 / 诊断面）要装配内置载体，
// 而载体注册表（生成 `ModRegistry`）产出的正是宿主装载的清单。分开时装配方要同时依赖两个模块，
// 且「哪些模块算载体」靠目录名扫 —— 新增一个样例目录就静默变成玩家可见内置包。
//
// 铁律 4：本模块是 `kotlin.jvm` 纯 JVM —— 不依赖 Android SDK、不依赖 `:platform`
// （AGP 变体与纯 JVM 模块的消费面不兼容），且源码里 0 个 android 包 import。
// 包名沿用搬迁前的 `com.eratw.port.android` / `com.eratw.port.platform.storage` / `com.eratw.port.modhost`
// （路线 A：保包名平移），调用方 import 零变动。
//
// 依赖方向单向：:himera-runtime -> :core-vm（api，传递 :himera-api）；
// :platform 用 api 再导出本模块，原有「经 :platform 拿 ModStore」的模块继续无感。
// 六条依赖方向与载体清单漂移由 `HimeraArchitectureTest`（本模块 test 源集）钉死，不再靠注释。
//
// 双仓形态（公开仓）：引擎面（core-vm / himera-api / samples/*）在姊妹仓 Kotera，
// 以坐标 + composite 替换接入（见 settings.gradle.kts）；载体源码目录按同级检出定位。
// 本仓同级没有 Kotera 时，只有开了 `-PhimeraSamples=1` 才会因找不到载体目录而失败 ——
// 缺省档（内置包不进 APK）不碰引擎仓目录。
kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
}

/** 引擎子模块位置（本仓内 Kotera/）。仅 `-PhimeraSamples=1` 档会真正用到。 */
val engineHome: File = File(rootProject.projectDir, "Kotera")

/** `-PhimeraSamples` 缺省关（内置包不随包）；只认 1/0、true/false、on/off，写错当场失败。 */
val himeraSamples: Boolean =
    when (val raw = providers.gradleProperty("himeraSamples").orNull?.trim()?.lowercase()) {
        null, "", "0", "false", "off", "no" -> false
        "1", "true", "on", "yes" -> true
        else -> throw GradleException("-PhimeraSamples 只认 1/0（true/false），实际给的是「$raw」")
    }

/**
 * 内置载体清单 —— **显式、手写、只此一份**。
 *
 * 为什么不再按目录名扫（2026-12-07 HIMERA-W1 裁定）：目录扫描让「加一个目录」等价于
 * 「发布一个内置包」，而且目录扫描在 `samples/` 下没有意义；显式清单把发布决定从
 * 「文件系统事实」变回「人的决定」。漂移闸 = `HimeraArchitectureTest`：本清单与
 * 引擎仓 `samples/` 下实际声明了 `@ModCarrier` 的模块必须**双向相等**
 * （漏登记 ⇒ 载体静默不生效；多登记 ⇒ 指向不存在的载体或把模板当产品）。
 *
 * `:samples:template` 刻意永不入清单：它是给人抄的骨架，不是要装进 APK 的 mod。
 */
val himeraCarriers: List<String> = listOf(
    ":samples:family",
    ":samples:memory",
    ":samples:livingworld",
)

/** 本次构建真正挂进运行时的载体：`-PhimeraSamples` 关时为空表（release / debug 都不含样例类）。 */
val activeCarriers: List<String> = if (himeraSamples) himeraCarriers else emptyList()

/** 载体模块目录（引擎子模块侧）。路径 = 工程内路径去掉前导 `:`，如 `:samples:family` → `Kotera/samples/family`。 */
val carrierDirs: List<File> = activeCarriers.map { path ->
    val dir = File(engineHome, path.removePrefix(":").replace(':', '/'))
    if (!dir.resolve("build.gradle.kts").isFile) {
        throw GradleException("himeraCarriers 里的 $path 在引擎子模块找不到（期望目录：$dir）：请先初始化引擎子模块（git submodule update --init --recursive）")
    }
    dir
}

dependencies {
    // 下沉文件用到 core 的类型（ModRuntimeHost 等）；api 因为它出现在公开签名上。
    api("com.eratw.port:core-vm")
    // 载体必须在**运行期**可见（生成的注册表直接引用它的声明 object）。
    // 刻意用 implementation 而不是 api：生产面**编译期物理隔断** app 直接 import 业务载体具体类。
    // 需要看见声明类型的构建期工具（引擎仓 tools:modgen）自己点名依赖，白盒测试源集按需加 testImplementation。
    carrierDirs.forEach { dir -> implementation("com.eratw.port:samples-${dir.name}") }
    // 单测是 JUnit4（与 :app / :platform 同口径：ModStoreTest 用 TemporaryFolder）。
    // Gradle 的 Test 任务缺省即 JUnit4，故不必设 useJUnitPlatform。
    testImplementation(libs.junit4)
}

// 架构闸要读「本次构建用的是哪一档」：`-PhimeraSamples=1` 时生成的注册表非空是正确行为，
// 不能让 default-empty 那条断言把它判红。命令行 -D 只进 Gradle 进程，fork 出去的 test worker
// 读不到，必须显式转发（与 :himera-api 的 refreshApiSurface 同一形态）。
tasks.withType<Test>().configureEach {
    systemProperty("himeraSamples", himeraSamples.toString())
}

val modRegistryOutput = layout.buildDirectory.dir("generated/modRegistry/kotlin")

// 脚本 val 与任务属性同名（遮蔽规则）：进配置块前先把脚本侧的值中转成局部量，
// 否则 `himeraSamples.set(himeraSamples)` 右侧解析到任务自己的属性 = 循环解析。
val scriptSamples = himeraSamples
val scriptCarriers = himeraCarriers
val generateModRegistry = tasks.register<GenerateModRegistryTask>("generateModRegistry") {
    group = "build"
    description = "Scan @ModCarrier declarations across the explicit carrier manifest and generate ModRegistry.kt"
    // CC 版任务类（buildSrc GenerateModRegistryTask）：扫描/生成语义与原脚本版逐字一致，
    // 换成类字段是为了 configuration cache（脚本版 doLast 捕获 List<Project> 与脚本方法）。
    // 公开仓没有 `:samples:*` 工程（在引擎仓），故输入是引擎仓的载体目录。
    val sourceDirs = objects.listProperty(File::class.java).empty()
    carrierDirs.forEach { dir ->
        val sources = dir.resolve("src/main/kotlin")
        if (sources.isDirectory) {
            sourceDirs.add(sources)
        }
    }
    carrierSourceDirs.set(sourceDirs)
    himeraSamples.set(scriptSamples)
    himeraCarriersList.set(scriptCarriers.joinToString(","))
    outputDir.set(modRegistryOutput)
}

kotlin.sourceSets.named("main") {
    kotlin.srcDir(generateModRegistry)
}

tasks.named("compileKotlin") {
    dependsOn(generateModRegistry)
}

/**
 * 扫一个 main 源集目录，返回打了 `@ModCarrier` 的声明 object 的**全限定名**。
 *
 * 判据刻意极小：`@ModCarrier` 独占一行，紧跟的那个 `object <名字>` 就是载体声明对象，
 * 包名取同文件的 `package` 声明。不做语法分析 —— 需要的话（比如注解带参数、写在类上）
 * 应当先改契约，而不是让这里长大。
 */
private fun scanCarriers(sourceRoot: File): List<String> {
    if (!sourceRoot.isDirectory) return emptyList()
    val found = mutableListOf<String>()
    sourceRoot.walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .forEach { file ->
            val lines = file.readLines()
            val packageName = lines.firstOrNull { it.startsWith("package ") }?.removePrefix("package ")?.trim()
            if (packageName.isNullOrBlank()) return@forEach
            lines.forEachIndexed { index, line ->
                if (line.trim() != "@ModCarrier") return@forEachIndexed
                val next = lines.drop(index + 1).firstOrNull { it.isNotBlank() } ?: return@forEachIndexed
                val match = Regex("""^\s*(?:public\s+)?object\s+([A-Za-z][A-Za-z0-9_]*)""").find(next)
                    ?: error("${file.path}: @ModCarrier 后面必须是 object 声明，实际是「${next.trim()}」")
                found += "$packageName.${match.groupValues[1]}"
            }
        }
    return found.sorted()
}
