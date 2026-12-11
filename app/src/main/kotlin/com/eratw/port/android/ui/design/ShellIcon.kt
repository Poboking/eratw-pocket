package com.eratw.port.android.ui.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.eratw.port.android.ui.EratwInk
import kotlin.math.cos
import kotlin.math.sin

/**
 * 壳层**图标体系**（2026-12-04 工坊美化波次立）：描式（stroke-based）矢量字形，Canvas 直接
 * 画在 24 单位网格上，零位图 / 零字体资产。
 *
 * ## 为什么是 Canvas 描式而不是 drawable 资源
 * 本仓 `res/drawable` 只有一张头像，没有任何图标资产；引一套 Material Symbols 字体要么加
 * APK 体积、要么让文字渲染链路多一种「不是字的字」。描式字形全部由线段与圆弧构成，统一
 * 笔画宽（[ShellIconDefaults]）、圆头圆角，缩到 14dp 也不糊——这正是二游 UI 图标那一族的
 * 画法（细线 + 留白 + 单色），而且每个字形都是纯函数，JVM 侧可单测。
 *
 * ## 口径
 * 1. **一个字形只表达一个动作**：新增字形必须对应一个玩家已在别处见过的动词，不加装饰性
 *    字形（星星只在「收藏」用，闪光只在「新包」用）。
 * 2. **单色**：tint 由调用方给语义色（`EratwInk.textDim()` / `zoneMod()`），字形自身不上色。
 * 3. **热区与字形分离**：裸 [ShellIcon] 只画字形；可点的用 [ShellIconButton]，热区撑到
 *    [ShellSpace.TouchMin]，按压叠色与行内控件同源（[ShellPress]）。
 * 4. **坐标全部具名**：24 网格上的控制点都是文件级常量，绘制式里不留裸数字——改形状改常量。
 */
enum class ShellGlyph {
    /** 放大镜：搜索。 */
    SEARCH,

    /** 叉：清空 / 关闭。 */
    CLOSE,

    /** 下箭头 + 托盘：下载 / 更新。 */
    DOWNLOAD,

    /** 五角星（描边）：收藏。 */
    STAR,

    /** 五角星（实心）：已收藏。描边 / 实心是状态本身，不把状态只交给颜色。 */
    STAR_FILLED,

    /** 开口圆 + 箭头：重新拉取。 */
    REFRESH,

    /** 桶身 + 提手：删除 / 卸载。 */
    TRASH,

    /** 四芒星：「新」的徽记（新包角标一类，只点一处）。 */
    SPARKLE,

    /** 对勾：单选菜单里的当前项。 */
    CHECK,
}

/** 图标体系的默认值：改这里 = 全壳层图标一起变，调用点不许各挑各的。 */
object ShellIconDefaults {
    /** 标准字形尺寸（行内动作一档；页头一类可显式放大到 20dp）。 */
    val Size: Dp = 18.dp

    /** 统一笔画宽：1.7dp 在 18dp 字面上约 9.4% 占比，细而不虚。 */
    val StrokeWidth: Dp = 1.7.dp

    /** 禁用态：只降透明度，不换色（换灰会让字形「消失」而不是「不可用」）。 */
    const val DISABLED_ALPHA = 0.38f
}

/**
 * 一枚描式字形。`size` 是画布边长（正方形），笔画宽按 24 单位网格等比缩放，
 * 所以放大缩小线条粗细跟着走，不会缩成糊点或放大成色块。
 */
@Composable
fun ShellIcon(
    glyph: ShellGlyph,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = ShellIconDefaults.Size,
    strokeWidth: Dp = ShellIconDefaults.StrokeWidth,
) {
    Canvas(modifier = modifier.size(size)) {
        drawGlyph(glyph, tint, strokeWidth.toPx())
    }
}

/**
 * 图标按钮：字形 + 48dp 热区 + 按压叠色 + 读屏语义名。`label` 必给（无文字按钮的语义全靠它）。
 * 字形色由调用方给：需要禁用观感就传 `tint.copy(alpha = ShellIconDefaults.DISABLED_ALPHA)`。
 */
@Composable
fun ShellIconButton(
    glyph: ShellGlyph,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** 字形色：默认与行内次级文字同档；需要强调状态时由调用方给语义色。 */
    tint: Color = EratwInk.textDim(),
) {
    val pressSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .size(ShellSpace.TouchMin)
            .clip(ShellShape.Inset)
            .semantics { contentDescription = label }
            .clickable(
                interactionSource = pressSource,
                indication = null,
                onClick = onClick,
            )
            .background(ShellPress.tint(pressSource, EratwInk.text())),
        contentAlignment = Alignment.Center,
    ) {
        ShellIcon(glyph = glyph, tint = tint)
    }
}

// ------------------------------------------------------------------
// 字形绘制（24 单位网格，圆头圆角；每个都是纯几何，无贴图）
// ------------------------------------------------------------------

/** 网格边长（单位数）：所有控制点按它归一，画布缩放时等比。 */
private const val GRID_UNITS = 24f

private fun DrawScope.drawGlyph(glyph: ShellGlyph, tint: Color, strokePx: Float) {
    val k = size.minDimension / GRID_UNITS
    val stroke = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (glyph) {
        ShellGlyph.SEARCH -> drawSearch(tint, stroke, strokePx, k)
        ShellGlyph.CLOSE -> drawClose(tint, strokePx, k)
        ShellGlyph.DOWNLOAD -> drawDownload(tint, stroke, strokePx, k)
        ShellGlyph.STAR -> drawPath(
            starPath(k),
            tint,
            style = stroke,
        )
        ShellGlyph.STAR_FILLED -> drawPath(starPath(k), tint)
        ShellGlyph.REFRESH -> drawRefresh(tint, stroke, k)
        ShellGlyph.TRASH -> drawTrash(tint, stroke, strokePx, k)
        ShellGlyph.SPARKLE -> drawSparkle(tint, stroke, k)
        ShellGlyph.CHECK -> drawPath(
            // 对勾：短臂下探到折点、长臂上扬，与描边字形同一副圆头笔画。
            Path().apply {
                moveTo(CHECK_X1 * k, CHECK_Y1 * k)
                lineTo(CHECK_XM * k, CHECK_YM * k)
                lineTo(CHECK_X2 * k, CHECK_Y2 * k)
            },
            tint,
            style = stroke,
        )
    }
}

private fun DrawScope.drawSearch(tint: Color, stroke: Stroke, strokePx: Float, k: Float) {
    drawCircle(tint, radius = SEARCH_LENS_R * k, center = Offset(SEARCH_LENS_X * k, SEARCH_LENS_Y * k), style = stroke)
    drawLine(
        tint,
        Offset(SEARCH_HANDLE_X1 * k, SEARCH_HANDLE_Y1 * k),
        Offset(SEARCH_HANDLE_X2 * k, SEARCH_HANDLE_Y2 * k),
        strokeWidth = strokePx,
        cap = StrokeCap.Round,
    )
}

private fun DrawScope.drawClose(tint: Color, strokePx: Float, k: Float) {
    drawLine(
        tint,
        Offset(CLOSE_ARM_X1 * k, CLOSE_ARM_Y1 * k),
        Offset(CLOSE_ARM_X2 * k, CLOSE_ARM_Y2 * k),
        strokeWidth = strokePx,
        cap = StrokeCap.Round,
    )
    drawLine(
        tint,
        Offset(CLOSE_ARM_X2 * k, CLOSE_ARM_Y1 * k),
        Offset(CLOSE_ARM_X1 * k, CLOSE_ARM_Y2 * k),
        strokeWidth = strokePx,
        cap = StrokeCap.Round,
    )
}

private fun DrawScope.drawDownload(tint: Color, stroke: Stroke, strokePx: Float, k: Float) {
    drawLine(
        tint,
        Offset(DL_SHAFT_X * k, DL_SHAFT_Y1 * k),
        Offset(DL_SHAFT_X * k, DL_SHAFT_Y2 * k),
        strokeWidth = strokePx,
        cap = StrokeCap.Round,
    )
    val head = Path().apply {
        moveTo(DL_HEAD_X1 * k, DL_HEAD_Y1 * k)
        lineTo(DL_HEAD_XM * k, DL_HEAD_YM * k)
        lineTo(DL_HEAD_X2 * k, DL_HEAD_Y1 * k)
    }
    drawPath(head, tint, style = stroke)
    val tray = Path().apply {
        moveTo(DL_TRAY_X1 * k, DL_TRAY_Y1 * k)
        lineTo(DL_TRAY_X1 * k, DL_TRAY_Y2 * k)
        lineTo(DL_TRAY_X2 * k, DL_TRAY_Y2 * k)
        lineTo(DL_TRAY_X2 * k, DL_TRAY_Y1 * k)
    }
    drawPath(tray, tint, style = stroke)
}

private fun DrawScope.drawRefresh(tint: Color, stroke: Stroke, k: Float) {
    drawArc(
        color = tint,
        startAngle = REFRESH_START_DEG,
        sweepAngle = REFRESH_SWEEP_DEG,
        useCenter = false,
        topLeft = Offset(REFRESH_BOX_X * k, REFRESH_BOX_Y * k),
        size = Size(REFRESH_BOX_W * k, REFRESH_BOX_H * k),
        style = stroke,
    )
    val head = Path().apply {
        moveTo(REFRESH_HEAD_X1 * k, REFRESH_HEAD_Y1 * k)
        lineTo(REFRESH_HEAD_X2 * k, REFRESH_HEAD_Y2 * k)
        lineTo(REFRESH_HEAD_X3 * k, REFRESH_HEAD_Y3 * k)
    }
    drawPath(head, tint, style = stroke)
}

private fun DrawScope.drawTrash(tint: Color, stroke: Stroke, strokePx: Float, k: Float) {
    drawLine(
        tint,
        Offset(TRASH_LID_X1 * k, TRASH_LID_Y * k),
        Offset(TRASH_LID_X2 * k, TRASH_LID_Y * k),
        strokeWidth = strokePx,
        cap = StrokeCap.Round,
    )
    val handle = Path().apply {
        moveTo(TRASH_HANDLE_X1 * k, TRASH_HANDLE_Y1 * k)
        lineTo(TRASH_HANDLE_X1 * k, TRASH_HANDLE_Y2 * k)
        lineTo(TRASH_HANDLE_X2 * k, TRASH_HANDLE_Y2 * k)
        lineTo(TRASH_HANDLE_X2 * k, TRASH_HANDLE_Y1 * k)
    }
    drawPath(handle, tint, style = stroke)
    val body = Path().apply {
        moveTo(TRASH_BODY_X1 * k, TRASH_BODY_Y1 * k)
        lineTo(TRASH_BODY_X2 * k, TRASH_BODY_Y2 * k)
        lineTo(TRASH_BODY_X3 * k, TRASH_BODY_Y2 * k)
        lineTo(TRASH_BODY_X4 * k, TRASH_BODY_Y1 * k)
    }
    drawPath(body, tint, style = stroke)
}

private fun DrawScope.drawSparkle(tint: Color, stroke: Stroke, k: Float) {
    // 四芒星：四个尖（上右下左）之间各一段内凹贝塞尔，控制点向中心 (12,12) 收。
    val path = Path().apply {
        moveTo(SPARK_TOP_X * k, SPARK_TOP_Y * k)
        quadraticBezierTo(SPARK_CTRL_A * k, SPARK_CTRL_B * k, SPARK_SIDE_X * k, SPARK_MID_Y * k)
        quadraticBezierTo(SPARK_CTRL_A * k, SPARK_CTRL_A * k, SPARK_MID_X * k, SPARK_BOT_Y * k)
        quadraticBezierTo(SPARK_CTRL_B * k, SPARK_CTRL_A * k, SPARK_LEFT_X * k, SPARK_MID_Y * k)
        quadraticBezierTo(SPARK_CTRL_B * k, SPARK_CTRL_B * k, SPARK_TOP_X * k, SPARK_TOP_Y * k)
        close()
    }
    drawPath(path, tint, style = stroke)
}

/** 正五角星路径（24 网格单位 × k 缩放，顶角朝上；几何全取文件级常量）。 */
private fun starPath(k: Float): Path {
    val path = Path()
    val step = Math.PI / STAR_POINTS
    for (i in 0 until STAR_POINTS * 2) {
        val radius = if (i % 2 == 0) STAR_OUTER else STAR_INNER
        val angle = -Math.PI / STAR_HALF_TURN + i * step
        val x = (STAR_CX + radius * cos(angle).toFloat()) * k
        val y = (STAR_CY + radius * sin(angle).toFloat()) * k
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    return path
}

// ---- 字形控制点（24 单位网格，全部具名） ----

private const val SEARCH_LENS_X = 10.4f
private const val SEARCH_LENS_Y = 10.4f
private const val SEARCH_LENS_R = 4.6f
private const val SEARCH_HANDLE_X1 = 13.8f
private const val SEARCH_HANDLE_Y1 = 13.8f
private const val SEARCH_HANDLE_X2 = 19.2f
private const val SEARCH_HANDLE_Y2 = 19.2f

private const val CLOSE_ARM_X1 = 6.2f
private const val CLOSE_ARM_Y1 = 6.2f
private const val CLOSE_ARM_X2 = 17.8f
private const val CLOSE_ARM_Y2 = 17.8f

private const val DL_SHAFT_X = 12f
private const val DL_SHAFT_Y1 = 4f
private const val DL_SHAFT_Y2 = 14.6f
private const val DL_HEAD_X1 = 8.4f
private const val DL_HEAD_Y1 = 10.8f
private const val DL_HEAD_XM = 12f
private const val DL_HEAD_YM = 14.6f
private const val DL_HEAD_X2 = 15.6f
private const val DL_TRAY_X1 = 4.6f
private const val DL_TRAY_X2 = 19.4f
private const val DL_TRAY_Y1 = 16.4f
private const val DL_TRAY_Y2 = 19.4f

private const val STAR_POINTS = 5
private const val STAR_OUTER = 8.4f
private const val STAR_INNER = 3.7f
private const val STAR_CX = 12f
private const val STAR_CY = 12.2f
private const val STAR_HALF_TURN = 2f

private const val REFRESH_START_DEG = -50f
private const val REFRESH_SWEEP_DEG = 280f
private const val REFRESH_BOX_X = 5f
private const val REFRESH_BOX_Y = 5f
private const val REFRESH_BOX_W = 14f
private const val REFRESH_BOX_H = 14f
private const val REFRESH_HEAD_X1 = 15.2f
private const val REFRESH_HEAD_Y1 = 3.6f
private const val REFRESH_HEAD_X2 = 18.6f
private const val REFRESH_HEAD_Y2 = 6.4f
private const val REFRESH_HEAD_X3 = 15f
private const val REFRESH_HEAD_Y3 = 8.6f

private const val TRASH_LID_X1 = 5f
private const val TRASH_LID_X2 = 19f
private const val TRASH_LID_Y = 7.2f
private const val TRASH_HANDLE_X1 = 9.4f
private const val TRASH_HANDLE_X2 = 14.6f
private const val TRASH_HANDLE_Y1 = 7.2f
private const val TRASH_HANDLE_Y2 = 4.6f
private const val TRASH_BODY_X1 = 6.8f
private const val TRASH_BODY_X2 = 8f
private const val TRASH_BODY_X3 = 16f
private const val TRASH_BODY_X4 = 17.2f
private const val TRASH_BODY_Y1 = 7.2f
private const val TRASH_BODY_Y2 = 19.6f

private const val SPARK_TOP_X = 12f
private const val SPARK_TOP_Y = 3.4f
private const val SPARK_MID_X = 12f
private const val SPARK_MID_Y = 12f
private const val SPARK_SIDE_X = 20.6f
private const val SPARK_LEFT_X = 3.4f
private const val SPARK_BOT_Y = 20.6f
private const val SPARK_CTRL_A = 13.1f
private const val SPARK_CTRL_B = 10.9f

private const val CHECK_X1 = 5.6f
private const val CHECK_Y1 = 12.6f
private const val CHECK_XM = 10f
private const val CHECK_YM = 17f
private const val CHECK_X2 = 18.4f
private const val CHECK_Y2 = 7.4f
