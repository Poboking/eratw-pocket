package com.eratw.port.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 运行诊断报告的判读文案（[RunDiagnostics] / [PreviousRunSection]）。
 *
 * Run Ledger 架构后，「导出这一趟」的状态只读进程级内存前台位（不写 `state.txt`），
 * 「上一轮」读上一局自己的目录与 `DeathClassifier` 落盘的判词（异常与否来自归因结果，
 * 不再靠 `running`/`background`/`stopped` 字符串首词猜）。正常收场绝不给「死因判读」。
 */
class RunDiagnosticsVerdictTest {

    private val healthyTrail = listOf(
        "t=4099ms used=134MiB max=512MiB native=25MiB load.session.csv hb=ui:2/publish:-/vm:0 sys=6459MiB lmk=648MiB",
        "t=9500ms used=211MiB max=512MiB native=33MiB turn 53ms hb=ui:5/publish:1013/vm:0 sys=6520MiB lmk=648MiB",
        "t=89240ms used=336MiB max=512MiB native=71MiB trim=uiHidden freed=0MiB bitmap=10->0MiB " +
            "view=12->0MiB native=71->71MiB deep hb=ui:344/publish:1532/vm:1530 sys=6831MiB lmk=648MiB",
    )

    private fun report(
        foreground: Boolean = true,
        trail: List<String> = healthyTrail,
        previous: PreviousRun? = null,
    ): String = RunDiagnostics.reportText(
        trail = trail,
        headerLines = listOf("app 版本：0.2.494 (versionCode 38)"),
        buildStamp = "abc1234",
        generatedAtText = "2026-12-23 18:22:31",
        foreground = foreground,
        previous = previous,
    )

    private fun prev(
        abnormal: Boolean,
        headline: String = "判词标题",
        detail: String = "判词依据",
    ): PreviousRun = PreviousRun(
        verdictAbnormal = abnormal,
        verdictHeadline = headline,
        verdictDetail = detail,
        trail = healthyTrail,
        stage = "stage=boot.首帧后 t=7852ms",
    )

    @Test
    fun `设置页导出时前台位为 true 且仍给资源判读但不给死因`() {
        val text = report(foreground = true)
        assertTrue(text.contains("前台位=true"))
        assertTrue(text.contains("导出这一趟仍在运行"))
        assertFalse(text.contains("死因判读：两者都不高"))
        assertFalse(text.contains("界面不可见后被系统回收"))
        assertTrue(text.contains("本趟资源水位判读："))
    }

    @Test
    fun `导出这一趟在后台时仍明确进程活着且不给死因`() {
        val text = report(foreground = false)
        assertTrue(text.contains("前台位=false"))
        assertTrue(text.contains("导出这一趟进程仍在运行"))
        assertFalse(text.contains("已被系统回收"))
        assertFalse(text.contains("死因判读"))
    }

    @Test
    fun `上一轮正常回收时不给异常标题与死因判读`() {
        val text = report(
            previous = prev(abnormal = false, headline = "后台被系统正常回收（LOW_MEMORY(3)）"),
        )
        assertTrue(text.contains(PreviousRunSection.TITLE_NORMAL))
        assertFalse(text.contains(PreviousRunSection.TITLE))
        assertTrue(text.contains("后台被系统正常回收"))
        assertTrue(text.contains("上一轮判读：非异常退出"))
        assertFalse(text.contains("上一轮死因判读"))
    }

    @Test
    fun `上一轮是 native 崩溃时给异常标题与水位分类并附判词`() {
        val text = report(
            previous = prev(
                abnormal = true,
                headline = "native 崩溃（signal=11 SIGSEGV）",
                detail = "已附系统 trace 摘录",
            ),
        )
        assertTrue(text.contains(PreviousRunSection.TITLE))
        assertTrue(text.contains("native 崩溃"))
        assertTrue(text.contains("上一轮资源水位判读：两者都不高（映射或信号）"))
        assertTrue(text.contains("死因以上方判词为准"))
    }

    @Test
    fun `上一轮是崩溃兜底认领时同样按异常给出读数`() {
        val text = report(previous = prev(abnormal = true, headline = "崩溃兜底已认领并落报告"))
        assertTrue(text.contains(PreviousRunSection.TITLE))
        assertTrue(text.contains("崩溃兜底已认领并落报告"))
    }

    @Test
    fun `上一轮判词未落盘时不印非异常退出也不写异常标题`() {
        val text = report(
            previous = prev(abnormal = false, headline = "").copy(verdictDetail = ""),
        )
        assertTrue(text.contains(PreviousRunSection.TITLE_NORMAL))
        assertTrue(text.contains("（上一局判词未落盘）"))
        assertTrue(text.contains("上一轮判读：尚未归因"))
        assertFalse(text.contains("上一轮判读：非异常退出"))
        assertFalse(text.contains("上一轮资源水位判读"))
        assertFalse(text.contains(PreviousRunSection.TITLE))
    }

    @Test
    fun `导出这一趟空轨迹不预设已死`() {
        val text = report(trail = emptyList())
        assertTrue(text.contains("还没有轨迹采样"))
        assertFalse(text.contains("死在第一次回合边界之前"))
    }
}
