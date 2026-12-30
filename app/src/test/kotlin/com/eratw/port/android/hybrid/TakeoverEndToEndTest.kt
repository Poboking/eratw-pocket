package com.eratw.port.android.hybrid

import com.eratw.port.android.ModRuntimeAssembly
import com.eratw.port.android.ModRuntimeSession
import com.kotera.port.core.fn.NativeMethodRegistry
import com.kotera.port.core.mod.ModRenderSink
import com.kotera.port.core.patch.ManifestCodec
import com.kotera.port.core.patch.ModuleDescriptor
import com.kotera.port.core.patch.ScreenManifestRef
import com.kotera.port.core.vars.VariableStore
import com.kotera.port.modapi.EraMod
import com.kotera.port.modapi.ModContext
import com.kotera.port.modapi.render.RenderDecl
import com.kotera.port.modapi.render.RenderRegistration
import com.kotera.port.modapi.render.RenderStatus
import com.kotera.port.render.api.FragmentRole
import com.kotera.port.render.api.PackageScreenManifest
import com.kotera.port.render.api.RenderContent
import com.kotera.port.render.api.RenderTemplate
import com.kotera.port.render.api.ScreenManifestCodec
import com.kotera.port.render.canvas.ConsoleGridMetrics
import com.kotera.port.render.frame.HitPolicy
import com.kotera.port.render.frame.LayerKind
import com.kotera.port.render.view.ConsoleScreen
import com.kotera.port.render.view.ScreenRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 整屏接管端到端（HYBRID-OPEN-W4B A4）：真夹具字节 → 真解码 → 真装载盖章 → 真装配声明 → 真帧泵推导。
 *
 * 链路口径逐段走生产入口，不构造面冒充装包：
 *
 * 1. `decl/takeover-fullscreen-decor.screens` 的真字节交给 [ScreenManifestCodec.decode]；
 * 2. 同一份字节落盘后由 [ScreenManifestLoader.load] 走生产装载路径（sha256 闸 + 解码 + 结构闸），
 *    盖章逻辑就是装载器内部那一行「根级意图逐屏盖到 RenderDecl.takeover」；
 * 3. 装配走 [ModRuntimeAssembly.attach] 真入口：`mods/rt2` 下的 RT2MANIFEST/9 指针 + 侧车 →
 *    installStaticScreens 里的 `sink.declare(packageId, screen)`，与生产装配行同一处；
 * 4. 帧泵走 [HybridRenderController.syncFrame]，判据全在控制器推导（不是用例直接 set 档位）。
 *
 * 三条断言各自证明什么：
 * - 整屏接管成立：FULLSCREEN + [HybridRenderController.isCoveringOriginalDraw] 为 true，
 *   且 BASE 槽位被视口归一成整屏（这才是「原版绘制可被抑制」的依据）；
 * - 整屏接管不吞装饰：同一帧里 DECOR 层槽位仍在（夹具同一屏声明 BASE + DECOR 两条认领）；
 * - 卸载同帧恢复：`revokeAll` 之后**同一代**帧（frameRevision 不前进）再推进一次即为 OVERLAY，
 *   证明撤销走的是 invalidateFrame 失效路径，而不是靠新帧号绕过缓存。
 *
 * 夹具只落在 [TemporaryFolder] 下，不读也不写语料与主资源目录里的任何字节；
 * 生产代码一个字符都不动。
 */
class TakeoverEndToEndTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val logs = mutableListOf<String>()

    /**
     * 段 1 + 段 2：真夹具字节 → 解码（根级 takeover 认成全屏）→ 装载器逐屏盖章。
     *
     * 断言「解码后元素级 takeover 仍为 null」是刻意的：盖章是装载器的职责（上游 declare 只读元素），
     * 解码器不该预填；两者分界一旦糊掉，`declare(packageId, screen)` 这条生产装配行就拿不到意图。
     */
    @Test
    fun fixtureBytesDecodeThenLoaderStampsTakeoverOntoEveryScreen() {
        val bytes = resourceBytes(FIXTURE)
        val text = bytes.toString(Charsets.UTF_8)
        assertFalse(
            "夹具必须在磁盘上是 LF（decl/.gitattributes 已钉 eol=lf，核心层禁 CR 行尾）",
            text.contains('\r'),
        )

        val decoded = ScreenManifestCodec.decode(text)
        assertEquals(PKG, decoded.packageId)
        assertEquals(1, decoded.screens.size)
        assertEquals(PackageScreenManifest.TAKEOVER_FULLSCREEN, decoded.takeover)

        val screen = decoded.screens.single()
        assertEquals(SCREEN_ID, screen.screenId)
        assertEquals(listOf(FragmentRole.PANEL, FragmentRole.STATUS), screen.claims.map { it.role })
        assertEquals(listOf(LayerKind.BASE, LayerKind.DECOR), screen.claims.map { it.layer })
        assertNull("元素级 takeover 由装载器盖章，解码器不预填", screen.takeover)
        assertEquals(HitPolicy.SWALLOW, screen.claims[1].hitPolicy)
        assertEquals(
            RenderTemplate.BADGE_ROW,
            (screen.claims[1].content as RenderContent.Template).template,
        )

        val dir = tempFolder.newFolder("rt2")
        File(dir, PKG + SUFFIX).writeBytes(bytes)
        val sha = ScreenManifestLoader.sha256(bytes)
        val result = ScreenManifestLoader.load(
            dir,
            listOf(ScreenManifestSource(PKG, ScreenManifestRef(PKG + SUFFIX, sha))),
        )
        assertEquals(emptyMap<String, String>(), result.rejected)
        val loaded = result.loaded.getValue(PKG)
        assertEquals(PackageScreenManifest.TAKEOVER_FULLSCREEN, loaded.takeover)
        assertTrue(
            loaded.screens.toString(),
            loaded.screens.all { it.takeover == PackageScreenManifest.TAKEOVER_FULLSCREEN },
        )

        // 声明面自洽：编码回写仍带根属性，再解码仍认全屏（作者面 encode 与装载面 decode 同源）。
        val encoded = ScreenManifestCodec.encode(loaded)
        assertTrue(encoded, encoded.contains("takeover=\"fullscreen\""))
        assertEquals(PackageScreenManifest.TAKEOVER_FULLSCREEN, ScreenManifestCodec.decode(encoded).takeover)
    }

    /**
     * 段 3 + 段 4a/4b：真装配声明 → 一帧推导出 FULLSCREEN → 抑制判据成立 → DECOR 槽位仍在。
     *
     * 这里断言的是「整屏接管成立」的两条硬判据：
     * - 档位与抑制判据（FULLSCREEN 且 BASE 已交付）；
     * - BASE 槽位被 [HybridRenderController] 归一成整个视口 —— 没有这一步，FULLSCREEN 只是空话。
     * 装饰层断言则证明整屏接管不吞 DECOR：同一帧里状态带仍在自己的行带上。
     */
    @Test
    fun realAttachDeclaresStampedFullscreenAndCoversOriginalDraw() {
        val h = openRealSession()

        assertTrue(logs.toString(), logs.contains("mod.render pkg=" + PKG + " screens=1"))
        assertEquals(1, h.sink.declares.size)
        val (declaredPackage, declaredDecl) = h.sink.declares.single()
        assertEquals(PKG, declaredPackage)
        assertEquals(
            "装配行 ModRuntimeAssembly.kt:972 拿到的必须是装载器盖过章的声明",
            PackageScreenManifest.TAKEOVER_FULLSCREEN,
            declaredDecl.takeover,
        )
        assertEquals(1, h.controller.surfaceCount())

        val state = h.controller.syncFrame(h.screen, SCREEN_FUNCTION, 1L, h.metrics)
        assertTrue(state.enabled)
        assertEquals(TakeoverMode.FULLSCREEN, state.takeoverMode)
        assertEquals(TakeoverMode.FULLSCREEN, h.controller.takeoverMode)
        assertTrue("FULLSCREEN 且 BASE 已交付时必须抑制原版绘制", h.controller.isCoveringOriginalDraw())

        assertEquals(2, state.slots.size)
        val byId = state.slots.associateBy { it.id }
        val baseSlot = requireNotNull(byId["panel"]) { "缺 BASE 层整屏铺底槽位" }
        val decorSlot = requireNotNull(byId["status"]) { "整屏接管不许吞掉 DECOR 层槽位" }
        assertEquals(LayerKind.BASE, baseSlot.layer)
        assertEquals(LayerKind.DECOR, decorSlot.layer)

        // BASE 归一成整视口：行带 = 视口行基址 + 视口行数，列带 = 整个可见列宽。
        assertEquals(h.metrics.visibleRowBase, baseSlot.rowStart)
        assertEquals(h.metrics.visibleRowBase + h.metrics.viewportRows, baseSlot.rowEnd)
        assertEquals(0, baseSlot.colStart)
        assertEquals(h.metrics.viewportCols, baseSlot.colEnd)

        // DECOR 仍在自己的行带上，且照常吞触摸（装饰层不因整屏接管而失效）。
        assertEquals(h.metrics.visibleRowBase + ROW_STATUS, decorSlot.rowStart)
        assertTrue(h.controller.interceptHit(h.metrics.visibleRowBase + ROW_STATUS, 0))

        h.session.shutdown()
    }

    /**
     * 段 4c：撤销同一帧恢复 —— `revokeAll` 之后用**同一个 frameRevision** 再推进一次，
     * 档位必须回到 OVERLAY 且抑制判据为 false。
     *
     * 故意不递增帧号：生产路径靠 unregisterSurface → invalidateFrame 把帧键置脏，
     * 若哪天改成只比帧号，这条用例会在同帧读到缓存里的 FULLSCREEN 而报警。
     */
    @Test
    fun sameFrameRevokeDowngradesFullscreenToOverlay() {
        val h = openRealSession()
        val covering = h.controller.syncFrame(h.screen, SCREEN_FUNCTION, 1L, h.metrics)
        assertEquals(TakeoverMode.FULLSCREEN, covering.takeoverMode)
        assertTrue(h.controller.isCoveringOriginalDraw())

        assertEquals(1, h.sink.revokeAll(PKG))
        assertEquals("撤销后同帧不许再靠缓存判整屏", 0, h.controller.surfaceCount())

        val after = h.controller.syncFrame(h.screen, SCREEN_FUNCTION, 1L, h.metrics)
        assertTrue(after.enabled)
        assertEquals(TakeoverMode.OVERLAY, after.takeoverMode)
        assertEquals(TakeoverMode.OVERLAY, h.controller.takeoverMode)
        assertFalse(h.controller.isCoveringOriginalDraw())
        assertTrue("整包撤销后 BASE 与 DECOR 槽位一并消失", after.slots.isEmpty())
        assertEquals(0, h.controller.registry.claimCount())

        h.session.shutdown()
        assertEquals(0, h.controller.surfaceCount())
    }

    // ---- 夹具、装配与视图构造（样板抄既有 RenderOpenJ8AttachTest 的最小会话）----

    /** 一次真装配会话：控制器 + 录制汇（转发生成 sink）+ 会话 + 活屏与坐标桥快照。 */
    private class Harness(
        val controller: HybridRenderController,
        val sink: RecordingSink,
        val session: ModRuntimeSession,
        val screen: ConsoleScreen,
        val metrics: ConsoleGridMetrics,
    )

    /**
     * 走生产唯一装配入口：侧车 + RT2MANIFEST/9 指针落进临时 `mods/rt2`，attach 时由
     * installStaticScreens 真解码、真装载、真 `sink.declare`。
     */
    private fun openRealSession(): Harness {
        val gameRoot = tempFolder.newFolder(GAME_DIR)
        val bytes = resourceBytes(FIXTURE)
        val rt2Dir = ModRuntimeAssembly.manifestDirFor(gameRoot).also { it.mkdirs() }
        val sidecar = File(rt2Dir, PKG + SUFFIX)
        sidecar.writeBytes(bytes)
        val sha = ScreenManifestLoader.sha256(bytes)
        assertEquals(sha, ScreenManifestLoader.sha256(sidecar.readBytes()))
        val descriptor = ModuleDescriptor(
            packageId = PKG,
            screenManifest = ScreenManifestRef(PKG + SUFFIX, sha),
        )
        File(rt2Dir, PKG + MANIFEST_SUFFIX).writeBytes(ManifestCodec.encode(descriptor))

        val controller = HybridRenderController()
        controller.setEnabled(true)
        val sink = RecordingSink(controller.asModRenderSink { line -> logs += line })
        val session = requireNotNull(
            ModRuntimeAssembly.attach(
                gameRoot = gameRoot,
                store = VariableStore(),
                nativeRegistry = NativeMethodRegistry(),
                onVmThread = { true },
                enabled = true,
                logSink = { line -> logs += line },
                modProviders = listOf(PKG to SilentMod()),
                renderSink = sink,
            ),
        ) { "开态 attach 必须返回会话" }

        val screen = exampleScreen()
        return Harness(controller, sink, session, screen, metricsOf(screen))
    }

    /** 转发式录制汇：不在用例里另起一条渲染路径，只把装配行真正递下来的声明抄一份。 */
    private class RecordingSink(private val delegate: ModRenderSink) : ModRenderSink {

        val declares: MutableList<Pair<String, RenderDecl>> = ArrayList()

        override fun declare(packageId: String, decl: RenderDecl): RenderRegistration {
            declares += packageId to decl
            return delegate.declare(packageId, decl)
        }

        override fun revokeAll(packageId: String): Int = delegate.revokeAll(packageId)

        override fun status(packageId: String): RenderStatus = delegate.status(packageId)
    }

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
        const val PKG = "example.takeover_fullscreen_decor"
        const val SCREEN_ID = "takeover.fullscreen.decor"
        const val FIXTURE = "decl/takeover-fullscreen-decor.screens"
        const val SUFFIX = ".screens"
        const val MANIFEST_SUFFIX = ".manifest"
        const val GAME_DIR = "game"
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
        const val CELL_WIDTH = 8f
        const val CELL_HEIGHT = 16f
        const val CONTENT_LEFT_CELLS = 1.25f
        const val CONTENT_TOP_CELLS = 1.25f
    }
}
