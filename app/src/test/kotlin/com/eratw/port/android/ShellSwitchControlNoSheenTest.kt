package com.eratw.port.android

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置页**切换控件的去流光哨兵**（2026-12-04 波次）。
 *
 * ## 为什么要有这一条
 *
 * 设置页有三处「切换控件」：顶部分区标签条（[ZoneTabs]）、卡内档位滑选
 * （`SegmentedSwitcher` + `SegmentThumb`）、筛选片（`ShellFilterChip`）。它们此前都用
 * **光效**表达选中态 —— 滑块是「分区色纵向渐变 + 顶缘亮线」（镀金）、筛选片叠中央径向光晕、
 * 分区标签描一圈满饱和度彩边。主人观感判为「一股子AI味、廉价」，本波全部拆掉。
 *
 * ## 为什么闸要钉源码
 *
 * 拆光效不是删一行代码就完事：将来任何人给切换控件加回渐变 / 高光线 / 光晕，都不会让任何
 * 现有单测变红（形状闸只看接线，不看颜色），于是这类观感会悄悄回流。本哨兵把「切换控件里
 * 不许出现光效」这条**口径本身**钉住 —— 断的是源码里有没有那些光效写法，不是渲染像素
 * （JVM 单测实例化不了 Composable）。
 *
 * 判据清单：
 * 1. 卡内滑块不许有纵向渐变（镀金）与顶缘亮线；
 * 2. 分区标签条的选中描边不许用满饱和度 accent（要走半透明）；
 * 3. 筛选片不许有径向光晕；
 * 4. 壳层里不再存在「液态横扫」这件光效原语（`shellLiquidGlassSurface` 已整件删除）。
 */
class ShellSwitchControlNoSheenTest {

    @Test
    fun `卡内滑块不许再有镀金渐变与顶缘亮线`() {
        val settings = sourceOf("SettingsActivity.kt")
        val thumb = settings.substringAfter("private fun SegmentThumb(")
            .substringBefore("private fun SegmentCell(")
            .codeOnly()

        assertTrue("滑块必须存在（改动面被摘掉时本闸要报红）", thumb.isNotBlank())
        assertFalse(
            "滑块不许再用纵向渐变（那层镀金是廉价流光的主源）",
            thumb.contains("Brush.verticalGradient"),
        )
        assertFalse(
            "滑块不许再画顶缘亮线（滑块平移时它会横穿整排控件）",
            thumb.contains("height(1.dp)") || thumb.contains("SHEEN"),
        )
        assertTrue(
            "滑块必须走平涂淡底（色值常量），不能退回裸色值",
            thumb.contains("SEGMENT_THUMB_FILL_ALPHA"),
        )
        assertTrue(
            "滑块必须保留发丝边（选中态的第二层信号）",
            thumb.contains("SEGMENT_THUMB_BORDER_ALPHA"),
        )
    }

    @Test
    fun `滑块的位移动画必须保留`() {
        val settings = sourceOf("SettingsActivity.kt")

        assertTrue(
            "滑块平移是「当前第几档」的状态反馈（解释空间关系），不得连它一起删掉",
            settings.contains("animateDpAsState") && settings.contains("ShellMotion.segment()"),
        )
        assertTrue(
            "选中档必须有字重这第三层信号（不靠颜色单通道传意）",
            settings.contains("fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal"),
        )
    }

    @Test
    fun `分区标签条的选中描边必须是半透明而非满饱和`() {
        val settings = sourceOf("SettingsActivity.kt")
        val zoneTabs = settings.substringAfter("private fun ZoneTabs(")
            .substringBefore("private fun NoticeCard(")
            .codeOnly()

        assertTrue("分区标签条必须存在", zoneTabs.isNotBlank())
        assertFalse(
            "选中描边不许直接用满饱和度 accent（深底上读成霓虹灯管）",
            zoneTabs.contains("targetValue = if (selected) option.accent else Color.Transparent"),
        )
        assertTrue(
            "选中描边必须走半透明常量",
            zoneTabs.contains("SEGMENT_TAB_BORDER_ALPHA"),
        )
    }

    @Test
    fun `筛选片不许再有选中微光`() {
        val listItem = sourceOf("ui/design/ShellListItem.kt").codeOnly()

        assertFalse(
            "筛选片不许再叠径向光晕（深底上是一团脏雾，不是被点亮）",
            listItem.contains("Brush.radialGradient"),
        )
        assertFalse(
            "旧的选中微光常量必须随光晕一起删掉",
            listItem.contains("CHIP_SELECTED_GLOW_ALPHA"),
        )
        assertTrue(
            "筛选片选中态必须改由淡底 + 半透明边承担",
            listItem.contains("CHIP_SELECTED_FILL_ALPHA") &&
                listItem.contains("CHIP_SELECTED_BORDER_ALPHA"),
        )
    }

    @Test
    fun `壳层不再有液态横扫光效原语`() {
        val glass = sourceOf("ui/design/ShellGlass.kt")
        val motion = sourceOf("ui/design/ShellMotion.kt")

        assertFalse(
            "液态玻璃面（无限循环横扫光带）已整件删除，不得回流",
            glass.codeOnly().contains("shellLiquidGlassSurface"),
        )
        assertFalse(
            "液态横扫进度动画不得回流",
            glass.codeOnly().contains("rememberLiquidSweep") ||
                glass.codeOnly().contains("drawLiquidSweep"),
        )
        assertFalse(
            "液态横扫的动效令牌不得回流",
            motion.codeOnly().contains("LiquidSweep") ||
                motion.codeOnly().contains("LIQUID_SWEEP_MILLIS"),
        )
        assertFalse(
            "玻璃卡不许再带液态高光开关",
            glass.codeOnly().contains("liquidSheen"),
        )
    }

    /**
     * 只留**代码行**：注释里提到某个已删符号是正常的（写「原先有 X，现已删除」属于留痕），
     * 拿注释当判据会让闸在正当留痕时误报红。光效写法必然落在代码里，去掉注释不影响拦截力。
     */
    private fun String.codeOnly(): String = lineSequence()
        .map { it.substringBefore("//") }
        .filter { it.isNotBlank() }
        .joinToString("\n")

    private fun sourceOf(relative: String): String {
        val candidates = listOf(
            File("src/main/kotlin/com/eratw/port/android/$relative"),
            File("../app/src/main/kotlin/com/eratw/port/android/$relative"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到 $relative（试了 ${candidates.joinToString { it.path }}）")
        return file.readText(Charsets.UTF_8).replace("\r\n", "\n")
    }
}
