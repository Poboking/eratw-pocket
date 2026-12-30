package com.eratw.port.android.hybrid

import com.kotera.port.core.mod.ModRenderSink
import com.kotera.port.core.patch.ScreenManifestRef
import com.kotera.port.render.api.PackageScreenManifest
import com.kotera.port.render.canvas.ConsoleGridMetrics
import com.kotera.port.render.frame.LayerKind
import com.kotera.port.render.view.ConsoleScreen
import com.kotera.port.render.view.ScreenRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * J8 端到端：侧车夹具 → 屏声明 → 片段接管 → 命中与挂起收口（HYBRID-OPEN-W4A）。
 *
 * 链路口径 = 测试资源目录里的两份 RT2SCREENS/1 侧车（example.hud_decor 的 DECOR 层状态带接管、
 * example.status_skin 的 PANEL 层面板接管）经 [ScreenManifestLoader] 真装载、经
 * [HybridRenderController.asModRenderSink] 真声明、再由 [HybridRenderController.syncFrame] 真出槽位。
 *
 * 夹具只落在 [TemporaryFolder] 下，不读也不写语料与主资源目录里的任何字节。
 *
 * TODO(verify)：本 worktree 的 ModRuntimeAssembly.attach 还没有 renderSink 具名参数（归属另一 lane），
 * 所以「运行期声明」这条按 sink 级端到端驱动；真装配由 GameHost 走同一条
 * ModRuntimeAssembly.attach(renderSink = controller.asModRenderSink())，参数落地后这里补一次真 attach。
 */
class RenderOpenJ8EndToEndTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /** 静态装载：两份侧车真解码成 2 包，逐条声明后一帧出两层槽位，命中只落在被认领行。 */
    @Test
    fun staticSidecarLoadsTwoPackagesAndDeclaresBothLayers() {
        val sources = writeFixtures(tempFolder.root)
        val result = ScreenManifestLoader.load(tempFolder.root, sources)
        assertEquals(emptyMap<String, String>(), result.rejected)
        assertEquals(0, result.rejectedCount)
        assertEquals(setOf(PKG_HUD, PKG_SKIN), result.loaded.keys)
        assertEquals(1, result.loaded.getValue(PKG_HUD).screens.size)
        assertEquals(1, result.loaded.getValue(PKG_SKIN).screens.size)

        val controller = HybridRenderController()
        controller.setEnabled(true)
        val logs = mutableListOf<String>()
        val sink = controller.asModRenderSink { logs += it }
        declareAll(sink, result.loaded)
        assertEquals(emptyList<String>(), logs)
        assertEquals(2, controller.surfaceCount())

        val screen = exampleScreen()
        val base = screen.visibleRowBase
        val state = controller.syncFrame(screen, SCREEN_FUNCTION, 1L, metricsOf(screen))
        assertTrue(state.enabled)
        assertEquals(2, state.slots.size)
        val byId = state.slots.associateBy { it.id }
        val statusSlot = requireNotNull(byId["status"]) { "缺 DECOR 层状态带槽位" }
        val panelSlot = requireNotNull(byId["panel"]) { "缺 PANEL 层面板槽位" }
        assertEquals(LayerKind.DECOR, statusSlot.layer)
        assertEquals(LayerKind.PANEL, panelSlot.layer)
        assertTrue(statusSlot.swallowHit)
        assertTrue(panelSlot.swallowHit)
        assertEquals(base + ROW_STATUS, statusSlot.rowStart)
        assertEquals(base + ROW_PANEL, panelSlot.rowStart)

        assertTrue(controller.interceptHit(base + ROW_STATUS, 0))
        assertTrue(controller.interceptHit(base + ROW_PANEL, 0))
        assertFalse(controller.interceptHit(base + ROW_HEADER, 0))
        assertFalse(controller.interceptHit(base + ROW_BUTTON, 0))

        val rows = controller.renderOpenRows()
        assertEquals(listOf(PKG_HUD, PKG_SKIN), rows.map { it.packageId })
        assertEquals(listOf(1, 1), rows.map { it.activeClaims })
        assertEquals(0, rows.sumOf { it.conflictCount })
        assertTrue(rows.all { it.enabled })
    }

    /**
     * 运行期声明：首帧只有先声明的包，另一个包运行中 declare 后同一帧链路上出现第二层；
     * 撤销句柄只摘掉自己那一条（sink 级端到端，真装配见类注释的 TODO(verify)）。
     */
    @Test
    fun runtimeDeclarationAddsSecondPackageAndRevokeOneRollsBack() {
        val screen = exampleScreen()
        val base = screen.visibleRowBase
        val metrics = metricsOf(screen)
        val controller = HybridRenderController()
        controller.setEnabled(true)
        val sink = controller.asModRenderSink()
        val loaded = loadAll()

        val hudHandle = sink.declare(PKG_HUD, loaded.getValue(PKG_HUD).screens.single())
        val first = controller.syncFrame(screen, SCREEN_FUNCTION, 1L, metrics)
        assertEquals(1, first.slots.size)
        assertEquals("status", first.slots.single().id)
        assertEquals(LayerKind.DECOR, first.slots.single().layer)

        val skinHandle = sink.declare(PKG_SKIN, loaded.getValue(PKG_SKIN).screens.single())
        val second = controller.syncFrame(screen, SCREEN_FUNCTION, 2L, metrics)
        assertEquals(2, second.slots.size)
        assertEquals(setOf("status", "panel"), second.slots.map { it.id }.toSet())
        assertEquals(2, controller.renderOpenRows().size)

        skinHandle.revoke()
        val rolledBack = controller.syncFrame(screen, SCREEN_FUNCTION, 3L, metrics)
        assertEquals(1, rolledBack.slots.size)
        assertEquals("status", rolledBack.slots.single().id)
        assertEquals(listOf(PKG_HUD), controller.renderOpenRows().map { it.packageId })
        assertFalse(controller.interceptHit(base + ROW_PANEL, 0))

        hudHandle.revoke()
        val empty = controller.syncFrame(screen, SCREEN_FUNCTION, 4L, metrics)
        assertTrue(empty.slots.isEmpty())
        assertTrue(controller.renderOpenRows().isEmpty())
        assertEquals(0, controller.surfaceCount())
        assertEquals(0, controller.registry.claimCount())
    }

    /** 单包挂起：只 suspend 名册里的包，另一包照常出槽位；清空名册后两包都恢复。 */
    @Test
    fun disabledPackageSuspendsOnlyThatPackageAndClearingResumesIt() {
        val screen = exampleScreen()
        val base = screen.visibleRowBase
        val metrics = metricsOf(screen)
        val controller = HybridRenderController()
        controller.setEnabled(true)
        val sink = controller.asModRenderSink()
        declareAll(sink, loadAll())
        assertEquals(2, controller.syncFrame(screen, SCREEN_FUNCTION, 1L, metrics).slots.size)

        controller.setDisabledPackages(setOf(PKG_HUD))
        assertTrue(controller.registry.isSuspended(PKG_HUD))
        assertFalse(controller.registry.isSuspended(PKG_SKIN))
        val suspended = controller.syncFrame(screen, SCREEN_FUNCTION, 2L, metrics)
        assertEquals(1, suspended.slots.size)
        assertEquals("panel", suspended.slots.single().id)
        val rows = controller.renderOpenRows().associateBy { it.packageId }
        assertFalse(rows.getValue(PKG_HUD).enabled)
        assertTrue(rows.getValue(PKG_SKIN).enabled)
        assertEquals(1, rows.getValue(PKG_SKIN).activeClaims)
        assertFalse(controller.interceptHit(base + ROW_STATUS, 0))
        assertTrue(controller.interceptHit(base + ROW_PANEL, 0))

        controller.setDisabledPackages(emptySet())
        val resumed = controller.syncFrame(screen, SCREEN_FUNCTION, 3L, metrics)
        assertEquals(2, resumed.slots.size)
        assertTrue(controller.renderOpenRows().all { it.enabled })
        assertTrue(controller.interceptHit(base + ROW_STATUS, 0))
        assertTrue(controller.interceptHit(base + ROW_PANEL, 0))
    }

    /** 关态与收口：setEnabled(false) 后状态 OFF 且命中恒 false；整包撤销后注册表零残余。 */
    @Test
    fun offStateStopsHitGateAndRevokeAllLeavesNoResidue() {
        val screen = exampleScreen()
        val base = screen.visibleRowBase
        val metrics = metricsOf(screen)
        val controller = HybridRenderController()
        controller.setEnabled(true)
        val sink = controller.asModRenderSink()
        declareAll(sink, loadAll())
        assertEquals(2, controller.syncFrame(screen, SCREEN_FUNCTION, 1L, metrics).slots.size)
        assertTrue(controller.interceptHit(base + ROW_STATUS, 0))

        assertEquals(HybridOverlayState.OFF, controller.setEnabled(false))
        assertEquals(HybridOverlayState.OFF, controller.state)
        assertFalse(controller.interceptHit(base + ROW_STATUS, 0))
        assertFalse(controller.interceptHit(base + ROW_PANEL, 0))
        assertFalse(controller.interceptHit(base + ROW_HEADER, 0))
        assertEquals(HybridOverlayState.OFF, controller.syncFrame(screen, SCREEN_FUNCTION, 2L, metrics))

        controller.setEnabled(true)
        assertEquals(2, controller.syncFrame(screen, SCREEN_FUNCTION, 3L, metrics).slots.size)
        assertEquals(1, sink.revokeAll(PKG_HUD))
        assertEquals(0, sink.revokeAll(PKG_HUD))
        assertEquals(1, sink.revokeAll(PKG_SKIN))
        assertEquals(0, controller.surfaceCount())
        assertEquals(0, controller.registry.claimCount())
        assertTrue(controller.renderOpenRows().isEmpty())

        val closing = controller.syncFrame(screen, SCREEN_FUNCTION, 4L, metrics)
        assertTrue(closing.slots.isEmpty())
        assertFalse(controller.interceptHit(base + ROW_STATUS, 0))
        assertFalse(controller.interceptHit(base + ROW_PANEL, 0))
    }

    // ---- 夹具与视图构造 ----

    /** 把两份 .screens 侧车落到临时目录：先验资源 sha256 与常量一致，再验落盘字节一致。 */
    private fun writeFixtures(dir: File): List<ScreenManifestSource> {
        val out = mutableListOf<ScreenManifestSource>()
        for ((packageId, sha) in FIXTURE_SHA256) {
            val bytes = resourceBytes(RESOURCE_DIR + packageId + SUFFIX)
            assertEquals("夹具 sha256 漂移：" + packageId, sha, ScreenManifestLoader.sha256(bytes))
            val file = File(dir, packageId + SUFFIX)
            file.writeBytes(bytes)
            assertEquals(sha, ScreenManifestLoader.sha256(file.readBytes()))
            out += ScreenManifestSource(packageId, ScreenManifestRef(packageId + SUFFIX, sha))
        }
        return out
    }

    /** 落盘 + 真装载，供运行期 declare 用例复用同一份真侧车（不手写 RenderDecl）。 */
    private fun loadAll(): Map<String, PackageScreenManifest> {
        val sources = writeFixtures(tempFolder.root)
        val result = ScreenManifestLoader.load(tempFolder.root, sources)
        assertEquals(emptyMap<String, String>(), result.rejected)
        return result.loaded
    }

    /** 一条声明一条声明地喂给渲染汇（真 declare 路径，含校验闸）。 */
    private fun declareAll(sink: ModRenderSink, loaded: Map<String, PackageScreenManifest>) {
        for (manifest in loaded.values) {
            for (decl in manifest.screens) sink.declare(manifest.packageId, decl)
        }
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
        const val PKG_HUD = "example.hud_decor"
        const val PKG_SKIN = "example.status_skin"
        const val RESOURCE_DIR = "render-open-examples/"
        const val SUFFIX = ".screens"
        const val HUD_SHA = "36c38de7f79e6c00bcded89be3ddf229cfd9a3a98238eaec027221b81d84e7de"
        const val SKIN_SHA = "eaefe132864bd93a0a444e8674ea00d168911cf32a596b7fdcf8eb45ef44fae7"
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
        const val ROW_HEADER = 0
        const val ROW_STATUS = 1
        const val ROW_PANEL = 3
        const val ROW_BUTTON = 7
        const val CELL_WIDTH = 8f
        const val CELL_HEIGHT = 16f
        const val CONTENT_LEFT_CELLS = 1.25f
        const val CONTENT_TOP_CELLS = 1.25f
        val FIXTURE_SHA256: Map<String, String> = linkedMapOf(PKG_HUD to HUD_SHA, PKG_SKIN to SKIN_SHA)
    }
}
