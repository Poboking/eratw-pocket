import com.eratw.port.buildlogic.GenerateModRegistryTask

plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Mod 框架运行时（宿主机层 + 载体注册表合流；纯 kotlin.jvm，不依赖 Android SDK / :platform）。
//
// 双仓形态（公开仓）：引擎面（core-vm / core-platform / mod-api / samples/*）在子模块 Kotera，
// 以坐标 + composite 替换接入（见 settings.gradle.kts）；载体源码目录按子模块目录定位。
// 本仓同级没有 Kotera 时，只有开了 `-PmodSamples=1` 才会因找不到载体目录而失败 ——
// 缺省档（内置包不进 APK）不碰引擎仓目录。
kotlin {
    jvmToolchain(libs.versions.jvmTarget.get().toInt())
}

/** 引擎子模块位置（本仓内 Kotera/）。仅 `-PmodSamples=1` 档会真正用到。 */
val engineHome: File = File(rootProject.projectDir, "Kotera")

/** `-PmodSamples` 缺省关（内置包不随包）；只认 1/0、true/false、on/off，写错当场失败。 */
val modSamples: Boolean =
    when (val raw = (providers.gradleProperty("modSamples").orNull ?: providers.gradleProperty("himeraSamples").orNull)?.trim()?.lowercase()) {
        null, "", "0", "false", "off", "no" -> false
        "1", "true", "on", "yes" -> true
        else -> throw GradleException("-PmodSamples 只认 1/0（true/false），实际给的是「$raw」")
    }

/**
 * 内置载体清单 —— 显式、手写、只此一份。
 * 漂移闸 = ModArchitectureTest：本清单与引擎仓 `samples/` 下实际声明了 `@ModCarrier` 的模块必须双向相等。
 * `:samples:template` 刻意永不入清单：它是给人抄的骨架，不是要装进 APK 的 mod。
 */
val modCarriers: List<String> = listOf(
    ":samples:family",
    ":samples:memory",
    ":samples:livingworld",
)

/** 本次构建真正挂进运行时的载体：`-PmodSamples` 关时为空表（release / debug 都不含样例类）。 */
val activeCarriers: List<String> = if (modSamples) modCarriers else emptyList()

/** 载体模块目录（引擎子模块侧）。路径 = 工程内路径去掉前导 `:`，如 `:samples:family` → `Kotera/samples/family`。 */
val carrierDirs: List<File> = activeCarriers.map { path ->
    val dir = File(engineHome, path.removePrefix(":").replace(':', '/'))
    if (!dir.resolve("build.gradle.kts").isFile) {
        throw GradleException("modCarriers 里的 $path 在引擎子模块找不到（期望目录：$dir）：请先初始化引擎子模块（git submodule update --init --recursive）")
    }
    dir
}

dependencies {
    // 下沉文件用到 core 的类型（ModRuntimeHost 等）；api 因为它出现在公开签名上。
    api("com.kotera.port:core-vm")
    // 载体必须在运行期可见（生成的注册表直接引用它的声明 object）；刻意用 implementation。
    carrierDirs.forEach { dir -> implementation("com.kotera.port:samples-${dir.name}") }
    implementation("com.kotera.port:core-platform")
    // 单测与 :app / :platform 同口径：JUnit4。
    testImplementation(libs.junit4)
    testImplementation(kotlin("test"))
}

// 架构闸要读「本次构建用的是哪一档」：命令行 -D 只进 Gradle 进程，需显式转发给 test worker。
tasks.withType<Test>().configureEach {
    systemProperty("modSamples", modSamples.toString())
    systemProperty("himeraSamples", modSamples.toString())
}

val modRegistryOutput = layout.buildDirectory.dir("generated/modRegistry/kotlin")

val scriptSamples = modSamples
val scriptCarriers = modCarriers
val generateModRegistry = tasks.register<GenerateModRegistryTask>("generateModRegistry") {
    group = "build"
    description = "Scan @ModCarrier declarations across the explicit carrier manifest and generate ModRegistry.kt"
    val sourceDirs = objects.listProperty(File::class.java).empty()
    carrierDirs.forEach { dir ->
        val existing = listOf("src/main/kotlin", "src/jvmMain/kotlin", "src/commonMain/kotlin")
            .map { dir.resolve(it) }
            .filter { it.isDirectory }
        if (existing.isEmpty()) {
            throw GradleException(
                "载体模块 $dir 下找不到 src/main/kotlin、src/jvmMain/kotlin 或 src/commonMain/kotlin。" +
                    "内置 MOD 载体表不许静默生成空表——搬源集后请同步本候选链。",
            )
        }
        existing.forEach { sourceDirs.add(it) }
    }
    carrierSourceDirs.set(sourceDirs)
    modSamples.set(scriptSamples)
    modCarriersList.set(scriptCarriers.joinToString(","))
    outputDir.set(modRegistryOutput)
}

kotlin.sourceSets.named("main") {
    kotlin.srcDir(generateModRegistry)
}

tasks.named("compileKotlin") {
    dependsOn(generateModRegistry)
}
