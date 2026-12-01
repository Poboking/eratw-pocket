package com.eratw.port.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.eratw.port.android.ui.design.ShellRowHairline

/**
 * 设置页「声明式渲染接管」卡（§7-5 单包管理）：已接管包清单 + 单包开关 + 冲突/熔断徽章。
 *
 * ## 为什么独立成文件
 * 设置页主线已经 7k 行，任何新增区段都只会让它更难读。本卡把自己需要的全部判断收在
 * [RenderOpenManage]（纯逻辑、可单测），把渲染收在这个文件；SettingsActivity 只多一处 item 挂载
 * 与一份状态 remember —— 壳层只装配，语义不落在宿主类（铁律 11）。
 *
 * ## 显示/隐藏（与读数口三态对齐）
 * - [rows] 为 null ⇒ **整块不渲染**（没装口子 / 没开混合界面），与从前逐像素一致；
 * - 空列表 ⇒ 保留卡片 + 一行空态，让玩家知道功能活着只是没东西；
 * - 非空 ⇒ 每包一行 [SwitchRow]：包名 + 冲突/熔断徽章 + 开关。
 *
 * ## 为什么没有筛选 chips
 * 契约只给 5 条三语文案（本卡只用其中 4 条 + 2 条参数化徽章），筛选标签不在其中。界面不擅自造
 * 未入表的中文字面量（AGENTS §6），所以筛选逻辑先落 [RenderOpenManage.filter] 待命，
 * 文案列进契约后再挂 chips —— 逻辑已可单测，不必为 UI 排队。
 *
 * @param text 三语文案表（语言只经壳层单路取）
 * @param rows 读数口快照；null = 整块隐藏
 * @param disabledPackages 关闭名册（权威，见 [UiPrefs.readRenderOpenDisabledPackages]）
 * @param onToggle 拨某一包的开关（写名册由调用方做，卡片不碰持久化）
 */
@Composable
internal fun RenderOpenManageCard(
    text: SettingsStrings,
    rows: List<RenderOpenRow>?,
    disabledPackages: Set<String>,
    onToggle: (packageId: String, enabled: Boolean) -> Unit,
) {
    if (rows == null) return
    val visible = remember(rows, disabledPackages) { RenderOpenManage.visible(rows, disabledPackages) }
    val summary = remember(rows, disabledPackages) { RenderOpenManage.summarize(rows, disabledPackages) }
    SettingsCard {
        CardHeading(
            title = text.renderOpenTitle,
            badge = if (summary.total > 0) "${summary.enabled}/${summary.total}" else null,
        )
        PrefCaption(text.renderOpenHint)
        if (visible.isEmpty()) {
            EmptyHint(text.renderOpenEmpty)
            return@SettingsCard
        }
        visible.forEachIndexed { index, row ->
            // 首条紧贴说明句，不插线；之后每条一行发丝线，读起来是「一列读数」而不是一段散字。
            if (index > 0) ShellRowHairline()
            SwitchRow(
                title = row.packageId,
                hint = null,
                checked = row.enabled,
                onCheckedChange = { enabled -> onToggle(row.packageId, enabled) },
                tag = renderOpenBadges(row, text),
            )
        }
    }
}

/**
 * 单行的徽章文字：冲突与熔断各一枚，都没有则 null（不挂空壳徽章占位）。
 *
 * 两条都命中时用中点连接成**一枚** tag：SwitchRow 的 tag 位只有一个，塞两枚会把开关挤到下一行。
 */
private fun renderOpenBadges(row: RenderOpenRow, text: SettingsStrings): String? {
    val parts = ArrayList<String>(2)
    if (row.hasConflict) parts += text.renderOpenConflictBadge(row.conflictCount)
    if (row.hasTombstone) parts += text.renderOpenTombstoneBadge(row.tombstonedCount)
    return if (parts.isEmpty()) null else parts.joinToString(" · ")
}
