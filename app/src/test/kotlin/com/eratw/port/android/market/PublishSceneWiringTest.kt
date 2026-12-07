package com.eratw.port.android.market

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 发布档接线的源码形状闸（2026-12-04「选完文件毫无反应」的回归哨兵）。
 *
 * 病根是一行 `remember`：把发布宿主（装着 files / state 的不可变快照）和表单一起记住，
 * 页面读到的永远是打开工坊那一刻的空文件表——玩家选完 zip 或多份口上，界面上不会有任何
 * 变化，看起来像选择器没回调。当时没有任何用例钉「宿主必须每帧现取」，所以只能靠人眼复现。
 *
 * 判据是纯文本：只钉住「表单被 remember、场景每次重装」这两条骨架，不钉排版与文案——
 * 布局怎么改都行，但把 host 塞回 remember 就等于把那只 bug 请回来。
 */
class PublishSceneWiringTest {

    private val page: String = read("market/WorkshopPage.kt")

    private val settings: String = read("SettingsActivity.kt")

    @Test
    fun `表单跨档存活，发布宿主每次重组现取`() {
        assertTrue(
            "表单必须被 remember(publish?.prefill) 记住，否则切档会丢填了一半的元数据",
            page.contains("val publishForm = remember(publish?.prefill)"),
        )
        assertTrue(
            "场景要用最新的 host 现拼（WorkshopPublishScene(it, form)）",
            page.contains("WorkshopPublishScene(it, form)"),
        )
        assertFalse(
            "宿主塞进 remember 会让 files / state 永远是打开工坊那一刻的快照（选完文件没反应）",
            page.contains("WorkshopPublishScene(it, PublishForm(it.prefill))"),
        )
    }

    /**
     * 读链的第二道回归哨兵：玩家手上的口上包顶层不是 `files/`，安装档的顶层合同在发布侧
     * 不成立（会把整包判「不在 zip 根合同内」），**必须走 FREEFORM**；解出来的包内路径又是
     * 相对内容根的，读盘**必须经 [PublishZipPaths.absolute] 拼回**——直接
     * `File(outDir, rel)` 读容器包会一律「找不到文件」。
     */
    @Test
    fun `发布解包走宽松档，读盘路径经规划拼回内容根`() {
        assertTrue(
            "发布侧解 zip 必须走 MarketZip.Layout.FREEFORM（严格档会拒掉 ERB/… 裸口上包）",
            settings.contains("MarketZip.extract(zip, outDir, MarketZip.Layout.FREEFORM)"),
        )
        assertTrue(
            "包内路径相对内容根，读盘必须经 PublishZipPaths.absolute 拼回",
            settings.contains("PublishZipPaths.absolute(plan, rel)"),
        )
        assertTrue("发布读链必须先用 PublishZipPaths.plan 规划内容根", settings.contains("PublishZipPaths.plan("))
        assertFalse(
            "严格档（不带 layout）解玩家口上包会被顶层合同整体拒掉",
            settings.contains("MarketZip.extract(zip, outDir)"),
        )
    }

    /** 源码定位：单测工作目录随任务变（模块目录 / 仓根），两种候选都试。 */
    private fun read(relative: String): String {
        val candidates = listOf(
            File("src/main/kotlin/com/eratw/port/android/$relative"),
            File("../app/src/main/kotlin/com/eratw/port/android/$relative"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到 $relative（试了 ${candidates.joinToString { it.path }}）")
        return file.readText(Charsets.UTF_8).replace("\r\n", "\n")
    }
}
