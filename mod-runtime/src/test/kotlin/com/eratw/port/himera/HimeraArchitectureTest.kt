package com.eratw.port.himera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Himera Mod Framework 架构闸（HIMERA-W1 H3/H4，2026-12-07；公开双仓形态适配）。
 *
 * 三件事，全在同一处：
 *
 * 1. **依赖方向**：`settings.gradle.kts` + 各模块 `build.gradle.kts` 里的 `project(":…")` 依赖
 *    （壳层仓里引擎面走 `com.kotera.port:<名>` 坐标，本闸把坐标折回同名模块一起判）
 *    按配置拆开后逐条比对白名单。以前这些纪律只写在构建脚本的注释里 —— 注释管不住人，
 *    也管不住 agent；
 * 2. **源码边界**：作者面（`himera-api` 与 `samples/`）的 main 源集不得出现 `android.` 或
 *    `com.kotera.port.core.` 的 import（作者只依赖作者面，引擎内部不进作者编译面）；
 * 3. **载体清单漂移**：`himera-runtime` 的显式 `himeraCarriers` 与引擎仓 `samples/` 下真正声明了
 *    `@ModCarrier` 的模块必须双向相等 —— 漏登记 = 载体静默不生效，多登记 = 指向不存在的
 *    载体或把模板当产品。缺省档（无 `-PhimeraSamples`）生成的注册表必须是空表。
 *
 * ## 与契约 §2 的两处偏离（写在闸里，不写在人脑子里）
 *
 * CONTRACT-HIMERA-W1 §2 把第 2、5 条写成「`himera-runtime` 只依赖 `himera-api`
 * （`core-vm` 只许 test）」和「**任何**模块 main 不得 import `com.kotera.port.core.*`」。
 * 落地时这两条与代码事实冲突：宿主机层的 76 个文件里，`ModRuntimeHost` / `SaveDiagnostics`
 * 这类类型的**定义**就在 `core-vm`（9 个文件直接 import core），宿主是引擎的消费方而不是
 * 作者面。把宿主抬到 `core-vm` 之上是一次独立的模块手术，不属于「改名 + 立闸」这一刀。
 * 故本闸钉的是**能证伪的版本**：
 *
 * - §2-2 改为「`himera-runtime` 的 main 依赖闭包 ⊆ {`core-vm`, `himera-api`, `render-api`}
 *   ∪ 载体清单里的 `samples/` 下的样例模块」，并**禁**它碰 app / platform / render / render-canvas / tools；
 * - §2-5 改为「作者面（`himera-api` + `samples/`）main 不得 import `com.kotera.port.core.`」，
 *   宿主侧 9 处 core import 属在册事实，不在本闸管辖（它本来就是引擎消费方）。
 *
 * 两处收窄都写进 BOARD 的收口回执。要恢复契约原字面，须先把宿主层从 `core-vm` 的
 * 类型上摘下来 —— 那是另一条 lane，不是这条闸能顺手吃掉的。
 *
 * ## 子模块形态（公开仓）
 *
 * 壳层（本仓 eratw-pocket）与引擎（Kotera）分仓后，作者面与样例模块住在引擎子模块 Kotera/。
 * 引擎根优先按 `<本仓>/Kotera` 定位（兼容旧的同级检出 `../Kotera`）；缺引擎检出时本闸
 * 整体按假设跳过（公开 CI 的口径：单仓检出只跑壳层自身的闸）。
 */
class HimeraArchitectureTest {

    // ---------------------------------------------------------------- 0. 定位与解析

    /** 壳层工程根：settings.gradle.kts + himera-runtime/ 同现的目录。 */
    private val projectDir: File = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
        .firstOrNull { File(it, "settings.gradle.kts").isFile && File(it, "mod-runtime").isDirectory }
        ?: error("找不到含 settings.gradle.kts 与 himera-runtime/ 的工程根（cwd=${System.getProperty("user.dir")}）")

    /** 引擎根：优先子模块 `<本仓>/Kotera`，其次旧的同级检出 `../Kotera`，以 settings.gradle.kts + himera-api/ 认根。 */
    private val engineDir: File? = listOf(
        File(projectDir, "Kotera"),
        // 兼容旧的双仓同级检出（CI 不再使用该形态）。
        File(projectDir.parentFile, "Kotera"),
        // 单仓（monorepo）布局兜底：引擎面与本仓同根时也认。
        projectDir,
    ).firstOrNull { File(it, "settings.gradle.kts").isFile && File(it, "himera-api").isDirectory }

    /** 缺引擎 ⇒ 跨仓条目按假设跳过（壳层自身条目照跑）。 */
    private fun requireEngine() = assumeTrue(
        "未检出引擎子模块 Kotera/（先 git submodule update --init --recursive），跨仓架构条目跳过",
        engineDir != null,
    )

    /** 依赖配置名 → 该配置下点名的模块路径；`com.kotera.port:<artifact>` 坐标折回 `:<artifact>` 形态。 */
    private fun moduleDeps(moduleDir: File): Map<String, List<String>> {
        val script = File(moduleDir, "build.gradle.kts")
        assertTrue("缺构建脚本：$script", script.isFile)
        val pattern = Regex(
            """^\s*(api|implementation|compileOnly|runtimeOnly|testImplementation|testCompileOnly|testRuntimeOnly|androidTestImplementation)\s*\(\s*(?:project\("([^"]+)"\)|"com\.(?:eratw|kotera)\.port:([^"]+)")""",
        )
        val result = linkedMapOf<String, MutableList<String>>()
        script.readLines()
            .map { line -> line.substringBefore("//") }
            .forEach { line ->
                val match = pattern.find(line) ?: return@forEach
                val artifact = match.groupValues[3]
                // 坐标折回工程内路径形态；samples-* 折回 :samples:<名>（与 monorepo 同形）
                val path = match.groupValues[2].ifEmpty {
                    if (artifact.startsWith("samples-")) ":samples:${artifact.removePrefix("samples-")}" else ":$artifact"
                }
                result.getOrPut(match.groupValues[1]) { mutableListOf() } += path
            }
        return result
    }

    private fun mainDeps(moduleDir: File): Set<String> =
        moduleDeps(moduleDir)
            .filterKeys { it in setOf("api", "implementation", "compileOnly", "runtimeOnly") }
            .values.flatten().toSet()

    private fun testDeps(moduleDir: File): Set<String> =
        moduleDeps(moduleDir)
            .filterKeys { it.startsWith("test") || it.startsWith("androidTest") }
            .values.flatten().toSet()

    /** 壳层仓 include 集。 */
    private fun includes(): Set<String> =
        Regex("""include\("(:[^"]+)"\)""")
            .findAll(File(projectDir, "settings.gradle.kts").readText())
            .map { it.groupValues[1] }
            .toSet()

    /** 引擎仓 include 集（缺检出 = 空表；用到它的条目都先 requireEngine）。 */
    private fun engineIncludes(): Set<String> = engineDir?.let { root ->
        Regex("""include\("(:[^"]+)"\)""")
            .findAll(File(root, "settings.gradle.kts").readText())
            .map { it.groupValues[1] }
            .toSet()
    } ?: emptySet()

    private fun shellModule(name: String): File = File(projectDir, name.removePrefix(":").replace(':', '/'))

    /** 引擎仓模块目录（`:core-vm` / `:samples:family` / `:tools:modgen` 形态）。 */
    private fun engineModule(name: String): File =
        File(engineDir ?: projectDir, name.removePrefix(":").replace(':', '/'))

    /** 两仓合并的「工程内路径 → 目录」视图（同名时壳层优先，跨仓重名由白名单条目自证）。 */
    private fun module(name: String): File {
        val shell = shellModule(name)
        if (File(shell, "build.gradle.kts").isFile) return shell
        return engineModule(name)
    }

    private fun mainSources(dir: File): List<File> =
        File(dir, "src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    private fun importsOf(file: File): List<String> =
        file.readLines().asSequence()
            .map { it.trim() }
            .filter { it.startsWith("import ") }
            .map { it.removePrefix("import ").trim() }
            .toList()

    /** 引擎仓 `samples/` 下真正声明了载体（独占一行的 `@ModCarrier`）的模块路径，按名字排序。 */
    private fun declaredCarrierModules(): Set<String> {
        val samplesDir = File(engineDir ?: projectDir, "samples")
        if (!samplesDir.isDirectory) return emptySet()
        return samplesDir.listFiles().orEmpty()
            .filter { it.isDirectory && File(it, "build.gradle.kts").isFile }
            .filter { dir ->
                File(dir, "src/main/kotlin").walkTopDown()
                    .filter { it.isFile && it.extension == "kt" }
                    .any { file -> file.readLines().any { line -> line.trim() == "@ModCarrier" } }
            }
            .map { ":samples:${it.name}" }
            .toSet()
    }

    /**
     * `mod-runtime` 里显式写死的载体清单（`val modCarriers: List<String> = listOf(...)` 的字符串项）。
     *
     * 先剥 `//` 行注释再匹配：清单是靠**注释掉一行**来临时减载体的，注释里的路径不算登记
     * （这条是 2026-12-07 反向证明时踩出来的 —— 不剥注释，注释掉 memory 后清单仍被读成三条，
     * 漂移闸假绿）。
     */
    private fun manifestCarriers(): List<String> {
        val lines = File(shellModule(":mod-runtime"), "build.gradle.kts").readLines()
            .map { it.substringBefore("//") }
        val start = lines.indexOfFirst { it.contains("val modCarriers") || it.contains("val himeraCarriers") }
        assertTrue("mod-runtime/build.gradle.kts 里找不到 val modCarriers 清单", start >= 0)
        val block = lines.drop(start).takeWhile { !it.trim().startsWith(")") }.joinToString("\n")
        return Regex(""":([A-Za-z0-9_]+):([A-Za-z0-9_]+)""")
            .findAll(block)
            .map { ":${it.groupValues[1]}:${it.groupValues[2]}" }
            .toList()
    }

    // ---------------------------------------------------------------- 1. Himera 模块图

    /**
     * 模块图漂移：两仓 settings.gradle.kts 里的 Himera 面必须**恰好**是这张表。
     *
     * 这条同时钉住两件事：① 8 → 3 + samples 的重整不能被悄悄改回去（有人加一行
     * `include(":mod-xxx")` 就直接红）；② 新增样例必须显式登记在本表，不能靠目录出现即生效。
     */
    @Test
    fun `himera module graph matches the declared shape`() {
        requireEngine()
        val shellExpected = setOf(":mod-runtime")
        val shellActual = includes()
            .filter { it.startsWith(":himera") || it.startsWith(":samples") || it == ":mod-runtime" }
            .toSet()
        assertEquals("壳层仓的 Himera 面与声明不符（settings.gradle.kts 的 include）", shellExpected, shellActual)

        val engineExpected = setOf(
            ":himera-api",
            ":himera-testing",
            ":samples:family",
            ":samples:memory",
            ":samples:livingworld",
            ":samples:template",
        )
        val engineActual = engineIncludes().filter { it.startsWith(":himera") || it.startsWith(":samples") }.toSet()
        assertEquals("引擎仓的 Himera 面与声明不符（settings.gradle.kts 的 include）", engineExpected, engineActual)

        val legacy = (includes() + engineIncludes()).filter { it.startsWith(":mod-") && it != ":mod-runtime" }
        assertTrue("settings.gradle.kts 仍 include 旧模块：$legacy（HIMERA-W1 已 8 → 3 + samples）", legacy.isEmpty())

        // 只钉搬迁前那 8 个模块目录；作者用 `new-mod` 就地生成的 `mod-<名字>` 是合法工作区状态，
        // 它不进载体清单就不会进包（由上面那条漂移闸兜住）。
        val legacyDirs = setOf("mod-api", "mod-host", "mod-registry", "mod-testing", "mod-family", "mod-memory", "mod-livingworld", "mod-template")
        listOf(projectDir, engineDir ?: projectDir).forEach { root ->
            val strayDirs = root.listFiles().orEmpty()
                .filter { it.isDirectory && it.name in legacyDirs }
                .map { it.name }
            assertTrue("${root.name} 根下仍有搬迁前的模块目录：$strayDirs", strayDirs.isEmpty())
        }
    }

    // ---------------------------------------------------------------- 2. 六条依赖方向

    /**
     * 规则 1：`himera-api` 只许依赖 `render-api`（作者面要见到 `RenderDecl` 这类渲染模型值类型），
     * 且 `render-api` 自身 main 零模块依赖 —— 豁免不能变成一条链。
     */
    @Test
    fun `himera-api only depends on the zero-dependency render value types`() {
        requireEngine()
        assertEquals(
            "himera-api 的 main 依赖只允许 :render-api（作者面渲染声明类型）",
            setOf(":render-api"),
            mainDeps(engineModule(":himera-api")),
        )
        assertEquals("render-api 必须保持零模块依赖，否则 himera-api 的豁免变成了传递依赖后门", emptySet<String>(), mainDeps(engineModule(":render-api")))
    }

    /**
     * 规则 2：`himera-runtime` 的 main 依赖闭包 ⊆ {core-vm, himera-api, render-api} ∪ 载体清单。
     * 禁的是**方向性错误**：宿主碰 UI（app / platform / render / render-canvas）、碰构建期工具、
     * 或悄悄挂一个不在清单里的样例。
     */
    @Test
    fun `himera-runtime never depends on ui or build tooling`() {
        val deps = mainDeps(shellModule(":mod-runtime"))
        val allowedFixed = setOf(":core-vm", ":core-platform", ":himera-api", ":render-api")
        val allowedCarriers = manifestCarriers().toSet()
        val illegal = deps - allowedFixed - allowedCarriers
        assertTrue("himera-runtime 出现非法 main 依赖：$illegal（宿主层不是 UI 层，也不是构建期工具）", illegal.isEmpty())
    }

    /**
     * 规则 3：引擎仓 `samples/` 下的样例模块的 main 只许 `himera-api`；test 面才允许
     * `himera-testing`、别的样例与引擎。业务样例一旦在 main 里吃引擎，作者写出来的 mod
     * 就会在真引擎上假绿（台架语义与生产分叉）。
     */
    @Test
    fun `samples only touch the author face in main`() {
        requireEngine()
        File(engineDir, "samples").listFiles().orEmpty()
            .filter { it.isDirectory && File(it, "build.gradle.kts").isFile }
            .forEach { dir ->
                val main = mainDeps(dir)
                assertTrue(
                    "samples/${dir.name} 的 main 依赖越界：$main（只许 :himera-api）",
                    main.all { it == ":himera-api" },
                )
                val test = testDeps(dir)
                val allowed = setOf(":himera-testing", ":core-vm", ":himera-api", ":samples:family", ":samples:memory", ":samples:livingworld", ":samples:template")
                assertTrue("samples/${dir.name} 的 test 依赖越界：${test - allowed}", (test - allowed).isEmpty())
            }
    }

    /**
     * 规则 4：`core-vm` 的 main 只许 `himera-api` + `render-api`（值类型），test 面才许 `himera-testing`。
     * 反向（作者面 -> 引擎）由规则 1/3 与源码边界管，这里钉的是引擎 -> 作者面只有一个口。
     */
    @Test
    fun `core-vm reaches the author face only through himera-api`() {
        requireEngine()
        assertEquals(
            "core-vm 的 main 依赖只允许 :himera-api、:render-api 与 :core-platform",
            setOf(":himera-api", ":render-api", ":core-platform"),
            mainDeps(engineModule(":core-vm")),
        )
        val test = testDeps(engineModule(":core-vm"))
        assertTrue("core-vm 的 test 面允许 :himera-testing，实际缺：$test", test.contains(":himera-testing"))
        assertFalse("core-vm 不得在 main 里挂 :himera-testing", mainDeps(engineModule(":core-vm")).contains(":himera-testing"))
    }

    /** 规则 5：作者面（`himera-api` + 引擎仓 `samples/` 下的样例模块）的 main 源集不得 import 引擎内部。 */
    @Test
    fun `author face never imports engine internals`() {
        requireEngine()
        val offenders = mutableListOf<String>()
        (listOf(engineModule(":himera-api")) + File(engineDir, "samples").listFiles().orEmpty().filter { it.isDirectory })
            .forEach { dir ->
                mainSources(dir).forEach { file ->
                    importsOf(file).filter { it.startsWith("com.kotera.port.core.") || it.startsWith("com.eratw.port.android.") }
                        .forEach { imp -> offenders += "${file.relativeTo(engineDir ?: projectDir).invariantSeparatorsPath} -> $imp" }
                }
            }
        assertTrue("作者面 main 源集出现引擎/宿主 import：$offenders", offenders.isEmpty())
    }

    /** 规则 6：非 Android 模块的 main 源集不得 import `android.*`（`androidx` 只留 JVM 产物那一族）。 */
    @Test
    fun `pure jvm modules never import android`() {
        val androidModules = setOf(":app", ":platform-android", ":render-canvas")
        val jvmModules = (includes() + engineIncludes()) - androidModules
        val offenders = mutableListOf<String>()
        jvmModules.map { module(it) to it }.filter { it.first.isDirectory }.forEach { (dir, name) ->
            mainSources(dir).forEach { file ->
                importsOf(file)
                    .filter { imp ->
                        imp.startsWith("android.") ||
                            (imp.startsWith("androidx.") && !isJvmArtifactFamily(imp, name))
                    }
                    .forEach { imp -> offenders += "${name}:${file.name} -> $imp" }
            }
        }
        assertTrue("纯 JVM 模块出现 android import：$offenders", offenders.isEmpty())
    }

    /**
     * `androidx` 里少数包是**纯 JVM 产物**（`androidx.sqlite` 驱动族：桌面宿主与 vmdbg 注入
     * `BundledSQLiteDriver` 跑同一套 DAO；`:sqlite-adapter` 整个模块就是它的适配层）。
     * 它们不拉 Android SDK，也不进 `:app` 以外的编译面。除此之外一律算越界。
     */
    private fun isJvmArtifactFamily(importPath: String, moduleName: String): Boolean =
        importPath.startsWith("androidx.sqlite.") &&
            moduleName in setOf(":sqlite-adapter", ":desktop", ":tools:vmdbg")

    // ---------------------------------------------------------------- 3. 载体清单漂移

    /**
     * 清单漂移（双向）+ 缺省空表：
     *
     * - 清单里每一条都必须对应引擎仓 `samples/` 下真实存在的模块，且真的声明了 `@ModCarrier`；
     * - `samples/` 下每个声明了 `@ModCarrier` 的模块都必须在清单里（模板除外，它是骨架）；
     * - 清单里的样例不得出现在 `himera-runtime` 之外任何模块的 main 配置里 —— 那等于让样例
     *   绕过清单进生产路径（构建期工具 `:tools:modgen` 是唯一在册例外：它要读声明对象产资产）。
     */
    @Test
    fun `carrier manifest matches declared carriers and never leaks into production main`() {
        requireEngine()
        val manifest = manifestCarriers()
        val declared = declaredCarrierModules()
        val template = ":samples:template"

        assertEquals("载体清单有重复项：$manifest", manifest.size, manifest.toSet().size)
        assertEquals(
            "载体清单与 samples 里实际声明 @ModCarrier 的模块不相等（漏登记 = 静默不生效，多登记 = 指向空）",
            declared - template,
            manifest.toSet(),
        )
        manifest.forEach { path ->
            assertTrue("清单里的 $path 没有 include 进引擎仓 settings.gradle.kts", engineIncludes().contains(path))
            assertTrue("清单里的 $path 目录不存在", engineModule(path).isDirectory)
        }
        assertFalse("模板永远不进载体清单（它是给人抄的骨架）", manifest.contains(template))

        val allowed = setOf(":mod-runtime", ":tools:modgen", ":tools:modgen-accessors")
        val leaks = mutableListOf<String>()
        ((includes() + engineIncludes()) - allowed).forEach { name ->
            val dir = module(name)
            if (!dir.isDirectory) return@forEach
            mainDeps(dir).filter { it.startsWith(":samples:") }.forEach { dep ->
                leaks += "$name 的 main 依赖 $dep"
            }
        }
        assertTrue("样例模块绕过了载体清单直接进生产 main：$leaks", leaks.isEmpty())
    }

    /**
     * 缺省档（无 `-PhimeraSamples`）生成的注册表必须是空表。
     *
     * 读的是**构建产物**而不是清单常量：这条断言的是「生成器真的照清单走」，
     * 而不是「清单常量写着空」—— 两者在 2026-12-03 那次 UP-TO-DATE 误判里恰好分叉过。
     */
    @Test
    fun `default build generates an empty carrier registry`() {
        val generated = File(shellModule(":mod-runtime"), "build/generated/modRegistry/kotlin/com/eratw/port/modapi/registry/ModRegistry.kt")
        assertTrue("缺省档没有生成 ModRegistry.kt：$generated（先跑 :himera-runtime:generateModRegistry）", generated.isFile)
        val text = generated.readText()
        val samplesFlagOn = System.getProperty("himeraSamples")?.trim()?.lowercase() in setOf("1", "true", "on", "yes")
        if (samplesFlagOn) return
        assertTrue(
            "缺省档生成了非空载体表 —— 内置包会静默回流进 APK：\n${text.take(800)}",
            text.contains("val carriers: List<ModCarrierDeclaration> = emptyList()"),
        )
    }
}
