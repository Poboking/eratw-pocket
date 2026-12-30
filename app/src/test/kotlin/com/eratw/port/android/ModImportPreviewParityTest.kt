package com.eratw.port.android

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B4 判据同源对拍：预览层与导入层在三个判据上必须逐项一致，防预览判据漂移
 * （任务书 B4「预览与导入判据同源」，基线 c6325538f / 本波基点 2ef992697）。
 *
 * **2026-11-29（E3 语义去重）**：预览侧原有的三份副本（白名单 / 媒体清单冲突扫描 / 身份摘要）
 * 已下沉 :himera-runtime，预览与导入现在调用**同一实现**。本类保留为**行为探针**：它比对的是
 * 「两侧的行为读数」，不是「源码里有没有第二份」——后者由 `ModImportCriteriaUnityTest` 钉。
 * 两层一起才完整：结构闸防止副本回流，行为闸防止同一实现被改坏（也兜住将来有人重新分叉）。
 *
 * 纯 JVM：内存 zip + 临时目录，不碰 Android 类。
 */
class ModImportPreviewParityTest {

    /** 包身份：预览的源包哈希必须与导入控制器逐位相同（含顺序无关）。 */
    @Test
    fun `判据1——包身份与控制器逐位对拍且顺序无关改名即变`() {
        val tmp = Files.createTempDirectory("eratw-parity").toFile()
        val controller = ModImportController(
            modStore = com.kotera.port.platform.storage.ModStore(File(tmp, "mods")),
            baseSource = { ParityFixture.baseContext() },
            gameRoot = tmp,
        )
        val names = listOf("src/A.ERB", "src/B.erh", "C.erb")
        assertEquals("预览判据必须与控制器同位", controller.packageIdFor(names), ModImportPreview.sourcePackageId(names))
        assertEquals("输入顺序不改身份", controller.packageIdFor(names.reversed()), ModImportPreview.sourcePackageId(names))
        val renamed = controller.packageIdFor(listOf("src/A.ERB", "src/B.erh", "D.erb"))
        assertFalse(
            "改一个文件名必须换身份（反向证明：不是常量）",
            renamed == ModImportPreview.sourcePackageId(names),
        )
    }

    /**
     * 判据2——媒体扩展名白名单：对每个候选扩展名造一个条目，预览是否把它计入 extensions
     * 必须与 S4 是否采信（Plan.entryCount）逐一相等。任一边漂移即红（反向证明）。
     */
    @Test
    fun `判据2——媒体扩展名白名单预览与S4逐项对拍`() {
        val candidates = listOf("png", "jpg", "jpeg", "webp", "txt", "csv", "mp3", "ogg", "wav", "bin", "PDF")
        for (ext in candidates) {
            val tmp = Files.createTempDirectory("eratw-parity").toFile()
            val zip = ParityFixture.zipOf(
                "eratw-pack.json" to ParityFixture.packMeta("demo"),
                "resources/mod/demo/a.$ext" to ByteArray(8) { 1 },
            )
            val picked = listOf(PickedModFile("媒体.zip", zip))
            val rt2 = File(tmp, "mods/rt2")
            val probeId = "kojo-parity"

            val previewCount = ModImportPreview.compute(picked, rt2).let { preview ->
                val ready = preview as? Preview.Ready ?: throw AssertionError("预览不可用：$preview")
                ready.media?.extensions?.sumOf { it.count } ?: 0
            }
            val staged = ModImportMediaAssets.stageSafely(
                archiveZips = listOf(zip),
                target = ModImportMediaAssets.MediaTarget(probeId, "demo", tmp, rt2),
                copy = ModImportCopy.ZH,
            )
            val importCount = staged.entryCount
            assertEquals(
                "扩展名 $ext 采信面不一致：预览=$previewCount 导入=$importCount",
                importCount > 0,
                previewCount > 0,
            )
            tmp.deleteRecursively()
        }
    }

    /** 判据3——媒体目录冲突：预览点名的占用包与 S4 拒绝时点名的占用包必须一致。 */
    @Test
    fun `判据3——媒体目录冲突判据与S4对拍`() {
        val tmp = Files.createTempDirectory("eratw-parity").toFile()
        val rt2 = File(tmp, "mods/rt2")
        rt2.mkdirs()
        val manifest = ModImportMediaAssets.MANIFEST_VERSION + " " +
            ModImportMediaAssets.MANIFEST_DIR_KEY + "demo\n"
        File(rt2, "kojo-owner-b4" + ModImportMediaAssets.MEDIA_MANIFEST_SUFFIX).writeText(manifest)

        val zip = ParityFixture.zipOf(
            "eratw-pack.json" to ParityFixture.packMeta("demo"),
            "resources/mod/demo/a.png" to ByteArray(8) { 1 },
        )
        val picked = listOf(PickedModFile("媒体.zip", zip))
        val ready = ModImportPreview.compute(picked, rt2) as? Preview.Ready
            ?: throw AssertionError("预览不可用")
        val previewOwner = ready.warnings.filterIsInstance<PreviewWarning.MediaDirConflict>()
            .single().ownerPackageId

        // S4 的目录冲突是 MediaDirConflictException（非 IOException，stageSafely 只吞 IO），
        // 直接抛出即证明拒绝；其消息与预览点名的占用包必须一致。
        val rejection = runCatching {
            ModImportMediaAssets.stageSafely(
                archiveZips = listOf(zip),
                target = ModImportMediaAssets.MediaTarget("kojo-new-b4", "demo", tmp, rt2),
                copy = ModImportCopy.ZH,
            )
        }.exceptionOrNull()
        assertTrue("S4 必须因目录冲突拒绝", rejection is ModImportMediaAssets.MediaDirConflictException)
        assertTrue(
            "S4 拒绝理由要点名同一个占用包：${rejection?.message}",
            rejection?.message?.contains(previewOwner) == true,
        )
        assertEquals("kojo-owner-b4", previewOwner)
        tmp.deleteRecursively()
    }

    /**
     * 判据4（E3 收口）——**跨包同名源**：预览必须与导入同结论、同文案，不许静默降级。
     *
     * 旧行为（Ds 喵 取证）：预览把 `Resolution.Conflict` 静默当成 contentId 继续显示「可以导入」，
     * 导入却整包拒导；`sourceNameConflictFormat` 全仓只有导入侧一个使用点。
     */
    @Test
    fun `判据4——跨包同名源：预览与导入同一拒导文案`() {
        val tmp = Files.createTempDirectory("eratw-parity").toFile()
        val mods = File(tmp, "mods")
        val rt2 = File(mods, ModRuntimeAssembly.RT2_MANIFEST_DIR_NAME)
        rt2.mkdirs()
        File(rt2, "kojo-owner-a3" + ModPackageInventory.SOURCES_EXTENSION)
            .writeText("A.ERB\n", Charsets.UTF_8)
        File(mods, "A.ERB").writeText("old\n", Charsets.UTF_8)

        val zip = ParityFixture.zipOf("A.ERB" to "new\n".toByteArray(Charsets.UTF_8))
        val picked = listOf(PickedModFile("口上.zip", zip))

        val ready = ModImportPreview.compute(picked, rt2) as? Preview.Ready
            ?: throw AssertionError("预览不可用")
        val warning = ready.warnings.filterIsInstance<PreviewWarning.SourceNameConflict>().single()

        val outcome = ParityFixture.controllerIn(tmp).import(picked)
        val failed = outcome as? ModImportOutcome.Failed ?: throw AssertionError("导入必须拒导：$outcome")
        assertEquals("拒导必须落在身份相位", ModImportFailureKind.IDENTITY, failed.kind)
        assertEquals("预览与导入必须是同一句拒导文案", failed.message, warning.message)
        assertTrue("文案要点名冲突源：${warning.message}", warning.message.contains("A.ERB"))
        tmp.deleteRecursively()
    }

    /**
     * 判据5（E3 收口）——**同字节重写不算互覆**：预览不再比导入更严。
     *
     * 旧行为：预览调 `resolve` 走缺省 `overwritesArchived = { true }`，同字节重写被判冲突；
     * 导入按字节比较判 `Resolved`。两侧现在共用 `ModPackageIdentity.overwritesArchived`。
     */
    @Test
    fun `判据5——同字节重写不算互覆：预览与导入都不报冲突`() {
        val tmp = Files.createTempDirectory("eratw-parity").toFile()
        val mods = File(tmp, "mods")
        val rt2 = File(mods, ModRuntimeAssembly.RT2_MANIFEST_DIR_NAME)
        rt2.mkdirs()
        File(rt2, "kojo-owner-a2" + ModPackageInventory.SOURCES_EXTENSION)
            .writeText("A.ERB\n", Charsets.UTF_8)
        File(mods, "A.ERB").writeText("same\n", Charsets.UTF_8)

        val zip = ParityFixture.zipOf("A.ERB" to "same\n".toByteArray(Charsets.UTF_8))
        val picked = listOf(PickedModFile("口上.zip", zip))

        val ready = ModImportPreview.compute(picked, rt2) as? Preview.Ready
            ?: throw AssertionError("预览不可用")
        assertTrue(
            "同字节重写不该报跨包冲突：${ready.warnings}",
            ready.warnings.none { it is PreviewWarning.SourceNameConflict },
        )
        val denied = (ParityFixture.controllerIn(tmp).import(picked) as? ModImportOutcome.Failed)
            ?.kind == ModImportFailureKind.IDENTITY
        assertFalse("同字节重写不该在身份相位被拒导", denied)
        tmp.deleteRecursively()
    }

    /** 判据6（E3 收口）——`.assets` 跨来源同名：预览与导入同一拒导文案（导入侧整包拒导）。 */
    @Test
    fun `判据6——assets 跨来源同名：预览与导入同一拒导文案`() {
        val tmp = Files.createTempDirectory("eratw-parity").toFile()
        val rt2 = File(tmp, "mods/rt2")
        val zip = ParityFixture.zipOf(
            "eratw-pack.json" to ParityFixture.packMeta("demo"),
            "demo.assets/a.png" to ByteArray(4) { 1 },
            "other.assets/a.png" to ByteArray(4) { 2 },
        )
        val picked = listOf(PickedModFile("资源.zip", zip))
        val ready = ModImportPreview.compute(picked, rt2) as? Preview.Ready
            ?: throw AssertionError("预览不可用")
        val warning = ready.warnings.filterIsInstance<PreviewWarning.AssetsConflict>().single()
        val outcome = ParityFixture.controllerIn(tmp).import(picked)
        val failed = outcome as? ModImportOutcome.Failed ?: throw AssertionError("导入必须拒导：$outcome")
        assertEquals("预览与导入必须是同一句拒导文案", failed.message, warning.message)
        tmp.deleteRecursively()
    }

    /** 判据7（E3 收口）——媒体白名单外扩展名：预览与导入侧同一条告警原文。 */
    @Test
    fun `判据7——媒体白名单外扩展名：预览补齐导入侧告警`() {
        val tmp = Files.createTempDirectory("eratw-parity").toFile()
        val rt2 = File(tmp, "mods/rt2")
        val zip = ParityFixture.zipOf(
            "eratw-pack.json" to ParityFixture.packMeta("demo"),
            "resources/mod/demo/a.csv" to ByteArray(4) { 1 },
        )
        val ready = ModImportPreview.compute(listOf(PickedModFile("资源.zip", zip)), rt2) as? Preview.Ready
            ?: throw AssertionError("预览不可用")
        val warning = ready.warnings.filterIsInstance<PreviewWarning.MediaExtensionRejected>().single()
        val staged = ModImportMediaAssets.stageSafely(
            archiveZips = listOf(zip),
            target = ModImportMediaAssets.MediaTarget("kojo-media-c2", "demo", tmp, rt2),
            copy = ModImportCopy.ZH,
        )
        assertEquals("预览必须复用导入侧同一条告警", staged.warnings.single(), warning.message)
        assertEquals("导入侧同结论：整面不落盘", 0, staged.entryCount)
        tmp.deleteRecursively()
    }

    /**
     * 判据8（E3 收口）——`.assets` 非法名与同来源重名：预览补齐导入侧告警（读数同、告警也要同）。
     *
     * 比对面限定「条目的名字判据」两类（非法名 / 同来源重名）。导入侧还有一条「来源目录名不是本包，
     * 已重挂」的**信息性**告警（`resourcePrefixRebasedFormat`，不拒导），预览有意不建模「重挂」这件事
     * ——它按本次身份直接算落点，所以这里把 stage 的 packageId 取成来源目录名以对齐条目前缀；
     * 那条 rebase 行在交付回执里单列为边界。
     */
    @Test
    fun `判据8——assets 非法名与同来源重名：预览补齐导入侧告警`() {
        val tmp = Files.createTempDirectory("eratw-parity").toFile()
        val rt2 = File(tmp, "mods/rt2")
        val carrier = ParityFixture.zipOf(
            "eratw-pack.json" to ParityFixture.packMeta("demo"),
            "demo.assets/a.png" to ByteArray(4) { 1 },
        )
        val duplicates = ParityFixture.zipOf(
            "demo.assets/a.png" to ByteArray(4) { 2 },
            "demo.assets/../evil.png" to ByteArray(4) { 3 },
        )
        val ready = ModImportPreview.compute(
            listOf(PickedModFile("资源.zip", carrier), PickedModFile("资源2.zip", duplicates)),
            rt2,
        ) as? Preview.Ready ?: throw AssertionError("预览不可用")
        val previewNotices = ready.warnings.filterIsInstance<PreviewWarning.AssetsNotice>().map { it.message }.toSet()
        val staged = ModImportAssets.stageSafely(
            archiveZips = listOf(carrier, duplicates),
            packageId = "demo",
            rt2Dir = rt2,
            copy = ModImportCopy.ZH,
        )
        val importNotices = staged.warnings.toSet()
        assertEquals("预览必须补齐导入侧的同一条告警（非法名 + 同来源重名）", importNotices, previewNotices)
        tmp.deleteRecursively()
    }
}

/** 对拍夹具（内存 zip + 控制器实例，不碰 Android 类）。 */
private object ParityFixture {
    /** 自述元数据（与 ModImportPreviewTest.PreviewFixture.packMeta 同形，可信载体）。 */
    fun packMeta(name: String): ByteArray {
        val prefix = "{\"schema\":1,\"packageId\":\""
        val suffix = "\",\"version\":\"1.0\",\"resources\":\"" + name + "\"}"
        return (prefix + name + suffix).toByteArray()
    }

    fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    fun baseContext(): BaseCompileContext = BaseCompileContext(
        com.kotera.port.core.loader.BootMetadata(functions = emptyList(), methodTypes = emptyMap()),
        com.kotera.port.core.compile.PatchCompiler.BaseCounts(
            instructionCount = 0,
            functionCount = 0,
            statementCount = 0,
            stringCount = 0,
            longCount = 0,
            exprCount = 0,
        ),
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        csvDir = null,
    )

    /** 真控制器（同一 gameRoot）；预览与导入的对拍必须打在同一份盘面上。 */
    fun controllerIn(root: File): ModImportController = ModImportController(
        modStore = com.kotera.port.platform.storage.ModStore(File(root, "mods")),
        baseSource = { baseContext() },
        gameRoot = root,
    )
}
