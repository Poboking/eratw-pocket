package com.eratw.port.android

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「字号与字体」卡的接线形状哨兵（2026-11-30 融合字体卡改版）。
 *
 * 断的是结构与分工，不是像素：JVM 单测实例化不了 Composable，真机负责渲染。三件事必须钉住 ——
 * ① 卡默认收起、折起态就把「当前档位 / 字体族 / 覆盖率」交代清楚（否则玩家每次都要展开）；
 * ② 字号走分段滑选、字体族走共享单选行，候选族只从随包字体表读，页面内不复制名单；
 * ③ 这张卡已从 7000 行的设置页宿主抽出，宿主不许再长回一份私版单选行。
 */
class FontSettingsCardShapeTest {

    @Test
    fun `字体卡默认收起且摘要交代当前选择`() {
        val card = sourceOf("FontSettingsCard.kt")
        assertTrue("卡必须默认收起（十几行候选不该每次都摊开）", card.contains("initiallyExpanded = false"))
        assertTrue("折起态必须交代当前档位与字体族", card.contains("text.fontSummary("))
        assertTrue("摘要读数只格式化一次（折叠摘要与展开列表同源）", card.contains("fun coveragePercent("))
    }

    @Test
    fun `字号走分段滑选、字体族走共享单选行`() {
        val card = sourceOf("FontSettingsCard.kt")
        assertTrue("四档字号必须收成一条分段滑选", card.contains("SegmentedSwitcher("))
        assertTrue("字体族必须走设计系统的共享单选行", card.contains("ShellRadioRow("))
        assertTrue("同一组单选必须成组播报", card.contains("selectableGroup()"))
        assertTrue("候选族只从随包字体表读", card.contains("BundledFontFamilies.SELECTABLE"))
        assertTrue("说明句不许再按行数裁切（长译文/大字要能折行）", !card.contains("hintMaxLines"))
    }

    @Test
    fun `字体卡已从设置页宿主抽出且宿主只剩挂载点`() {
        val settings = sourceOf("SettingsActivity.kt")
        assertTrue("宿主不许再留一份 FontCard", !settings.contains("private fun FontCard("))
        assertTrue("宿主不许再留私版单选行", !settings.contains("fun RadioChoiceRow("))
        assertTrue("抽出后仍由宿主挂载", settings.contains("FontCard("))
    }

    @Test
    fun `字体卡的玩家可见文案全部取三语表`() {
        val card = sourceOf("FontSettingsCard.kt")
        assertTrue("单选项文案不许内联字面量", !card.contains("label = \""))
        assertTrue("正文文案不许内联字面量", !card.contains("Text(text = \""))
        val strings = sourceOf("SettingsStrings.kt")
        assertTrue("摘要格式必须进三语表", strings.contains("val fontSummaryFormat"))
        assertTrue("展开态读屏句必须进三语表", strings.contains("val disclosureExpanded"))
        assertTrue("收起态读屏句必须进三语表", strings.contains("val disclosureCollapsed"))
    }

    @Test
    fun `字体卡带实物预览且只画当前选中族`() {
        val card = sourceOf("FontSettingsCard.kt")
        assertTrue("展开后必须挂实物预览", card.contains("FontPreviewPane("))
        assertTrue("预览画的是当前解析出的族", card.contains("family = currentFamily"))
        val pane = sourceOf("FontPreviewPane.kt")
        // 九个族各画一版会同时解码几十 MB CJK 子集（内存闸）；预览一次只看一族。
        assertTrue("预览不许遍历候选族", !pane.contains("SELECTABLE"))
        assertTrue("预览样张必须取三语表", pane.contains("text.fontPreviewSampleSentence"))
        assertTrue("样张里不许内联玩家可见字面量", !pane.contains("Text(text = \""))
    }

    @Test
    fun `样张格数随字号档变而不是恒定`() {
        // 2026-12-07 玩家反馈：换字号档后「今夜月色真美，旅人。」的样张大小不动。
        // 根因在画布几何把格宽钉在基准档常数上，所以这里钉的是**派生链**：
        // 档位列数 → previewFullCells → FontSampleCanvas 的 cells → cell/aspect 两处消费。
        val pane = sourceOf("FontPreviewPane.kt")
        assertTrue("格数必须由当前字号档的列数派生", pane.contains("cells = previewFullCells(columns)"))
        assertTrue("样张画布的格宽必须用随档的 cells（钉回基准档常数就是这条 bug）",
            pane.contains("size.width / cells"))
        assertTrue("画布宽高比也必须随档变，否则换档只会裁字不会放大",
            pane.contains("cells / (lineCount * SAMPLE_LINE_RATIO)"))
    }

    @Test
    fun `族到 Typeface 的创建只剩一条路`() {
        val pane = sourceOf("FontPreviewPane.kt")
        assertTrue("预览必须走共享加载口", pane.contains("BundledTypefaces.of("))
        assertTrue("预览不许自己解码字体（每条路各吞一次异常就会分叉）", !pane.contains("createFromAsset"))
        val canvas = sourceOfIn(
            "../render-canvas/src/main/kotlin/com/eratw/port/render/canvas/CanvasConsoleView.kt",
        )
        assertTrue("正文渲染也必须走同一加载口", canvas.contains("BundledTypefaces.of("))
        assertTrue("正文渲染不许再自带一份 createFromAsset", !canvas.contains("Typeface.createFromAsset"))
        val loader = sourceOfIn(
            "../render-canvas/src/main/kotlin/com/eratw/port/render/canvas/BundledTypefaces.kt",
        )
        assertTrue("缺包必须吞成 null（不许把整帧打挂）", loader.contains("catch (_: RuntimeException)"))
        assertTrue("解码结果要按族缓存（逐字形热路径不许重复解码）", loader.contains("LinkedHashMap"))
    }

    private fun sourceOf(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/com/eratw/port/android/$name"),
            File("../app/src/main/kotlin/com/eratw/port/android/$name"),
        )
        val file = candidates.firstOrNull { it.isFile } ?: error("找不到 $name（试了 ${candidates.joinToString { it.path }}）")
        return file.readText(Charsets.UTF_8).replace("\r\n", "\n")
    }

    /** 观测面不止 app 模块：字体加载口在 `:render-canvas`，路径相对 `app/` 目录。 */
    private fun sourceOfIn(relative: String): String {
        val file = File(relative)
        check(file.isFile) { "找不到 $relative（工作目录 ${File(".").absolutePath}）" }
        return file.readText(Charsets.UTF_8).replace("\r\n", "\n")
    }
}
