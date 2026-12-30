package com.eratw.port.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.eratw.port.android.ui.design.DisclosureStates
import com.eratw.port.android.ui.design.ShellRadioRow
import com.eratw.port.android.ui.design.ShellRadioRowStyle
import com.eratw.port.android.ui.design.ShellRowHairline
import com.eratw.port.android.ui.design.ShellType
import com.kotera.port.render.font.BundledFontFamilies
import com.kotera.port.render.font.BundledFontFamily
import java.util.Locale

/**
 * 字号与正文字体：一张卡管两件都影响长文本阅读的选择，宽屏里与操作卡并排。
 *
 * 收**默认收起**：九个字体族加四档字号摊开后是十几行，而玩家大多数时候只想确认
 * 「我现在用的是哪一档、哪一族、缺字多不多」—— 这一句做成标题下的常驻摘要
 * （[SettingsStrings.fontSummary]，随选择即时更新），展开后才陈列完整候选。
 *
 * 分工：字号四档是同一维度的离散档位，收成既有 [SegmentedSwitcher]（一排就能看出
 * 共几档、当前第几档）；字体族是九个带长说明的候选，走设计系统共享的 [ShellRadioRow]
 * 单选行（48dp 热区、说明压在标签下不省略）。候选族只从 [BundledFontFamilies.SELECTABLE]
 * 读取，本页不复制名单、覆盖读数或回落规则。
 */
@Composable
internal fun FontCard(
    text: SettingsStrings,
    fontColumns: Int,
    onFontColumns: (Int) -> Unit,
    fontName: String,
    onFontName: (String) -> Unit,
) {
    val currentFamily = BundledFontFamilies.resolve(fontName)
    CollapsibleSettingsCard(
        title = text.fontTitle,
        hint = text.fontSummary(
            text.fontColumnLabel(fontColumns),
            currentFamily.displayName,
            coveragePercent(currentFamily),
        ),
        initiallyExpanded = false,
        states = DisclosureStates(
            expanded = text.disclosureExpanded,
            collapsed = text.disclosureCollapsed,
        ),
    ) {
        // 先看后选：样张置顶，点下方任一族即时换样张（同屏对照，不用选完再退出去验证）。
        FontPreviewPane(
            text = text,
            family = currentFamily,
            columns = fontColumns,
            modifier = Modifier.padding(bottom = 10.dp),
        )
        PrefCaption(text.fontSizeLabel)
        SegmentedSwitcher(
            options = UiPrefs.FONT_COLUMN_OPTIONS.map { it.columns },
            selected = fontColumns,
            labelOf = text::fontColumnLabel,
            onSelected = onFontColumns,
        )
        // 分段条已经承载档名，只常驻当前档那一段说明：四段长说明并排会把卡撑成半屏。
        PrefCaption(text.fontColumnHint(fontColumns))

        ShellRowHairline()
        PrefCaption(text.fontFamilyLabel)
        Column(modifier = Modifier.selectableGroup()) {
            BundledFontFamilies.SELECTABLE.forEach { family ->
                ShellRadioRow(
                    selected = currentFamily.id == family.id,
                    label = family.displayName,
                    style = ShellRadioRowStyle(
                        // 显示**字数覆盖**（按语料实际出现次数加权）而不是码点种类覆盖：
                        // 后者会骗人（Ark 与 Fusion 种类只差 10 个，缺字数却差 5.8 倍）。
                        supportingText = text.fontNote(family.id, family.note) + " · " +
                            text.coverage(coveragePercent(family)),
                        accent = LocalZoneAccent.current,
                    ),
                    onClick = { onFontName(family.family) },
                )
            }
        }
        Text(
            text = text.fontRestartHint,
            color = UiColors.TextMuted,
            style = ShellType.Caption,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** 覆盖率只格式化一次：折起后的摘要和展开后的每族说明用同一读数，避免两处口径漂移。 */
private fun coveragePercent(family: BundledFontFamily): String =
    String.format(Locale.ROOT, "%.2f", family.occurrenceCoverage * PERCENT_SCALE)

private const val PERCENT_SCALE = 100f
