package com.eratw.port.android.hybrid

import com.kotera.port.core.screen.ScreenKey
import com.kotera.port.core.screen.ScreenKeyBuilder
import com.kotera.port.render.api.FragmentClaimDecl
import com.kotera.port.render.api.FragmentRole
import com.kotera.port.render.api.RenderContent
import com.kotera.port.render.api.RenderDecl
import com.kotera.port.render.api.RenderEmphasis
import com.kotera.port.render.api.RenderNode
import com.kotera.port.render.api.RenderTemplate
import com.kotera.port.render.api.ScreenMatch
import com.kotera.port.render.frame.FragmentControl
import com.kotera.port.render.frame.FragmentGauge
import com.kotera.port.render.frame.FragmentId
import com.kotera.port.render.frame.FragmentKind
import com.kotera.port.render.frame.FragmentRect
import com.kotera.port.render.frame.FragmentSnapshot
import com.kotera.port.render.frame.LayerKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DeclarativeRenderSurface 的纯 JVM 钉子（HYBRID-OPEN-W4A 任务 C）。
 *
 * 只断言数据面：屏命中、声明翻译、槽位坐标、节点树形状与失败降级。像素绘制与
 * Compose 主题不在本面，避免把渲染器缺陷混进声明面用例。
 */
class DeclarativeRenderSurfaceTest {

    private val screenKey: ScreenKey = ScreenKeyBuilder.buildTexts(FUNCTION, listOf("行一", "行二", "行三"))

    @Test
    fun sevenRenderNodePrimitivesComeBackAsDeclarativeRoot() {
        val nodes = listOf<RenderNode>(
            RenderNode.Row("n.row", listOf(RenderNode.Text("n.row.text", "横排"))),
            RenderNode.Column("n.col", listOf(RenderNode.Text("n.col.text", "纵排"))),
            RenderNode.Text("n.text", "正文"),
            RenderNode.Gauge("n.gauge", "体力", 7, 9),
            RenderNode.Button("n.button", "确定", "1"),
            RenderNode.Badge("n.badge", "标记", "明细"),
            RenderNode.ImageSlot("n.image", "face", "立绘"),
        )
        assertEquals(7, nodes.size)
        for (node in nodes) {
            val built = surfaceFor(claim(content = RenderContent.Custom { node }))
            val fragment = textFragment()
            assertEquals(node.key, 1, built.buildClaims(screenKey, listOf(fragment)).size)
            val payload = built.renderSlots(frameFor(fragment)).single().payload
            assertTrue(node.key, payload is HybridFragmentPayload.Declarative)
            val declarative = payload as HybridFragmentPayload.Declarative
            assertEquals(node.key, node::class, declarative.root::class)
            assertEquals(node, declarative.root)
            assertNull(node.key, declarative.tokens)
        }
    }

    @Test
    fun statusBarTemplateBuildsTitleRowAndGauge() {
        val withGauge = templateRoot(
            RenderTemplate.STATUS_BAR,
            textFragment().copy(gauge = FragmentGauge("体力", 3, 5)),
        )
        assertTrue(withGauge is RenderNode.Column)
        val children = (withGauge as RenderNode.Column).children
        assertEquals(2, children.size)
        val titleRow = children[0] as RenderNode.Row
        assertEquals(2, titleRow.children.size)
        assertEquals(RenderEmphasis.STRONG, (titleRow.children[0] as RenderNode.Text).emphasis)
        assertEquals(RenderEmphasis.CAPTION, (titleRow.children[1] as RenderNode.Text).emphasis)
        val gauge = children[1] as RenderNode.Gauge
        assertEquals("体力", gauge.label)
        assertEquals(3, gauge.current)
        assertEquals(5, gauge.max)

        val withoutGauge = templateRoot(RenderTemplate.STATUS_BAR, textFragment())
        assertTrue(withoutGauge is RenderNode.Column)
        val singleChild = (withoutGauge as RenderNode.Column).children.single()
        assertTrue(singleChild is RenderNode.Row)
    }

    @Test
    fun gaugeRowTemplateKeepsEveryReadingAndFallsBackToLabelText() {
        val withGauges = templateRoot(
            RenderTemplate.GAUGE_ROW,
            textFragment().copy(
                gauge = FragmentGauge("体力", 1, 2),
                extraGauges = listOf(FragmentGauge("気力", 3, 4)),
            ),
        )
        assertTrue(withGauges is RenderNode.Column)
        val gauges = (withGauges as RenderNode.Column).children
        assertEquals(2, gauges.size)
        assertTrue(gauges.all { it is RenderNode.Gauge })
        assertEquals(listOf("体力", "気力"), gauges.map { (it as RenderNode.Gauge).label })

        val empty = templateRoot(RenderTemplate.GAUGE_ROW, textFragment())
        assertTrue(empty is RenderNode.Text)
        assertEquals(RenderEmphasis.LABEL, (empty as RenderNode.Text).emphasis)
    }

    @Test
    fun badgeRowTemplateBuildsSingleBadgeFromTitleAndReading() {
        val root = templateRoot(
            RenderTemplate.BADGE_ROW,
            textFragment().copy(title = "标题", fullText = "正文"),
        )
        assertTrue(root is RenderNode.Row)
        val badge = (root as RenderNode.Row).children.single()
        assertTrue(badge is RenderNode.Badge)
        assertEquals("标题", (badge as RenderNode.Badge).label)
        assertEquals("正文", badge.detail)
    }

    @Test
    fun stepperRowTemplatePairsFirstAndLastControl() {
        val root = templateRoot(
            RenderTemplate.STEPPER_ROW,
            textFragment().copy(
                controls = listOf(
                    FragmentControl("－", "90", 0, 2),
                    FragmentControl("＋", "91", 10, 12),
                ),
            ),
        )
        assertTrue(root is RenderNode.Row)
        val children = (root as RenderNode.Row).children
        assertEquals(3, children.size)
        assertEquals("90", (children[0] as RenderNode.Button).submitValue)
        assertEquals(RenderEmphasis.STRONG, (children[1] as RenderNode.Text).emphasis)
        assertEquals("91", (children[2] as RenderNode.Button).submitValue)

        val fallback = templateRoot(RenderTemplate.STEPPER_ROW, textFragment())
        assertTrue(fallback is RenderNode.Text)
    }

    @Test
    fun buttonRowTemplateBuildsOneButtonPerControl() {
        val root = templateRoot(
            RenderTemplate.BUTTON_ROW,
            textFragment().copy(
                controls = listOf(
                    FragmentControl("[A]", "1", 0, 3),
                    FragmentControl("[B]", "2", 4, 7),
                ),
            ),
        )
        assertTrue(root is RenderNode.Row)
        val buttons = (root as RenderNode.Row).children
        assertEquals(2, buttons.size)
        assertTrue(buttons.all { it is RenderNode.Button })
        assertEquals(listOf("1", "2"), buttons.map { (it as RenderNode.Button).submitValue })

        val empty = templateRoot(RenderTemplate.BUTTON_ROW, textFragment())
        assertTrue(empty is RenderNode.Text)
        assertEquals(RenderEmphasis.LABEL, (empty as RenderNode.Text).emphasis)
    }

    @Test
    fun infoCardTemplateDropsDuplicatedTitleLine() {
        val root = templateRoot(
            RenderTemplate.INFO_CARD,
            textFragment().copy(title = "标题", fullText = "标题\n第一行\n第二行"),
        )
        assertTrue(root is RenderNode.Column)
        val children = (root as RenderNode.Column).children
        assertEquals(3, children.size)
        assertEquals(RenderEmphasis.STRONG, (children[0] as RenderNode.Text).emphasis)
        assertEquals("第一行", (children[1] as RenderNode.Text).text)
        assertEquals("第二行", (children[2] as RenderNode.Text).text)
        assertEquals(RenderEmphasis.CAPTION, (children[1] as RenderNode.Text).emphasis)
    }

    @Test
    fun slotRowsAreFragmentRectPlusVisibleRowBase() {
        val fragment = textFragment(rect = FragmentRect(2, 5, 3, 40))
        val built = surfaceFor(claim())
        assertEquals(1, built.buildClaims(screenKey, listOf(fragment)).size)

        val slot = built.renderSlots(frameFor(fragment, visibleRowBase = 100)).single()

        assertEquals(102, slot.rowStart)
        assertEquals(105, slot.rowEnd)
        assertEquals(3, slot.colStart)
        assertEquals(40, slot.colEnd)
        assertEquals("text", slot.id)
        assertEquals(LayerKind.PANEL, slot.layer)
        assertTrue(slot.swallowHit)
    }

    @Test
    fun graphicFragmentsAreAvoidedUnlessDeclaredAsBase() {
        val graphic = textFragment().copy(hasGraphic = true)

        val panel = surfaceFor(claim(layer = LayerKind.PANEL))
        assertTrue(panel.buildClaims(screenKey, listOf(graphic)).isEmpty())
        assertTrue(panel.renderSlots(frameFor(graphic)).isEmpty())

        val decor = surfaceFor(claim(layer = LayerKind.DECOR))
        assertTrue(decor.buildClaims(screenKey, listOf(graphic)).isEmpty())

        val base = surfaceFor(claim(layer = LayerKind.BASE))
        val claims = base.buildClaims(screenKey, listOf(graphic))
        assertEquals(1, claims.size)
        assertEquals(LayerKind.BASE, claims.single().layer)
        assertEquals(LayerKind.BASE, base.renderSlots(frameFor(graphic)).single().layer)
    }

    @Test
    fun customThrowInvalidNodeAndNullDropOnlyThatFragment() {
        val fragment = textFragment()

        val throwLogs = ArrayList<String>()
        val throwing = surfaceFor(claim(content = RenderContent.Custom { error("boom") }), logs = throwLogs)
        assertEquals(1, throwing.buildClaims(screenKey, listOf(fragment)).size)
        assertTrue(throwing.renderSlots(frameFor(fragment)).isEmpty())
        assertTrue(throwLogs.single().contains("custom=throw"))
        assertTrue(throwLogs.single().contains(PACKAGE_ID))

        val invalidLogs = ArrayList<String>()
        val invalid = surfaceFor(
            claim(content = RenderContent.Custom { RenderNode.Text("n.bad", "x".repeat(97)) }),
            logs = invalidLogs,
        )
        assertEquals(1, invalid.buildClaims(screenKey, listOf(fragment)).size)
        assertTrue(invalid.renderSlots(frameFor(fragment)).isEmpty())
        assertTrue(invalidLogs.single().contains("custom=invalid"))

        val nullLogs = ArrayList<String>()
        val returningNull = surfaceFor(claim(content = RenderContent.Custom { null }), logs = nullLogs)
        assertEquals(1, returningNull.buildClaims(screenKey, listOf(fragment)).size)
        assertTrue(returningNull.renderSlots(frameFor(fragment)).isEmpty())
        assertTrue(nullLogs.isEmpty())
    }

    @Test
    fun exactFunctionMatchesOnlyTheSameFunction() {
        assertTrue(claimed(surfaceFor(match = ScreenMatch(FUNCTION)), screenKey))
        assertFalse(claimed(surfaceFor(match = ScreenMatch(FUNCTION)), keyOf("MENUX")))
    }

    @Test
    fun singleStarMatchesEveryFunction() {
        val built = surfaceFor(match = ScreenMatch("*"))
        assertTrue(claimed(built, keyOf("MENU")))
        assertTrue(claimed(built, keyOf("SHOW_SHOP")))
    }

    @Test
    fun trailingStarMatchesOnlyThePrefix() {
        val built = surfaceFor(match = ScreenMatch("SHOW_*"))
        assertTrue(claimed(built, keyOf("SHOW_SHOP")))
        assertTrue(claimed(built, keyOf("SHOW_USERCOM")))
        assertFalse(claimed(built, keyOf("MENU")))
    }

    @Test
    fun minRowsRejectsShorterScreens() {
        val twoRows = ScreenKeyBuilder.buildTexts(FUNCTION, listOf("行一", "行二"))
        val oneRow = ScreenKeyBuilder.buildTexts(FUNCTION, listOf("行一"))
        val built = surfaceFor(match = ScreenMatch(FUNCTION, minRows = 2))
        assertTrue(claimed(built, twoRows))
        assertFalse(claimed(built, oneRow))
    }

    @Test
    fun shapeHashMustMatchExactly() {
        val exact = surfaceFor(match = ScreenMatch(FUNCTION, shapeHash = screenKey.shapeHash))
        assertTrue(claimed(exact, screenKey))
        val different = surfaceFor(match = ScreenMatch(FUNCTION, shapeHash = screenKey.shapeHash xor 1L))
        assertFalse(claimed(different, screenKey))
        assertTrue(different.renderSlots(frameFor(textFragment())).isEmpty())
    }

    private fun claimed(built: DeclarativeRenderSurface, key: ScreenKey): Boolean {
        val fragment = textFragment().copy(id = FragmentId(key.stableId, "text"))
        return built.buildClaims(key, listOf(fragment)).isNotEmpty()
    }

    private fun keyOf(function: String): ScreenKey =
        ScreenKeyBuilder.buildTexts(function, listOf("行一", "行二", "行三"))

    private fun templateRoot(template: RenderTemplate, fragment: FragmentSnapshot): RenderNode {
        val built = surfaceFor(claim(content = RenderContent.Template(template = template)))
        val declared = built.buildClaims(screenKey, listOf(fragment))
        assertEquals(template.wireName, 1, declared.size)
        val payload = built.renderSlots(frameFor(fragment)).single().payload
        return (payload as HybridFragmentPayload.Declarative).root
    }

    private fun textFragment(rect: FragmentRect = FragmentRect(1, 2, 0, 100)): FragmentSnapshot =
        snapshotOf(screenKey.stableId, "text", FragmentKind.TEXT_BLOCK, rect)

    private fun claim(
        content: RenderContent = RenderContent.Template(RenderTemplate.STATUS_BAR),
        layer: LayerKind = LayerKind.PANEL,
    ): FragmentClaimDecl = FragmentClaimDecl(
        role = FragmentRole.TEXT,
        layer = layer,
        content = content,
    )

    private fun surfaceFor(
        vararg claims: FragmentClaimDecl,
        match: ScreenMatch = ScreenMatch(FUNCTION),
        logs: MutableList<String> = ArrayList(),
    ): DeclarativeRenderSurface = DeclarativeRenderSurface(
        packageId = PACKAGE_ID,
        declarations = listOf(RenderDecl("s1", match, claims.ifEmpty { arrayOf(claim()) }.toList())),
        logSink = { logs += it },
    )

    private companion object {
        const val PACKAGE_ID = "pkg.decl"
        const val FUNCTION = "MENU"
    }
}
