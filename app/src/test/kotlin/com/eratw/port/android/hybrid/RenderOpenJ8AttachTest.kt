package com.eratw.port.android.hybrid

import com.eratw.port.android.ModRuntimeAssembly
import com.eratw.port.android.ModRuntimeSession
import com.eratw.port.android.RenderOpenRow
import com.eratw.port.android.RenderOpenStatusEntry
import com.kotera.port.core.fn.NativeMethodRegistry
import com.kotera.port.core.mod.ModRenderSink
import com.kotera.port.core.patch.ManifestCodec
import com.kotera.port.core.patch.ModuleDescriptor
import com.kotera.port.core.patch.ScreenManifestRef
import com.kotera.port.core.vars.VariableStore
import com.kotera.port.modapi.EraMod
import com.kotera.port.modapi.ModContext
import com.kotera.port.render.canvas.ConsoleGridMetrics
import com.kotera.port.render.frame.LayerKind
import com.kotera.port.render.view.ConsoleScreen
import com.kotera.port.render.view.ScreenRows
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * J8 真装配端到端：真实 [ModRuntimeAssembly.attach] + 真实 RT2SCREENS/1 侧车 → 静态屏登记 →
 * 渲染出槽位 → [RenderOpenStatusEntry] 读数口 install / read / uninstall → 会话收口逐包撤销。
 *
 * 与 [RenderOpenJ8EndToEndTest] 的分工：那一族在渲染汇层面驱动（declare / revoke 直接调），
 * 本族补它类注释里挂着的 TODO(verify) —— 走生产唯一装配入口 [ModRuntimeAssembly.attach]，把
 * `renderSink` 具名参数、`mods/rt2` 下的 manifest 指针 + 侧车 sha 闸、会话 [ModRuntimeSession.shutdown]
 * 的 `renderSinkBinding.revokeAll` 全都按真路径跑一遍，不 mock 装配本身，也不手写 RenderDecl。
 *
 * 夹具：test resources 里的 `example.attach_panel.screens`（不声明 hud / DECOR 面，只认领 PANEL 层
 * info_card，避免本族用例依赖状态带与装饰层）；manifest 由 [ModuleDescriptor] 真编码成
 * RT2MANIFEST/9，与侧车同落在 [TemporaryFolder] 下，不读也不写语料与主资源目录的任何字节。
 */
class RenderOpenJ8AttachTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /** 本用例的读数口属主：每个用例一份，[clearStatusEntry] 无条件摘掉，不让静态读数口跨用例泄漏。 */
    private val owner = Any()

    private val logs = mutableListOf<String>()

    @After
    fun clearStatusEntry() {
        RenderOpenStatusEntry.uninstall(owner)
    }

    /**
     * 真装配主链路：attach(renderSink) → 侧车登记 → 帧泵出槽位 → 读数口可见 → uninstall 隐藏 →
     * shutdown 撤销。断言的都是「静态屏登记 + 读数口 + 收口」这三段的对外可观测面。
     */
    @Test
    fun realAttachRegistersSidecarAndRendersIntoStatusEntry() {
        val gameRoot = newGameRoot()
        val rt2Dir = ModRuntimeAssembly.manifestDirFor(gameRoot).also { it.mkdirs() }
        writeSidecar(rt2Dir)
        writeManifest(rt2Dir, PANEL_SHA)

        val controller = HybridRenderController()
        controller.setEnabled(true)
        val session = requireNotNull(attach(gameRoot, controller.asModRenderSink { log -> logs += log })) {
            "开态 attach 必须返回会话"
        }

        // 1) 装配期日志留证：包被 install，且静态屏声明段真的读到 1 条屏。
        assertTrue(logs.toString(), logs.contains("mod.install pkg=" + PKG + " active=true"))
        assertTrue(logs.toString(), logs.contains("mod.render pkg=" + PKG + " screens=1"))
        assertEquals(1, controller.surfaceCount())

        // 2) 渲染：真帧泵按声明出 PANEL 层槽位，命中闸只落在被认领行。
        val screen = exampleScreen()
        val base = screen.visibleRowBase
        val state = controller.syncFrame(screen, SCREEN_FUNCTION, 1L, metricsOf(screen))
        assertTrue(state.enabled)
        assertEquals(1, state.slots.size)
        val slot = state.slots.single()
        assertEquals("panel", slot.id)
        assertEquals(LayerKind.PANEL, slot.layer)
        assertTrue(slot.swallowHit)
        assertEquals(base + ROW_PANEL, slot.rowStart)
        assertTrue(controller.interceptHit(base + ROW_PANEL, 0))
        assertFalse(controller.interceptHit(base + ROW_STATUS, 0))

        val rows = controller.renderOpenRows()
        assertEquals(listOf(PKG), rows.map { it.packageId })
        assertEquals(1, rows.single().activeClaims)
        assertTrue(rows.single().enabled)

        // 3) 读数口：install 后读到与控制器一致的行；uninstall 后隐藏（read() == null）。
        RenderOpenStatusEntry.install(owner) { controller.renderOpenRows() }
        assertEquals(rows, RenderOpenStatusEntry.read())
        RenderOpenStatusEntry.uninstall(owner)
        assertNull(RenderOpenStatusEntry.read())

        // 4) 收口：会话 shutdown 逐包 revokeAll，注册表 / 读数口 / 帧泵三处零残余；shutdown 幂等。
        session.shutdown()
        assertEquals(0, controller.surfaceCount())
        assertEquals(0, controller.registry.claimCount())
        assertTrue(controller.renderOpenRows().isEmpty())
        val closing = controller.syncFrame(screen, SCREEN_FUNCTION, 2L, metricsOf(screen))
        assertTrue(closing.slots.isEmpty())
        assertFalse(controller.interceptHit(base + ROW_PANEL, 0))
        session.shutdown()
        assertEquals(0, controller.surfaceCount())
    }

    /**
     * 读数口的幂等与属主语义（在真装配会话上验）：重复 install 后者生效、非属主 uninstall 不生效、
     * 属主 uninstall 后 `read() == null` 且属主快照清空、二次 uninstall 仍是 no-op。
     */
    @Test
    fun statusEntryInstallUninstallIsIdempotentAndOwnerScoped() {
        val gameRoot = newGameRoot()
        val rt2Dir = ModRuntimeAssembly.manifestDirFor(gameRoot).also { it.mkdirs() }
        writeSidecar(rt2Dir)
        writeManifest(rt2Dir, PANEL_SHA)

        val controller = HybridRenderController()
        controller.setEnabled(true)
        val session = requireNotNull(attach(gameRoot, controller.asModRenderSink { log -> logs += log })) {
            "开态 attach 必须返回会话"
        }
        val screen = exampleScreen()
        val metrics = metricsOf(screen)
        assertEquals(1, controller.syncFrame(screen, SCREEN_FUNCTION, 1L, metrics).slots.size)

        repeat(3) { round ->
            RenderOpenStatusEntry.install(owner) { controller.renderOpenRows() }
            RenderOpenStatusEntry.install(owner) { controller.renderOpenRows() }
            val read = requireNotNull(RenderOpenStatusEntry.read()) { "第 " + round + " 轮 install 后读数口必须可见" }
            assertEquals(listOf(PKG), read.map { it.packageId })
            assertEquals(1, read.single().activeClaims)

            RenderOpenStatusEntry.uninstall(Any())
            assertNotNull("非属主 uninstall 不许摘掉别人的读数口", RenderOpenStatusEntry.read())

            RenderOpenStatusEntry.uninstall(owner)
            assertNull(RenderOpenStatusEntry.read())
            assertNull(RenderOpenStatusEntry.wiredOwnerSnapshot())
            RenderOpenStatusEntry.uninstall(owner)
            assertNull(RenderOpenStatusEntry.read())
        }

        // 读数口摘掉不影响渲染路径本身：同一会话下一帧照常出槽位。
        assertEquals(1, controller.syncFrame(screen, SCREEN_FUNCTION, 2L, metrics).slots.size)
        session.shutdown()
        assertTrue(controller.renderOpenRows().isEmpty())
    }

    /** 负向：有 manifest 指针 + 合法侧车，但 provider 名册里没有该包 ⇒ 一条声明都不登记（含读数口空表）。 */
    @Test
    fun manifestWithoutProviderRegistersNoScreens() {
        val gameRoot = newGameRoot()
        val rt2Dir = ModRuntimeAssembly.manifestDirFor(gameRoot).also { it.mkdirs() }
        writeSidecar(rt2Dir)
        writeManifest(rt2Dir, PANEL_SHA)

        val controller = HybridRenderController()
        controller.setEnabled(true)
        val sink = controller.asModRenderSink { log -> logs += log }
        val session = requireNotNull(attach(gameRoot, sink, providers = emptyList())) {
            "开态 attach 必须返回会话"
        }

        assertFalse("未装入的包不许出现在静态屏登记日志里", logs.any { it.startsWith("mod.render pkg=") })
        assertEquals(0, controller.surfaceCount())
        RenderOpenStatusEntry.install(owner) { controller.renderOpenRows() }
        assertEquals(emptyList<RenderOpenRow>(), RenderOpenStatusEntry.read())
        val state = controller.syncFrame(exampleScreen(), SCREEN_FUNCTION, 1L, metricsOf(exampleScreen()))
        assertTrue(state.slots.isEmpty())
        session.shutdown()
    }

    /** 负向：指针 sha256 与侧车字节不符 ⇒ 装载器 fail-closed 只留一行日志，装配链照常返回会话、零登记。 */
    @Test
    fun tamperedSidecarShaFailsClosedAndAssemblySurvives() {
        val gameRoot = newGameRoot()
        val rt2Dir = ModRuntimeAssembly.manifestDirFor(gameRoot).also { it.mkdirs() }
        writeSidecar(rt2Dir)
        writeManifest(rt2Dir, ZERO_SHA)

        val controller = HybridRenderController()
        controller.setEnabled(true)
        val sink = controller.asModRenderSink { log -> logs += log }
        val session = requireNotNull(attach(gameRoot, sink)) { "坏侧车不许把装配链带崩" }

        assertTrue(
            logs.toString(),
            logs.any { it.startsWith("mod.render pkg=" + PKG + " fail-closed: sha256 不符") },
        )
        assertEquals(0, controller.surfaceCount())
        assertTrue(controller.renderOpenRows().isEmpty())
        val screen = exampleScreen()
        assertTrue(controller.syncFrame(screen, SCREEN_FUNCTION, 1L, metricsOf(screen)).slots.isEmpty())
        session.shutdown()
        assertEquals(0, controller.registry.claimCount())
    }

    // ---- 夹具与视图构造 ----

    /** 一份全新的临时游戏根（attach 只读它的 `mods/rt2`，其余目录缺失即空装配面）。 */
    private fun newGameRoot(): File = tempFolder.newFolder("game")

    /** 把测试资源里的合法侧车落到 `mods/rt2`：先验资源 sha256 与常量一致，再验落盘字节一致。 */
    private fun writeSidecar(rt2Dir: File) {
        val bytes = resourceBytes(RESOURCE_DIR + PKG + SUFFIX)
        assertEquals("夹具 sha256 漂移：" + PKG, PANEL_SHA, ScreenManifestLoader.sha256(bytes))
        val file = File(rt2Dir, PKG + SUFFIX)
        file.writeBytes(bytes)
        assertEquals(PANEL_SHA, ScreenManifestLoader.sha256(file.readBytes()))
    }

    /** 真编码一份 RT2MANIFEST/9（只带 screens 段），指针摘要由参数给，供摘要不符用例复用。 */
    private fun writeManifest(rt2Dir: File, sha256: String) {
        val descriptor = ModuleDescriptor(
            packageId = PKG,
            screenManifest = ScreenManifestRef(PKG + SUFFIX, sha256),
        )
        File(rt2Dir, PKG + MANIFEST_SUFFIX).writeBytes(ManifestCodec.encode(descriptor))
    }

    /** 生产唯一装配入口（开态、真宿主）：不 mock attach，newHost 走生产缺省实现。 */
    private fun attach(
        gameRoot: File,
        sink: ModRenderSink?,
        providers: List<Pair<String, EraMod>> = listOf(PKG to SilentMod()),
    ): ModRuntimeSession? = ModRuntimeAssembly.attach(
        gameRoot = gameRoot,
        store = VariableStore(),
        nativeRegistry = NativeMethodRegistry(),
        onVmThread = { true },
        enabled = true,
        logSink = { line -> logs += line },
        modProviders = providers,
        renderSink = sink,
    )

    /** 只为把包名放进 provider 名册（静态屏登记的 activePackages 来源）用的空 mod。 */
    private class SilentMod : EraMod {
        override fun onLoad(context: ModContext) = Unit

        override fun onEnable() = Unit

        override fun onDisable() = Unit

        override fun onUnload() = Unit
    }

    private fun resourceBytes(name: String): ByteArray {
        val stream = javaClass.classLoader?.getResourceAsStream(name)
        return requireNotNull(stream) { "缺测试资源 " + name }.use { it.readBytes() }
    }

    /** 示例屏：标题 / 状态带两行 / 分隔线围出的两行面板 / 按钮行，行号常量与之对齐。 */
    private fun exampleScreen(): ConsoleScreen {
        val divider = DIVIDER_CHAR.repeat(DIVIDER_WIDTH)
        val screen = ConsoleScreen(clientWidth = CLIENT_WIDTH, maxLog = MAX_LOG, heightLines = HEIGHT_LINES)
        screen.submit(
            listOf(
                ScreenRows.textLine(HEADER_TEXT),
                ScreenRows.textLine(STATUS_TEXT),
                ScreenRows.textLine(GAUGE_TEXT),
                ScreenRows.textLine(divider),
                ScreenRows.textLine(PANEL_LINE_FIRST),
                ScreenRows.textLine(PANEL_LINE_SECOND),
                ScreenRows.textLine(divider),
                ScreenRows.line(ScreenRows.button(BUTTON_TEXT, BUTTON_ID)),
            ),
        )
        return screen
    }

    /** 与既有控制器用例同口径的坐标桥快照（8x16 像素格，行基址取活屏真实值）。 */
    private fun metricsOf(screen: ConsoleScreen): ConsoleGridMetrics = ConsoleGridMetrics(
        contentLeftPx = CELL_WIDTH * CONTENT_LEFT_CELLS,
        contentTopPx = CELL_HEIGHT * CONTENT_TOP_CELLS,
        cellWidthPx = CELL_WIDTH,
        lineHeightPx = CELL_HEIGHT,
        visibleRowBase = screen.visibleRowBase,
        viewportRows = screen.visibleRows().size,
        viewportCols = screen.clientWidth,
    )

    private companion object {
        const val PKG = "example.attach_panel"
        const val RESOURCE_DIR = "render-open-examples/"
        const val SUFFIX = ".screens"
        const val MANIFEST_SUFFIX = ".manifest"
        const val PANEL_SHA = "0752d9d6c957b98c9c4f6b6107e0b9aea6093441226c0aaafe4c2c0408fbc55b"
        const val ZERO_SHA = "0000000000000000000000000000000000000000000000000000000000000000"
        const val SCREEN_FUNCTION = "STATUS"
        const val CLIENT_WIDTH = 100
        const val MAX_LOG = 200
        const val HEIGHT_LINES = 20
        const val DIVIDER_CHAR = "\u2500"
        const val DIVIDER_WIDTH = 40
        const val BUTTON_ID = 100L
        const val BUTTON_TEXT = "[返回]"
        const val HEADER_TEXT = "【修学旅行】"
        const val STATUS_TEXT = "所持金: ￥99,999"
        const val GAUGE_TEXT = "体力 (2300/2300)"
        const val PANEL_LINE_FIRST = "今日的药草"
        const val PANEL_LINE_SECOND = "保质期 3 天"
        const val ROW_STATUS = 1
        const val ROW_PANEL = 3
        const val CELL_WIDTH = 8f
        const val CELL_HEIGHT = 16f
        const val CONTENT_LEFT_CELLS = 1.25f
        const val CONTENT_TOP_CELLS = 1.25f
    }
}
