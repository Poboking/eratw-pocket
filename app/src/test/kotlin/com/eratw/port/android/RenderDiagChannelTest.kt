package com.eratw.port.android

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 慢帧帧分解读数的**行为 + 装配 + 线程姿态**哨兵（2026-12-12 修正口径，纯诊断）。
 *
 * 为什么要有这一笔：314 份真机报告里 7 份有 `slowui onDraw ms=`（最长 8438），调用栈钉在
 * drawTextPasses / drawText，但报告里一条帧内分解都没有 —— 「8438 ms 慢在哪一段」只能猜。
 * 本通道把 `debugStats()` 的分解接进报告，但**取数不许发生在 UI 线程**：慢帧回调里只落
 * 一个标记（两个标量），读数在报告线程生成报告时才取。
 *
 * 钉五件事：
 * 1. 未标记慢帧 ⇒ 报告只有标题 + 一行说明；
 * 2. 有标记 + 读数口 ⇒ 报告带时刻 / 毫秒数 / 位图 MiB / 帧分解全文；
 * 3. 有标记但读数口缺失 ⇒ 退化成一行说明 + 标记行，绝不假装有读数；
 * 4. **标记路径零取数**：`markSlowFrame` 函数体里不许出现 `debugStats` / `Probe` / `view`，
 *    全文件 `view.debugStats()` 只许出现一次（`probeNow`）；
 * 5. 接线各就位：MainActivity 在 `pinSlowUi` 冷却闸之后才发标记、且 attach/detach 成对；
 *    ErrorReportCollector 轻量路与完整路都带 `reportLines()`。
 *
 * 行为面用 [RenderDiagChannel.installProbeForTest] 注入读数口替身，免在 JVM 上构造
 * Android View；装配面只能做源码哨兵（MainActivity / Collector 碰 View / Build，JVM 起不来）。
 */
class RenderDiagChannelTest {

    @After
    fun tearDown() {
        RenderDiagChannel.resetForTest()
    }

    private fun sourceOf(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/com/eratw/port/android/$name"),
            File("../app/src/main/kotlin/com/eratw/port/android/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到 $name（试过 ${candidates.joinToString { it.path }}）")
        return file.readText(Charsets.UTF_8).replace("\r\n", "\n")
    }

    @Test
    fun `未标记慢帧时只有标题和一行说明`() {
        RenderDiagChannel.resetForTest()
        val lines = RenderDiagChannel.reportLines()
        assertEquals(3, lines.size)
        assertEquals("", lines[0])
        assertEquals(RenderDiagChannel.SECTION_TITLE, lines[1])
        assertEquals(RenderDiagChannel.NO_FRAME_LINE, lines[2])
        assertTrue("说明行要点明阈值", lines[2].contains(SlowUiGate.FRAME_SLOW_MS.toString()))
    }

    @Test
    fun `有标记时报告带毫秒数位图MiB和帧分解全文`() {
        val stats = "onDraw=12 repaint=3 f.frames=8 f.drawUsPerFrame=479 f.textCalls=2910 " +
            "f.textUsPerFrame=2270 f.cmds=2911 f.rows=24"
        RenderDiagChannel.installProbeForTest {
            RenderDiagChannel.Probe(stats = stats, viewBytes = 52L * 1024L * 1024L)
        }
        RenderDiagChannel.markSlowFrame(frameMs = 8438L, pinnedAtMs = 5_572_091L)
        val lines = RenderDiagChannel.reportLines()
        assertEquals(4, lines.size)
        assertEquals(RenderDiagChannel.SECTION_TITLE, lines[1])
        assertTrue("带 pinnedAtMs 时刻", lines[2].contains("t=5572091ms"))
        assertTrue("带单帧墙钟毫秒", lines[2].contains("onDraw=8438ms"))
        assertTrue("位图字节换算 MiB（取整）", lines[2].contains("本屏位图=52MiB"))
        assertEquals("debugStats 全文逐字带出（f. 分解在这里）", stats, lines[3])
        assertTrue("分解里必须有 drawText 每帧均值", lines[3].contains("f.textUsPerFrame="))
    }

    @Test
    fun `有标记但读数口缺失时如实退化成说明行`() {
        RenderDiagChannel.installProbeForTest(null)
        RenderDiagChannel.markSlowFrame(frameMs = 1200L, pinnedAtMs = 9_000L)
        val lines = RenderDiagChannel.reportLines()
        assertEquals(4, lines.size)
        assertEquals(RenderDiagChannel.NO_PROBE_LINE, lines[2])
        assertTrue("退化时仍带慢帧自己的读数", lines[3].contains("onDraw=1200ms") && lines[3].contains("t=9000ms"))
    }

    @Test
    fun `标记路径零取数 - 慢帧回调不碰View不拼串不清计数`() {
        val channel = sourceOf("RenderDiagChannel.kt")
        // 取数点唯一：只有 probeNow 里读 View（KDoc 里提到 debugStats 不算）。
        assertEquals(
            "全文件只许有一处 view.debugStats()，且必须在 probeNow 里",
            1,
            Regex("view\\.debugStats\\(\\)").findAll(channel).count(),
        )
        val afterProbe = channel.substringAfter("private fun probeNow()")
        assertTrue("取数点确实在 probeNow 里", afterProbe.contains("view.debugStats()"))
        // 标记函数体（到下一个 KDoc 为止）里不许出现任何取数痕迹。
        val markBody = channel.substringAfter("fun markSlowFrame(").substringBefore("    /**")
        assertTrue("标记路径不得读 debugStats", !markBody.contains("debugStats"))
        assertTrue("标记路径不得构造 Probe", !markBody.contains("Probe"))
        assertTrue("标记路径不得碰 View 引用", !markBody.contains("view"))
        assertTrue("标记路径确实只落两个标量", markBody.contains("Mark(frameMs, pinnedAtMs)"))
    }

    @Test
    fun `接线 - 标记在冷却闸之后且两处报告路都带取数`() {
        val main = sourceOf("MainActivity.kt")
        assertTrue(
            "slowFrameNotify 必须经 pinSlowUi 的回调落标记（保证已过冷却）",
            main.contains("pinSlowUi(SlowUiGate.framePhase(ms)) { pinnedAtMs ->") &&
                main.contains("RenderDiagChannel.markSlowFrame(ms, pinnedAtMs)"),
        )
        val gate = "if (!SlowUiGate.shouldPin(nowMs, lastSlowUiPinAtMs)) return"
        assertTrue(
            "pinSlowUi 必须在 shouldPin 放行之后才发标记",
            main.contains(gate) && main.indexOf("onPinned?.invoke(nowMs)") > main.indexOf(gate),
        )
        assertTrue("装配期必须挂读数口", main.contains("RenderDiagChannel.attach(consoleView)"))
        assertTrue("销毁期必须摘读数口", main.contains("RenderDiagChannel.detach(consoleView)"))

        val collector = sourceOf("ErrorReportCollector.kt")
        assertEquals(
            "轻量路与完整路都要带 reportLines()，少一路 = 一半分享没现场",
            2,
            Regex("RenderDiagChannel\\.reportLines\\(\\)").findAll(collector).count(),
        )
    }
}
