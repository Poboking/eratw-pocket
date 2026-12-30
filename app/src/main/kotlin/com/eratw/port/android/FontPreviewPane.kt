package com.eratw.port.android

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.eratw.port.android.ui.EratwInk
import com.eratw.port.android.ui.design.ShellShape
import com.eratw.port.android.ui.design.ShellSpace
import com.eratw.port.android.ui.design.ShellTint
import com.eratw.port.android.ui.design.ShellType
import com.kotera.port.render.canvas.BundledTypefaces
import com.kotera.port.render.font.BundledFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

/**
 * 字体卡里的**实物预览**：用玩家当前选中的族，在游戏正文那一套格子上画几行样张。
 *
 * 要回答的是「这族到底长什么样、排版会不会挤」，所以样张不是随手一段话，而是三件事：
 * ① 一句该语言的真句（假名/汉字/拉丁混排）；② 一行数字与单位（战报与状态栏最常出现的形状）；
 * ③ 一行符号与框线（缺字最先在这里露馅）。格宽按**当前字号档**派生（「标准」档 =
 * 16 个全角格），换档样张即时变大变小；格线常驻，一眼能看出字是贴着格子还是把格子挤破。
 *
 * 末两行是**1:2 对齐的自证**：8 个全角字与 16 个半角字，严格 1:2 的族两者右端**
 * 落在同一条导引线**上；比例字体（如 Saitamaar）会明显收短 —— 这正是它「字符画能用、
 * 正文会错位」的直观解释。
 *
 * 刻意不做的事：不在每一行选择项里各画一版样张。九个 CJK 子集同时解码是几十 MB 的
 * 原生内存（本项目有内存闸），而「选谁看谁」一次只需要一族 —— 点选即换样张，
 * 比九行缩略图更省且更清楚。
 *
 * 族缺失/坏包时 `Typeface` 为 null，样张退系统等宽体并照常出图（与正文回落同口径），
 * 不把整页设置打挂。
 */
@Composable
internal fun FontPreviewPane(
    text: SettingsStrings,
    family: BundledFontFamily,
    columns: Int,
    modifier: Modifier = Modifier,
) {
    val assets = LocalContext.current.assets
    // 解码要几十到几百毫秒（CJK 子集 MB 级），放 IO 线程；换族时旧样张先留着、到位再换。
    val typeface by produceState<Typeface?>(initialValue = null, family.asset) {
        value = withContext(Dispatchers.IO) { BundledTypefaces.of(assets, family) }
    }
    val accent = LocalZoneAccent.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ShellShape.Inset)
            .background(ShellTint.wash(accent))
            .border(ShellSpace.Hairline, ShellTint.hairline(accent), ShellShape.Inset)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = text.fontPreviewLabel, color = EratwInk.textDim(), style = ShellType.Label)
            Spacer(Modifier.weight(1f))
            Text(
                text = text.fontPreviewGridNote(columns),
                color = EratwInk.textMuted(),
                style = ShellType.Label,
            )
        }
        Spacer(Modifier.height(6.dp))
        FontSampleCanvas(
            typeface = typeface,
            samples = listOf(
                text.fontPreviewSampleSentence,
                text.fontPreviewSampleDigits,
                text.fontPreviewSampleSymbols,
            ),
            cells = previewFullCells(columns),
            color = EratwInk.text(),
            accent = accent,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = text.fontPreviewAlignNote,
            color = EratwInk.textMuted(),
            style = ShellType.Caption,
        )
    }
}

/** 「标准」档（136 半角列）对应的预览全角格数：这是样张的基准密度，也是可辨性的下限参照。 */
private const val SAMPLE_FULL_CELLS = 16f

/** 字号档基准列数（`UiPrefs.FONT_COLUMN_OPTIONS` 的「标准」档）。 */
private const val BASELINE_HALF_COLUMNS = 136

/** 预览格数下限：再少样张句（10 个全角）就画不下了；「特大」档停在这里。 */
private const val MIN_PREVIEW_CELLS = 10.5f

/** ASCII 上界：此码位以下按半角（0.5 格）计。 */
private const val ASCII_UPPER_BOUND = 0x80
private const val FULL_CELL = 1f
private const val HALF_CELL = 0.5f

/** 样张横向可容纳的**全角格数**：随字号档反向缩放（平方根压缩，档越大格越少、字越大）。 */
private fun previewFullCells(columns: Int): Float =
    (SAMPLE_FULL_CELLS * sqrt(columns.toFloat() / BASELINE_HALF_COLUMNS))
        .coerceAtLeast(MIN_PREVIEW_CELLS)

/** 字符占几格：ASCII（含空格与半角字母数字）占半格，其余（CJK、全角标点、半角转全角区）占整格。 */
private fun glyphCells(c: Char): Float = if (c.code < ASCII_UPPER_BOUND) HALF_CELL else FULL_CELL

/** 按格数截断样张行：装不下的尾部字符不画（避免越出画布右缘）。 */
private fun fitToCells(line: String, cells: Float): String {
    var width = 0f
    for (i in line.indices) {
        width += glyphCells(line[i])
        if (width > cells) return line.substring(0, i)
    }
    return line
}

/** 对齐自证行的全角字数（半角行取两倍）。 */
private const val ALIGN_FULL_CELLS = 8

/** 行盒高度系数（相对全角格宽）：1.32 ≈ 正文行距，够密又能分清上下行。 */
private const val SAMPLE_LINE_RATIO = 1.32f

/** 字身占格宽的比例：留 6% 让字不贴格线，同时仍是「一个字一格」。 */
private const val TEXT_SIZE_RATIO = 0.94f

/** 格线透明度：够hint出格子密度，又不和字抢注意力。 */
private const val GRID_ALPHA = 0.12f

/** 1:2 导引线的透明度（要能被看见，仍属辅助线）。 */
private const val GUIDE_ALPHA = 0.55f

private const val HAIRLINE_STROKE = 1f
private const val GUIDE_STROKE = 1.5f
private const val GUIDE_PAD_TOP = 2f
private const val GUIDE_PAD_BOTTOM = 4f

/** 格线与样张共用的画布：几何全部由「全角格宽」派生，格数随字号档变，比例不变。 */
@Composable
private fun FontSampleCanvas(
    typeface: Typeface?,
    samples: List<String>,
    cells: Float,
    color: Color,
    accent: Color,
) {
    val lineCount = samples.size + 2 // 三行样张 + 全角/半角两行自证
    // 高度不写死 dp：格宽由画布宽度派生（cell = width / cells），行高是 cell 的倍数，
    // 所以宽高比只随格数（即字号档）变 —— 换档后样张即时变大变小、不叠行也不留空。
    val aspect = cells / (lineCount * SAMPLE_LINE_RATIO)
    Canvas(modifier = Modifier.fillMaxWidth().aspectRatio(aspect)) {
        val cell = size.width / cells
        val lineHeight = cell * SAMPLE_LINE_RATIO
        val paint = Paint().apply {
            isAntiAlias = true
            textSize = cell * TEXT_SIZE_RATIO
            this.typeface = typeface ?: Typeface.MONOSPACE
            this.color = color.toArgb()
        }
        val metrics = paint.fontMetrics
        val baselineInset = (lineHeight - (metrics.descent - metrics.ascent)) / 2f - metrics.ascent

        // 常驻格线：每格一条极淡竖线，整屏就是正文的格子密度。
        val gridColor = accent.copy(alpha = GRID_ALPHA)
        var i = 0
        while (i <= cells && i * cell <= size.width + HALF_CELL) {
            val x = i * cell
            drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = HAIRLINE_STROKE)
            i++
        }

        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            samples.forEachIndexed { index, line ->
                native.drawText(fitToCells(line, cells), 0f, index * lineHeight + baselineInset, paint)
            }
            // 1:2 自证：8 全角 vs 16 半角。两行右端同时落在导引线上才算严格 1:2。
            val alignTop = samples.size * lineHeight
            native.drawText(FULL_WIDTH_PROBE, 0f, alignTop + baselineInset, paint)
            native.drawText(HALF_WIDTH_PROBE, 0f, alignTop + lineHeight + baselineInset, paint)
        }

        // 导引线画在 8 个全角格处：严格 1:2 的族，两行末端都压在这里。
        val guideX = ALIGN_FULL_CELLS * cell
        val guideTop = samples.size * lineHeight
        drawLine(
            accent.copy(alpha = GUIDE_ALPHA),
            Offset(guideX, guideTop - GUIDE_PAD_TOP),
            Offset(guideX, guideTop + 2 * lineHeight - GUIDE_PAD_BOTTOM),
            strokeWidth = GUIDE_STROKE,
        )
    }
}

/** 全角自证行：`Ａ`（U+FF21）在所有 CJK 族里都是整格宽。 */
private const val FULL_WIDTH_PROBE = "ＡＡＡＡＡＡＡＡ"

/** 半角自证行：16 个 ASCII `A`，严格 1:2 时应与上面 8 个全角等长。 */
private const val HALF_WIDTH_PROBE = "AAAAAAAAAAAAAAAA"
