package com.eratw.port.android.ui.design

import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

private const val WCAG_SRGB_LINEAR_THRESHOLD = 0.04045
private const val WCAG_SRGB_LINEAR_DIVISOR = 12.92
private const val WCAG_SRGB_OFFSET = 0.055
private const val WCAG_SRGB_SCALE = 1.055
private const val WCAG_SRGB_GAMMA = 2.4
private const val WCAG_RED_WEIGHT = 0.2126
private const val WCAG_GREEN_WEIGHT = 0.7152
private const val WCAG_BLUE_WEIGHT = 0.0722
private const val WCAG_CONTRAST_OFFSET = 0.05

/** TOUHOU 色对允许的用途（design/ui-touhou.md §4.9）。 */
enum class TouhouColorUsage {

    /** 正文 / 小字：WCAG AA 4.5:1。 */
    SMALL_TEXT,

    /** 大字（≥18.66sp 粗或 ≥24sp）或非文本图形：WCAG AA 3:1。 */
    LARGE_TEXT_OR_GRAPHIC,
}

/** 一条通过对比度门槛的（前景, 背景）配对；门槛由 [usage] 决定。 */
data class TouhouContrastPair(
    val foreground: Color,
    val background: Color,
    val usage: TouhouColorUsage,
) {
    val minimumRatio: Double
        get() = when (usage) {
            TouhouColorUsage.SMALL_TEXT -> TouhouContrast.AA_SMALL_TEXT
            TouhouColorUsage.LARGE_TEXT_OR_GRAPHIC -> TouhouContrast.AA_LARGE_TEXT_OR_GRAPHIC
        }
}

/**
 * TOUHOU 对比度配对白名单与 WCAG 2.1 相对亮度计算（doc §4.9 + §9.1）。
 *
 * 规则（设计文档）：
 * - paper / ink2 在 field、panel、panel2 上均按正文（≥4.5）；
 * - ink3 只在 field、panel 当正文，在 panel2 只走大字/图形（实测 4.217）；
 * - vermilion 永不用于小字；vermilionHi 只在 field、panel 当正文（≥4.5），
 *   panel2 只走大字/图形（实测 4.191）；vermilion 对 field/panel 达 3:1，
 *   对 panel2 只有 2.964（不足 3:1），白名单里根本不放这条；
 * - ink4 仅装饰，禁止进入文本 token，也不在配对白名单里；
 * - panel2 的小字正文只放 paper / ink2（§4.9 末行规则）；vital/amber/spirit/
 *   blush/sage 对 panel2 实测虽 ≥4.5、表格写「正文」，本表按末行取严；
 * - rust 只有 field 达 4.5（实测 4.507，贴线），panel/panel2 只走大字/图形。
 *
 * TODO(verify) §4.9 表格给 vital/amber/spirit/blush/sage 的 panel2 行标「正文」，
 * 末行却写「panel2 上的正文只用 paper/ink2」；本实现取严并把严格口径钉在单测里。
 * 待设计/主人拍板是否放宽语义色在 panel2 的小字使用；拍板前不要把语义色当
 * panel2 正文。
 */
object TouhouContrast {

    /** WCAG 2.1 AA 正文/小字门槛。 */
    const val AA_SMALL_TEXT: Double = 4.5

    /** WCAG 2.1 AA 大字/非文本图形门槛。 */
    const val AA_LARGE_TEXT_OR_GRAPHIC: Double = 3.0

    /**
     * 仅装饰、禁止当文本的参考色（doc §4.9 的 ink4；§9.1 要求它不出现在文本 token）。
     */
    val decorationOnly: Set<Color> = setOf(TouhouPalette.ink4)

    /**
     * WCAG 2.1 相对亮度（sRGB 通道线性化后加权）。
     *
     * 只看 [Color.red] / [Color.green] / [Color.blue] 的 sRGB 分量；半透明前景/背景
     * 需由调用方先合成到不透明底色再传进来（本表只收不透明参考色）。
     */
    fun relativeLuminance(color: Color): Double {
        fun linear(channel: Float): Double {
            val c = channel.toDouble()
            return if (c <= WCAG_SRGB_LINEAR_THRESHOLD) {
                c / WCAG_SRGB_LINEAR_DIVISOR
            } else {
                ((c + WCAG_SRGB_OFFSET) / WCAG_SRGB_SCALE).pow(WCAG_SRGB_GAMMA)
            }
        }
        return WCAG_RED_WEIGHT * linear(color.red) +
            WCAG_GREEN_WEIGHT * linear(color.green) +
            WCAG_BLUE_WEIGHT * linear(color.blue)
    }

    /**
     * 两色对比度（1.0..21.0）。
     *
     * 前景/背景需是不透明色；半透明叠色先按实际合成结果转成不透明色再比较。
     */
    fun ratio(foreground: Color, background: Color): Double {
        val a = relativeLuminance(foreground)
        val b = relativeLuminance(background)
        return (max(a, b) + WCAG_CONTRAST_OFFSET) / (min(a, b) + WCAG_CONTRAST_OFFSET)
    }

    /**
     * 通过的配对白名单；消费方按用途选用，不要自行拿未列出的组合写小字。
     *
     * 白名单覆盖 §4.9 的全部参考前景色（除仅装饰的 ink4）与三级背景：
     * 小字组合只在实测 ≥4.5 且满足规则时出现；大字/图形组合只在实测 ≥3.0 时出现；
     * vermilion 永不进入小字组合，对 panel2（2.964）连大字/图形也不出现。
     */
    val approvedPairs: List<TouhouContrastPair> = buildList {
        fun small(fg: Color, bg: Color) {
            add(TouhouContrastPair(fg, bg, TouhouColorUsage.SMALL_TEXT))
        }
        fun large(fg: Color, bg: Color) {
            add(TouhouContrastPair(fg, bg, TouhouColorUsage.LARGE_TEXT_OR_GRAPHIC))
        }

        // paper / ink2 在 field、panel、panel2 上均作正文（§9.1）。
        listOf(TouhouPalette.field, TouhouPalette.panel, TouhouPalette.panel2).forEach { bg ->
            small(TouhouPalette.paper, bg)
            small(TouhouPalette.ink2, bg)
        }
        // ink3：field/panel 正文；panel2 只大字/图形（实测 4.217）。
        small(TouhouPalette.ink3, TouhouPalette.field)
        small(TouhouPalette.ink3, TouhouPalette.panel)
        // vermilionHi：field/panel 正文强调；panel2 只大字/图形（实测 4.191）。
        small(TouhouPalette.vermilionHi, TouhouPalette.field)
        small(TouhouPalette.vermilionHi, TouhouPalette.panel)
        // 语义色在 field/panel 作正文；panel2 按 §4.9 末行只放 paper/ink2 做小字（见类注释 TODO）。
        listOf(TouhouPalette.field, TouhouPalette.panel).forEach { bg ->
            small(TouhouPalette.vital, bg)
            small(TouhouPalette.amber, bg)
            small(TouhouPalette.spirit, bg)
        }
        // rust 对 field 贴线过 4.5（实测 4.507），只批 field 正文；其余面只走大字/图形。
        small(TouhouPalette.rust, TouhouPalette.field)
        // 参考色 arcana / blush / sage 的正文组合只批实测 ≥4.5 的 field/panel。
        listOf(TouhouPalette.arcana, TouhouPalette.blush, TouhouPalette.sage).forEach { fg ->
            small(fg, TouhouPalette.field)
            small(fg, TouhouPalette.panel)
        }

        // 大字 / 非文本图形（≥3:1）。vermilion 永不进小字；它对 panel2 只有 2.964，不批任何用途。
        large(TouhouPalette.ink3, TouhouPalette.panel2)
        large(TouhouPalette.vermilion, TouhouPalette.field)
        large(TouhouPalette.vermilion, TouhouPalette.panel)
        large(TouhouPalette.vermilionHi, TouhouPalette.panel2)
        large(TouhouPalette.rust, TouhouPalette.panel)
        large(TouhouPalette.rust, TouhouPalette.panel2)
        large(TouhouPalette.arcana, TouhouPalette.panel2)
        large(TouhouPalette.blush, TouhouPalette.panel2)
        large(TouhouPalette.sage, TouhouPalette.panel2)
        large(TouhouPalette.vital, TouhouPalette.panel2)
        large(TouhouPalette.amber, TouhouPalette.panel2)
        large(TouhouPalette.spirit, TouhouPalette.panel2)
    }
}
