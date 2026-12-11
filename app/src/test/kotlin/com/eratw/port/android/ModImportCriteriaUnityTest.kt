package com.eratw.port.android

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E3 语义去重的**结构闸**（BOARD「E3 语义去重」）：包身份 / 同名冲突 / 扩展名白名单三组判据，
 * 全仓只许有一份实现。
 *
 * 判据三条（与派工口径逐条对应）：
 * 1. **任一副本漂移即红**：预览与导入必须调用同一实现（[ModPackageIds] /
 *    `ModImportMediaAssets` 的判据函数），旧的两份私有副本（`MediaManifestScan`、
 *    `digestPrefixHex`、`RESOURCE_EXTENSIONS`）不许回来；行为对拍仍由
 *    `ModImportPreviewParityTest`（逐扩展名 / 逐 id）与 21 场景
 *    `ModImportBehaviorParityTest` 钉住——本类只钉「实现只有一份」，不替代行为判据。
 * 2. **不许出现第三份**：全仓 `src/main` 里，这三组判据的声明只许出现在点名的真源文件。
 * 3. **身份是名字集合**：重复名不派生第二个身份（`forSourceNames` 的唯一实现语义）。
 *
 * ## 构建期工具 `tools/modgen` 的那一份为什么不删
 *
 * `PackLimits.kt` / `ModResourceLimits.kt` / `ModStringLimits.kt` 三处 KDoc 记的是同一裁定：
 * `:tools:modgen` 是构建期工具，**不依赖运行期实现**（避免方向闸倒过来），所以对运行期常量
 * 一律「构建期副本 + 文本哨兵」。本类延续这个做法：modgen 的旁挂资源白名单必须与真源**逐值
 * 相等**，否则红——漂移照样抓得住，但不去破那条既有的依赖方向。要改成真依赖需组长裁定
 * （一行 `implementation(project(":himera-runtime"))`），不在本 lane 单方面改架构。
 */
class ModImportCriteriaUnityTest {

    @Test
    fun `白名单全仓只有真源与受哨兵保护的构建期副本`() {
        val resource = ModImportMediaAssets.RESOURCE_EXTENSIONS
        val sound = ModImportMediaAssets.SOUND_EXTENSIONS
        val owners = LinkedHashSet<String>()
        forEachMainSource { relative, text ->
            // 子模块布局：pocket 的整树遍历会走进 Kotera/ 子目录，引擎副本以 `Kotera/tools/...` 出现一次、
            // 作为第二 root 时又以裸 `tools/...` 出现一次。归一后才算同一处，否则「子模块存在」本身就红的。
            val normalized = relative.replace('\\', '/').removePrefix("./").removePrefix("Kotera/")
            if (stringSetsIn(text).any { it == resource || it == sound }) owners += normalized
        }
        assertEquals(
            "白名单声明只许两处：:himera-runtime 真源 + :tools:modgen 构建期副本（后者由本用例逐值对拍）。" +
                "出现第三处即红——删掉副本改引用真源",
            setOf(WHITELIST_FILE, MODGEN_WHITELIST_FILE),
            owners,
        )
        val modgenSets = stringSetsIn(source(MODGEN_WHITELIST_FILE))
        assertTrue("modgen 的图/文白名单必须与真源逐值相等（漂移即红）", resource in modgenSets)
        assertTrue("modgen 的音频白名单必须与真源逐值相等（漂移即红）", sound in modgenSets)
    }

    @Test
    fun `预览不再持有白名单冲突与身份派生的副本`() {
        val preview = source(PREVIEW_FILE)
        assertFalse("白名单不许再在预览里声明", preview.contains("setOf(\"png\""))
        assertFalse("媒体清单扫描不许再有第二份", preview.contains("object MediaManifestScan"))
        assertFalse("身份摘要不许再有第二份", preview.contains("MessageDigest"))
        assertFalse("冲突扫描的私有实现不许回来", preview.contains("fun declaredMediaDirOf("))
        assertTrue("必须调用真源：条目归类", preview.contains("ModImportMediaAssets.classifyMediaEntry("))
        assertTrue("必须调用真源：白名单采信", preview.contains("ModImportMediaAssets.isAllowedResource("))
        assertTrue("必须调用真源：跨包目录冲突", preview.contains("ModImportMediaAssets.conflictingPackageId("))
        assertTrue("必须调用真源：身份派生", preview.contains("ModPackageIds.forSourceNames("))
        assertTrue(
            "跨包同名源的拒导文案必须复用导入侧模板（不许预览自己编一句）",
            preview.contains("copy.sourceNameConflictFormat"),
        )
    }

    @Test
    fun `三组判据的实现各自只有一份`() {
        val expected = linkedMapOf(
            "fun conflictingPackageId(" to CONFLICT_FILE,
            "fun declaredMediaDirOf(" to CONFLICT_FILE,
            "fun allowedExtensionsOf(" to WHITELIST_FILE,
            "fun isAllowedResource(" to WHITELIST_FILE,
            "fun classifyMediaEntry(" to WHITELIST_FILE,
            "fun forSourceNames(" to IDENTITY_FILE,
            "fun forDeclaredPackageId(" to IDENTITY_FILE,
            "fun digestPrefixHex(" to IDENTITY_FILE,
        )
        val owners = HashMap<String, MutableSet<String>>()
        forEachMainSource { relative, text ->
            // 子模块布局：pocket 的整树遍历会走进 Kotera/ 子目录，同一份引擎副本因此被看见两次
            // （`Kotera/tools/...` 与作为第二 root 时的 `tools/...`）。归一分隔符与前缀后再比对 ——
            // 否则「子模块存在」本身就会让白名单判红。（relative 由 toRelativeString 产出，Windows 下是反斜杠。）
            val normalized = relative.replace('\\', '/').removePrefix("Kotera/")
            for (needle in expected.keys) {
                if (text.contains(needle)) owners.getOrPut(needle) { LinkedHashSet() } += normalized
            }
        }
        for ((needle, owner) in expected) {
            // 归一放到断言前再兜一次：pocket 的整树遍历会走进 Kotera/ 子模块，同一份引擎副本
            // 会以 `Kotera/tools/...` 与第二 root 的 `tools/...` 两种写法出现（分隔符还可能是反斜杠）。
            // 归一后仍是不同文件才算「出现第三处」。
            val actual = owners[needle]
                ?.map { it.replace('\\', '/').removePrefix("./").removePrefix("Kotera/") }
                ?.toSet()
            assertEquals(
                "「$needle」只许在 $owner 一处声明/实现，实为 $actual",
                setOf(owner),
                actual,
            )
        }
    }

    @Test
    fun `app 两侧身份派生只许委托`() {
        val controller = source(CONTROLLER_FILE)
        val outcomes = source(OUTCOMES_FILE)
        assertTrue(controller.contains("ModPackageIds.forDeclaredPackageId("))
        assertTrue(outcomes.contains("ModPackageIds.forSourceNames("))
        assertFalse("控制器的身份派生不许自己算摘要", controller.contains("MessageDigest"))
        assertFalse("收口文件的身份派生不许自己算摘要", outcomes.contains("MessageDigest"))
        assertFalse("身份常量只许在真源声明", controller.contains("const val PACKAGE_ID_BYTES"))
        assertFalse("身份常量只许在真源声明", outcomes.contains("const val PACKAGE_ID_BYTES"))
    }

    @Test
    fun `身份是名字集合——重复名不派生第二个身份`() {
        val once = ModPackageIds.forSourceNames(listOf("A.ERB"))
        assertEquals("重复名不该换身份", once, ModPackageIds.forSourceNames(listOf("A.ERB", "A.ERB")))
        assertEquals("重复名不该换身份", once, ModPackageIds.forSourceNames(listOf("A.ERB", "A.ERB", "A.ERB")))
        assertEquals("预览与导入同一实现", once, ModImportPreview.sourcePackageId(listOf("A.ERB")))
        assertEquals(
            "声明包名派生也只有一份",
            ModPackageIds.forDeclaredPackageId("eratw.demo"),
            ModImportController.assetPackageIdFor("eratw.demo"),
        )
    }

    // ------------------------------------------------------------------ 工具

    private fun androidRoots(): List<File> {
        val candidates = listOf(File("."), File(".."), File("../.."))
        val normalized = candidates.map { it.canonicalFile }
        val pocket = normalized.firstOrNull { File(it, "settings.gradle.kts").isFile }
            ?: error("找不到 eratw-pocket 根（试了 ${normalized.map { it.path }}）")
        // 子模块形态：构建期副本 tools/modgen 在引擎子模块 Kotera/。
        val kotera = File(pocket, "Kotera")
        return listOfNotNull(pocket, kotera.takeIf { File(it, "settings.gradle.kts").isFile })
    }

    private fun source(relativePath: String): String {
        val file = androidRoots().map { File(it, relativePath) }.firstOrNull { it.isFile }
            ?: error("源码不存在：$relativePath（根=${androidRoots().map { it.path }}）")
        return file.readText()
    }

    /**
     * 逐文件回调两仓 `src/main` 的 Kotlin 源（跳过 build 产物、.git 与测试源集）。
     *
     * 逐文件读、用完即弃：本用例只取「哪些文件命中」，不把整仓源码留在堆里——全量套件里
     * 还有按真实耗时判 16 ms 帧预算的用例，测试类不该用几十 MB 常驻内存去挤它们的余量。
     * 相对路径按各自仓库根计算，于是 Kotera 的 `tools/modgen/...` 与单仓布局同名。
     */
    private fun forEachMainSource(visit: (relativePath: String, text: String) -> Unit) {
        for (root in androidRoots()) {
            root.walkTopDown()
                .onEnter { it.name !in skipDirs }
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    val relative = file.relativeTo(root).invariantSeparatorsPath
                    if (relative.contains("/src/main/")) visit(relative, file.readText())
                }
        }
    }

    private fun stringSetsIn(text: String): List<Set<String>> =
        setLiteral.findAll(text).map { match ->
            match.groupValues[1]
                .split(',')
                .map { it.trim().trim('"') }
                .filter { it.isNotEmpty() }
                .toSet()
        }.filter { it.isNotEmpty() }.toList()

    private companion object {
        const val WHITELIST_FILE = "himera-runtime/src/main/kotlin/com/eratw/port/android/ModImportMediaAssets.kt"
        const val CONFLICT_FILE = WHITELIST_FILE
        const val IDENTITY_FILE = "himera-runtime/src/main/kotlin/com/eratw/port/android/ModPackageIds.kt"
        const val MODGEN_WHITELIST_FILE = "tools/modgen/src/main/kotlin/com/eratw/port/modgen/PackModResources.kt"
        const val PREVIEW_FILE = "app/src/main/kotlin/com/eratw/port/android/ModImportPreview.kt"
        const val CONTROLLER_FILE = "app/src/main/kotlin/com/eratw/port/android/ModImportController.kt"
        const val OUTCOMES_FILE = "app/src/main/kotlin/com/eratw/port/android/ModImportOutcomes.kt"
        val skipDirs: Set<String> = setOf("build", ".git", ".gradle", "node_modules")
        val setLiteral: Regex = Regex("""setOf\(([^)]*)\)""")
    }
}
