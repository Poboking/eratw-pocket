package com.kotera.port.render.canvas

import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 整屏接管「绘制抑制闸」的源码面哨兵（W4B Lane A / A1）。
 *
 * ## 为什么是源码面
 *
 * 与 [BusyIndicatorDrawWiringTest]、[CanvasOverlayAndMetricsCacheAuditTest] 同口径：[CanvasConsoleView]
 * 是 Android `View`，本模块只有纯 JVM 单测，实例化要真 `ConsoleScreen` / `Viewport` / 布局测量。
 * 这里只钉可判的形状与顺序，钉死三件事：
 *
 * 1. 缺省关：不接线时恒 false，绘制调用序列与加闸前逐位相同；
 * 2. 抑制生效：`onDraw` 里每一处 `drawScreen` 都处在抑制闸之下，闸外仍画忙碌横带；
 * 3. 泵不许被跳过：`pump` 早于抑制判定、且不在任何抑制分支内部 —— 谁把泵挪进闸内，本类当场红。
 */
class CanvasTakeoverSuppressTest {

    private val src: String by lazy {
        Path.of("").toAbsolutePath()
            .resolve("src/main/kotlin/com/eratw/port/render/canvas/CanvasConsoleView.kt")
            .readText()
    }

    /** 取某个签名的函数体（按大括号配平；与 CanvasOverlayAndMetricsCacheAuditTest 同一把尺）。 */
    private fun bodyOf(signature: String): String {
        val start = src.indexOf(signature)
        assertTrue(start >= 0, "源码里找不到 $signature")
        val open = src.indexOf('{', start)
        assertTrue(open >= 0, "$signature 后没有函数体")
        var depth = 0
        var i = open
        while (i < src.length) {
            when (src[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return stripComments(src.substring(open + 1, i))
                }
                else -> {}
            }
            i++
        }
        error("$signature 的函数体没有配平")
    }

    private fun stripComments(body: String): String = body.lineSequence().joinToString("\n") { line ->
        val i = line.indexOf("//")
        if (i >= 0) line.substring(0, i) else line
    }

    private val drawBody: String by lazy { bodyOf("override fun onDraw(") }

    /** 某位置在函数体里的大括号嵌套层级（配平计数，用来判分支嵌套）。 */
    private fun depthAt(index: Int): Int {
        var depth = 0
        for (i in 0 until index) when (drawBody[i]) {
            '{' -> depth++
            '}' -> depth--
            else -> {}
        }
        return depth
    }

    /** 从开括号处按配平找出配对闭括号的下标（找不到即判红，不静默取到文件尾）。 */
    private fun matchingBrace(open: Int): Int {
        var depth = 0
        for (j in open until drawBody.length) {
            when (drawBody[j]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return j
                else -> {}
            }
        }
        assertTrue(false, "抑制守卫的花括号没有配平")
        return drawBody.length - 1
    }

    /** 一条抑制守卫的结束下标：带花括号按配平，单语句取到行尾。 */
    private fun guardEnd(from: Int): Int {
        val marker = "if (!baseDrawSuppressed())"
        var i = from + marker.length
        while (i < drawBody.length && drawBody[i] == ' ') i++
        if (i >= drawBody.length || drawBody[i] != '{') {
            val nl = drawBody.indexOf('\n', i)
            return if (nl < 0) drawBody.length - 1 else nl
        }
        return matchingBrace(i)
    }

    /** 抑制守卫的 [起, 止] 区间。 */
    private fun guardRanges(): List<IntRange> {
        val marker = "if (!baseDrawSuppressed())"
        val out = ArrayList<IntRange>()
        var from = drawBody.indexOf(marker)
        while (from >= 0) {
            val end = guardEnd(from)
            out += from..end
            from = drawBody.indexOf(marker, end + 1)
        }
        return out
    }

    /** 某段源码在整份文件里的物理行号（1 基）。 */
    private fun lineOf(needle: String): Int {
        val at = src.indexOf(needle)
        assertTrue(at >= 0, "源码里找不到 $needle")
        return src.take(at).count { it == '\n' } + 1
    }

    /** 缺省关：注入点缺省恒 false，且 KDoc 写清「抑制 = 不画，不是不泵」与关态成本。 */
    @Test
    fun `缺省关闭时绘制序列与加闸前一致`() {
        assertTrue(
            Regex("""var baseDrawSuppressed: \(\) -> Boolean = \{ false \}""").containsMatchIn(src),
            "注入点必须缺省 { false }：不接线时 onDraw 的绘制调用序列与加闸前逐位相同",
        )
        val at = src.indexOf("var baseDrawSuppressed")
        val doc = src.substring((at - 2400).coerceAtLeast(0), at)
        assertTrue(doc.contains("/**"), "注入点上方必须有 KDoc")
        assertTrue(doc.trimEnd().endsWith("*/"), "KDoc 必须紧贴声明（中间不许夹别的代码）")
        assertTrue(doc.contains("照常泵"), "KDoc 必须写清「抑制 = 不画，不是不泵」")
        assertTrue(doc.contains("不画"), "KDoc 必须写清抑制只跳过绘制")
        assertTrue(doc.contains("零分配"), "KDoc 必须写清关态成本（一次布尔读 + 零分配）")
    }

    /** 抑制生效：每一处 drawScreen 都在抑制闸内，闸外仍画忙碌横带。 */
    @Test
    fun `每一处 drawScreen 都在抑制闸之下`() {
        val guards = guardRanges()
        assertEquals(2, guards.size, "feed 分支与无 feed 兜底分支各需一处 if (!baseDrawSuppressed()) 守卫")
        val screens = Regex("""drawScreen\(canvas, """).findAll(drawBody).map { it.range.first }.toList()
        assertEquals(2, screens.size, "onDraw 只应有 feed 与兜底两处 drawScreen")
        for (pos in screens) {
            assertTrue(guards.any { pos in it }, "位置 $pos 的 drawScreen 不在抑制闸内：抑制帧仍会画内容")
        }
        val band = drawBody.indexOf("drawBusyIndicatorBand(canvas, attached)")
        assertTrue(band > 0, "feed 分支的忙碌横带不许被删")
        assertFalse(guards.any { band in it }, "忙碌横带不许被挪进抑制分支（两条路径都要画）")
        val ret = drawBody.indexOf("return", band)
        assertTrue(ret > band, "横带必须在 feed 分支 return 之前")
    }

    /** 反向证明：泵先于抑制判定，且不在任何抑制分支内部。 */
    @Test
    fun `泵先于抑制判定且不在抑制分支内`() {
        val pump = drawBody.indexOf("attached.pump()")
        assertTrue(pump >= 0, "feed 分支必须泵")
        val guards = guardRanges()
        assertTrue(guards.isNotEmpty(), "找不到抑制守卫")
        assertFalse(guards.any { pump in it }, "泵被挪进抑制分支：整屏接管会把喂料一起停掉")
        val firstGate = guards.minOf { it.first }
        assertTrue(pump < firstGate, "泵必须发生在抑制判定之前（抑制帧也要推进内容）")
        assertTrue(pump < drawBody.indexOf("baseDrawSuppressed"), "泵必须在文本上先于抑制读口出现")
        assertTrue(
            depthAt(pump) <= depthAt(firstGate),
            "泵的嵌套层级不许深于抑制判定：深一层就意味着它被条件包住了",
        )
    }

    /** 顺序：泵 -> 抑制判定 -> drawScreen 的物理行号顺序，横带两条路径都能到达。 */
    @Test
    fun `物理行顺序为 泵 到 抑制判定 到 drawScreen`() {
        val pumpLine = lineOf("attached.pump()")
        val gateLine = lineOf("if (!baseDrawSuppressed())")
        val screenLine = lineOf("drawScreen(canvas, attached.screen)")
        val bandLine = lineOf("drawBusyIndicatorBand(canvas, attached)")
        val fallbackLine = lineOf("if (!baseDrawSuppressed()) drawScreen(canvas, screen ?: return)")
        val pumpAt = src.indexOf("attached.pump()")
        val gateAt = src.indexOf("if (!baseDrawSuppressed()) drawScreen(canvas, attached.screen)")
        val screenAt = src.indexOf("drawScreen(canvas, attached.screen)")
        val bandAt = src.indexOf("drawBusyIndicatorBand(canvas, attached)")
        val fallbackAt = src.indexOf("if (!baseDrawSuppressed()) drawScreen(canvas, screen ?: return)")
        assertTrue(pumpAt in 0 until gateAt, "泵($pumpLine) 必须先于抑制判定($gateLine)")
        assertTrue(gateAt in 0 until screenAt, "抑制判定必须与 drawScreen 同一句且在其左（单语句 if）")
        assertTrue(screenLine >= gateLine, "抑制判定($gateLine) 与 drawScreen($screenLine) 同行或更早")
        assertTrue(screenAt < bandAt, "横带($bandLine) 仍在内容绘制之后")
        assertTrue(bandAt in 0 until fallbackAt, "兜底分支的抑制判定($fallbackLine) 在 feed 分支之后")
        val band = drawBody.indexOf("drawBusyIndicatorBand(canvas, attached)")
        assertFalse(guardRanges().any { band in it }, "横带不在抑制块内 ⇒ 抑制与非抑制两条路径都能到达")
        assertEquals(
            2,
            Regex("""baseDrawSuppressed\(\)""").findAll(drawBody).count(),
            "全文两处守卫分属互斥的两条分支 ⇒ 每帧只读一次",
        )
    }

    /** 会话销毁：抑制口必须回缺省关闭，否则死会话的宿主 lambda 会一直压着新会话的原版绘制。 */
    @Test
    fun `releaseSession 把抑制口还原为缺省关闭`() {
        val body = bodyOf("fun releaseSession()")
        assertTrue(
            Regex("""\bbaseDrawSuppressed\s*=\s*\{\s*false\s*\}""").containsMatchIn(body),
            "releaseSession 必须把 baseDrawSuppressed 复位为 { false }：宿主注入的 lambda 会强持接管方状态",
        )
    }
}
