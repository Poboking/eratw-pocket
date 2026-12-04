package com.eratw.port.android.market

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.eratw.port.android.ModImportCopy
import com.eratw.port.android.modImportFailureTitle
import com.eratw.port.android.ui.EratwButtonRow
import com.eratw.port.android.ui.EratwDialogCard
import com.eratw.port.android.ui.EratwFilledButton
import com.eratw.port.android.ui.EratwGhostButton
import com.eratw.port.android.ui.EratwInk
import com.eratw.port.android.ui.EratwText
import com.eratw.port.android.ui.EratwTextTone
import com.eratw.port.android.ui.design.ShellButton
import com.eratw.port.android.ui.design.ShellDisclosureHeader
import com.eratw.port.android.ui.design.ShellEdgeFades
import com.eratw.port.android.ui.design.ShellField
import com.eratw.port.android.ui.design.ShellFilterChip
import com.eratw.port.android.ui.design.ShellGlyph
import com.eratw.port.android.ui.design.ShellGroupHeader
import com.eratw.port.android.ui.design.ShellListBadge
import com.eratw.port.android.ui.design.ShellListRow
import com.eratw.port.android.ui.design.ShellMotion
import com.eratw.port.android.ui.design.ShellProgress
import com.eratw.port.android.ui.design.ShellShape
import com.eratw.port.android.ui.design.ShellSkeletonRow
import com.eratw.port.android.ui.design.ShellStatusDot
import com.eratw.port.android.ui.design.ShellSideFades
import com.eratw.port.android.ui.design.ShellSpace
import com.eratw.port.android.ui.design.ShellType
import com.eratw.port.android.ui.design.ShellVisibility

/**
 * 市场全屏覆盖层（CONTRACT-MKM-W1 §2 mkm-ui 判据 3）。外壳照 [com.eratw.port.android.ModImportChrome]
 * 的挂载形态（宿主 = SettingsActivity，系统栏可见 ⇒ `immersive = false`、点外不关）。
 *
 * **渲染零判定**：显式态、行动作、话术、进度全部来自 [MarketViewModel.MarketUiState]
 * （[MarketViewModel.reduce] 的产物）与 [MarketCopy]；本文件的 Compose 层只做
 * 「按这个 copy 出词、按这个状态摆位」。两段式刷新、单键互斥、失败主动重读的**驱动**在宿主
 * （market-panel.ts:207-223/:244-307 的壳层口径），状态转移全部走 [MarketViewModel.reduce]。
 */
internal data class MarketChromeActions(
    val onDismiss: () -> Unit,
    val onPull: () -> Unit,
    val onFilterKind: (String?) -> Unit,
    val onInstall: (MarketViewModel.MarketRow) -> Unit,
    /**
     * 资源包安装的取消键（只置宿主的取消标志，收口事件仍走安装线程那条唯一出口）。
     * 普通包的安装链 `MarketService.install` 没有取消探针，行卡据此不摆这颗钮。
     */
    val onCancelInstall: () -> Unit,
    /** 已装行的「装进游戏」（CONTRACT-MKM-W3-UI2：桥按钮动作链在宿主，装无确认门）。 */
    val onBridgeImport: (MarketViewModel.MarketInstalledRow) -> Unit,
    val onUninstallRequest: (MarketViewModel.MarketInstalledRow) -> Unit,
    val onUninstallConfirm: () -> Unit,
    val onUninstallCancel: () -> Unit,
    val onEndpointDraftChange: (String) -> Unit,
    val onEndpointSave: () -> Unit,
    val onEndpointReset: () -> Unit,
    /**
     * 已装区的「清理旧版本」手动入口（CONTRACT-MKM-W5-GC 余项 D3）。null = 宿主未接线——
     * 入口不出现（不演死按钮）。接线形态：后台线程调实现类方法 `MarketServiceImpl
     * .sweepSuperseded()`（与 install/uninstall 同一把 mutationLock 单飞），回执发
     * [MarketViewModel.MarketUiEvent.SweepFinished]，随后零网络重读发
     * [MarketViewModel.MarketUiEvent.InstalledRevalidated]（占用读数收敛到清扫后的盘面）。
     */
    val onSweep: (() -> Unit)? = null,
    /**
     * 收藏 toggle（CONTRACT-MKM-STATS-UI §1 D2）：宿主改本地收藏集 + 落盘真源，回执发
     * [MarketViewModel.MarketUiEvent.FavoriteToggled]。收藏是纯本地操作，不占 installingKey
     * 互斥（与装/卸/清扫那把 mutationLock 无交集）。
     */
    val onToggleFavorite: (MarketViewModel.MarketRow) -> Unit,
    /** 收藏过滤档 toggle（纯显示面，零 IO）。 */
    val onFavoritesOnly: (Boolean) -> Unit,
    /** 浏览档搜索词（纯显示面，零 IO；状态机里重建分组）。 */
    val onBrowseQueryChange: (String) -> Unit,
    /** 浏览档排序键（纯显示面，零 IO）。 */
    val onBrowseSort: (MarketViewModel.MarketBrowseSort) -> Unit,
    /** 「已下载」过滤档（纯显示面，零 IO）。 */
    val onDownloadedOnly: (Boolean) -> Unit,
    /**
     * 「全部更新」（C3）：批量更新所有 `UpdateCheckState.Updatable` 行。
     *
     * null = 宿主未接线 ⇒ 按钮不出现（与 [onSweep] 同一条纪律：不演死按钮）。接线形态：
     * 宿主按 [MarketUpdateBatch.targets] 顺序逐项调 `MarketService.install`，**单项失败不中
     * 断**，收口发 [MarketViewModel.MarketUiEvent.UpdateBatchFinished]。
     */
    val onUpdateAll: (() -> Unit)? = null,
)

/**
 * 覆盖层内的横向发丝线（抬头 / 分段条 / 底栏）：比卡片描边亮一档、比正文弱三档。
 * WORKSHOP-1 起 shell 在 `WorkshopPage`，本件保留给页面级分区使用。
 */
@Composable
internal fun MarketHairline() {
    HorizontalDivider(color = EratwInk.hairline(), thickness = ShellSpace.Hairline)
}

/** 过滤 chips（全部 + 四 kind + 已下载档 + 收藏档；gameId 只作徽章展示不过滤，契约 §0 裁定 7）。 */
@Composable
internal fun MarketFilterChips(
    state: MarketViewModel.MarketUiState,
    copy: MarketCopy,
    actions: MarketChromeActions,
) {
    // 原来 kind 档与收藏档各占一行：两排 44dp 的方片叠起来是一堵墙，把名单又压低一行。
    // 现在并成一条横向可滚的单排——档位是会随收藏集出现/消失的「一串」，不是两段版面；
    // 收藏档与 kind 档之间加一道竖发丝，交代「这两个维度可以叠加」而不是同一组里的邻居。
    // 窄屏上这排必溢出，右端挂一条侧边渐隐：档位被硬切半枚比「还有档位」更难看。
    val chipScroll = rememberScrollState()
    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(chipScroll),
            horizontalArrangement = Arrangement.spacedBy(MARKET_CHIP_GAP),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MarketRowParts.MarketChip(
                text = copy.filterAll,
                selected = state.filterKind == null,
                onClick = { actions.onFilterKind(null) },
            )
            for (kind in MarketContract.KINDS) {
                MarketRowParts.MarketChip(
                    text = MarketOptimistic.kindLabel(kind),
                    selected = state.filterKind == kind,
                    onClick = { actions.onFilterKind(kind) },
                )
            }
            // 独立过滤维度（WORKSHOP-1）：已下载 / 收藏。与 kind 档可叠加，中间一道竖发丝
            // 交代「换了一组维度」，不是同一组里的邻居。已下载档不随数据出现/消失：它永远
            // 有语义（空库时点了看到空态，正好回答「我一共下了几个」）。
            Box(
                modifier = Modifier
                    .padding(horizontal = 2.dp)
                    .width(1.dp)
                    .height(MARKET_CHIP_RULE_HEIGHT)
                    .background(EratwInk.border()),
            )
            MarketRowParts.MarketChip(
                text = copy.filterDownloaded,
                selected = state.downloadedOnly,
                onClick = { actions.onDownloadedOnly(!state.downloadedOnly) },
                glyph = ShellGlyph.DOWNLOAD,
            )
            // 收藏档：空收藏集整档不摆（空集下过滤恒空组，摆出来只会让玩家看到一屏空白）。
            if (state.favorites.isNotEmpty()) {
                MarketRowParts.MarketChip(
                    text = copy.filterFavorites,
                    selected = state.favoritesOnly,
                    onClick = { actions.onFavoritesOnly(!state.favoritesOnly) },
                    glyph = ShellGlyph.STAR,
                )
            }
        }
        ShellSideFades(
            start = chipScroll.canScrollBackward,
            end = chipScroll.canScrollForward,
            color = EratwInk.background(),
        )
    }
}

/**
 * 浏览档正文（WORKSHOP-1）：三态显式句 + 两类剔除告示 + **虚拟化分组列表**。
 *
 * 旧实现把索引 / 已装 / 端点塞进同一根 `verticalScroll`，每组 `for` 全量组合；索引一多，
 * 首帧就把所有行都建一遍。现在浏览档独占一根 `LazyColumn`（分组头 + 行），滚动位置与
 * 边缘渐隐都在这一层；已装与端点搬去「我的库」档，页面的信息架构不再是一条无限长带。
 */
@Composable
internal fun MarketBrowseBody(
    state: MarketViewModel.MarketUiState,
    copy: MarketCopy,
    actions: MarketChromeActions,
    modifier: Modifier = Modifier,
) {
    val snap = state.snapshot
    if (snap == null) {
        // 首读本机列表：一句实话 + 三行呼吸占位（与设置页首扫同一档）。
        Column(modifier = modifier.fillMaxWidth()) {
            EratwText(text = copy.indexLoading, tone = EratwTextTone.NOTE)
            Spacer(Modifier.height(ShellSpace.CardGap))
            ShellSkeletonRow(lines = MARKET_SKELETON_LINES)
        }
    } else {
        when (val idx = snap.index) {
            is MarketIndexState.Invalid -> MarketBrowseMessage(
                text = copy.fill(copy.statusInvalidFormat, idx.problem),
                amber = true,
            )
            MarketIndexState.Absent -> MarketBrowseMessage(text = copy.statusAbsent)
            is MarketIndexState.Ok -> if (idx.index.packs.isEmpty()) {
                MarketBrowseMessage(text = copy.statusNoPacks)
            } else {
                MarketBrowseList(idx = idx, state = state, copy = copy, actions = actions, modifier = modifier)
            }
        }
    }
}

/** 浏览档的单句态（版本不足 / 索引缺席 / 空索引）：一句实话，不摆假列表。 */
@Composable
private fun MarketBrowseMessage(text: String, amber: Boolean = false) {
    EratwText(
        text = text,
        tone = EratwTextTone.NOTE,
        colorOverride = if (amber) EratwInk.amber() else null,
    )
}

/** 有索引时的正文：同步事实 + 两类剔除告示 + 虚拟化分组列表。 */
@Composable
private fun MarketBrowseList(
    idx: MarketIndexState.Ok,
    state: MarketViewModel.MarketUiState,
    copy: MarketCopy,
    actions: MarketChromeActions,
    modifier: Modifier,
) {
    val listState = rememberLazyListState()
    Column(modifier = modifier.fillMaxWidth()) {
        EratwText(text = MarketPhrases.syncTimePhrase(copy, idx), tone = EratwTextTone.MUTED)
        MarketBrowseNotice { MarketPhrases.droppedNotice(copy, idx.index.dropped) }
        MarketBrowseNotice { MarketPhrases.coverIgnoredNotice(copy, idx.index.coverIgnored) }
        if (state.groups.isEmpty()) {
            WorkshopFilterEmpty(state = state, copy = copy, actions = actions)
        } else {
            Spacer(Modifier.height(ShellSpace.CardGap))
            MarketBrowseRows(listState, state, copy, actions)
        }
    }
}

/** 剔除告示（两类同形）：[phrase] 为空时整行不出，不占垂直空间。 */
@Composable
private fun MarketBrowseNotice(phrase: () -> String) {
    val text = phrase()
    if (text.isNotEmpty()) {
        EratwText(text = text, tone = EratwTextTone.NOTE, colorOverride = EratwInk.amber())
    }
}

/**
 * 分组行列表：分组头 + 行卡，虚拟化滚动与边缘渐隐都在这一层。
 *
 * 换排序 / 换过滤时行会重新排位，`animateItem` 让「谁挪到了哪」读得出来（同一条记录平移过去，
 * 而不是整屏瞬间重排）；淡入淡出只用一档 [ShellMotion.content]，不在滚动路径上做长动画。
 * 时长受系统「移除动画」偏好约束，关掉动效时直接落到新顺序。
 */
@Composable
private fun ColumnScope.MarketBrowseRows(
    listState: LazyListState,
    state: MarketViewModel.MarketUiState,
    copy: MarketCopy,
    actions: MarketChromeActions,
) {
    Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 12.dp),
        ) {
            state.groups.forEach { group ->
                item(key = "group:${group.kind}") {
                    Column(
                        modifier = Modifier.animateItem(
                            fadeInSpec = ShellMotion.content(),
                            placementSpec = ShellMotion.content(),
                            fadeOutSpec = ShellMotion.content(),
                        ),
                    ) {
                        ShellGroupHeader(
                            title = group.label,
                            subtitle = MarketReadouts.groupCountPhrase(copy, group.rows.size),
                            accent = EratwInk.zoneWorkshop(),
                        )
                        Spacer(Modifier.height(ShellSpace.CardGap))
                    }
                }
                items(
                    items = group.rows,
                    key = { row -> "row:${MarketViewModel.indexRowKey(row.entry)}" },
                ) { row ->
                    Column(
                        modifier = Modifier.animateItem(
                            fadeInSpec = ShellMotion.content(),
                            placementSpec = ShellMotion.content(),
                            fadeOutSpec = ShellMotion.content(),
                        ),
                    ) {
                        MarketRowParts.MarketPackRow(
                            row = row,
                            state = state,
                            copy = copy,
                            actions = actions,
                        )
                        Spacer(Modifier.height(ShellSpace.CardGap))
                    }
                }
            }
        }
        ShellEdgeFades(
            top = listState.canScrollBackward,
            bottom = listState.canScrollForward,
            color = EratwInk.background(),
        )
    }
}

/** 过滤后为空的那句话：有搜索词报搜索词，没有就报索引本身没包（恢复面在 [WorkshopFilterEmpty]）。 */
internal fun emptyFilterText(state: MarketViewModel.MarketUiState, copy: MarketCopy): String =
    state.browseQuery.trim().takeIf { it.isNotEmpty() }
        ?.let { copy.fill(copy.workshopEmptySearchFormat, it) }
        ?: copy.statusNoPacks

/**
 * 「我的库」档正文（WORKSHOP-1）：已装区独占主滚动，源地址收在底部一条可展开的披露行。
 * 两段共用一根 `verticalScroll`：已装行本身是短列表（按包去重），不需要再套一层虚拟化；
 * 源地址是低频高级项，展开才出正文，默认不抢已装名单的视线。
 *
 * 启用 / 卸载的回执（成功、被写闸挡下、失败）也落在这里：玩家是在这一档按的钮，反馈必须
 * 在同一档看得见，而不是只写在「浏览」档的那一行状态句里。
 */
@Composable
internal fun MarketLibraryBody(
    state: MarketViewModel.MarketUiState,
    copy: MarketCopy,
    actions: MarketChromeActions,
    modifier: Modifier = Modifier,
    onBrowse: (() -> Unit)? = null,
) {
    val scrollState = rememberScrollState()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(scrollState),
    ) {
        MarketRowParts.MarketNoteLine(state = state)
        MarketInstalledSection(state = state, copy = copy, actions = actions, onBrowse = onBrowse)
        Spacer(Modifier.height(20.dp))
        MarketHairline()
        Spacer(Modifier.height(12.dp))
        MarketEndpointSection(state = state, copy = copy, actions = actions)
    }
}

/** 已装管理区（契约 §2 mkm-ui 判据 3：列表 + 占用读数 + 待启用计数 + 空态两句）。 */
@Composable
private fun MarketInstalledSection(
    state: MarketViewModel.MarketUiState,
    copy: MarketCopy,
    actions: MarketChromeActions,
    onBrowse: (() -> Unit)?,
) {
    val snap = state.snapshot
    if (snap == null) {
        EratwText(text = copy.indexLoading, tone = EratwTextTone.NOTE)
        Spacer(Modifier.height(ShellSpace.CardGap))
        ShellSkeletonRow(lines = MARKET_SKELETON_LINES)
        return
    }
    // 手动清扫入口（CONTRACT-MKM-W5-GC 余项 D3）：只在宿主接线后出现（onSweep = null 不演
    // 死按钮），库里没包不摆（空库没得清；孤儿目录的清扫由开设置页的启动触发兜底）。
    // 与装/更新/卸/桥共用 installingKey 一把单飞闸（服务端同一把 mutationLock）。
    val onSweep = actions.onSweep
    val sweepSlot: (@Composable () -> Unit)? = if (onSweep != null && snap.installed.isNotEmpty()) {
        {
            EratwGhostButton(
                text = copy.sweepButton,
                onClick = onSweep,
                enabled = MarketBridgeUi.bridgeImportEnabled(state),
            )
        }
    } else {
        null
    }
    // 待启用 = 库里有这份、游戏侧还没生效（gameEffective != true：null = 台账无记录）。
    // 它不是错误，是该给的下一步；读数放在计数行，玩家一眼知道「还有几件没接上」。
    val pending = state.installedRows.count { it.gameEffective != true }
    val countText = buildString {
        append(copy.fill(copy.installedCountFormat, state.installedRows.size, snap.installedBytes))
        if (pending > 0) {
            append(" · ")
            append(copy.fill(copy.workshopPendingFormat, pending))
        }
    }
    // 标题统一走共享分组头（与浏览档各 kind 分组同一副骨），清扫动作挂标题行右端。
    // 计数与行集同源（按包去重后一行 = 一个包）；占用读数仍取快照全量字节。
    ShellGroupHeader(
        title = copy.installedTitle,
        subtitle = countText,
        accent = EratwInk.zoneWorkshop(),
        trailing = sweepSlot,
    )
    Spacer(Modifier.height(ShellSpace.CardGap))
    if (snap.installed.isEmpty()) {
        // 空态两句：主句说为什么空着，副句说这一步怎么做；有「浏览」接线时再给一步可点的去处
        // （M3：空态要说清下一步，而不是只把玩家留在空白里）。
        EratwText(text = copy.installedEmptyTitle, tone = EratwTextTone.NOTE)
        EratwText(text = copy.installedEmptyHint, tone = EratwTextTone.MUTED)
        if (onBrowse != null) {
            Spacer(Modifier.height(8.dp))
            EratwGhostButton(text = copy.workshopLibraryEmptyAction, onClick = onBrowse)
        }
        return
    }
    for (row in state.installedRows) {
        MarketRowParts.MarketInstalledCard(row = row, state = state, copy = copy, actions = actions)
        Spacer(Modifier.height(ShellSpace.CardGap))
    }
}

/** 端点编辑行（market-source.ts：真相只在 [MarketService.endpoint]，无代理输入框是裁定口径）。 */
@Composable
private fun MarketEndpointSection(
    state: MarketViewModel.MarketUiState,
    copy: MarketCopy,
    actions: MarketChromeActions,
) {
    val endpoint = state.snapshot?.endpoint ?: return
    // 端点编辑是「改一个源地址」的高级操作，不是市场页的主业。原来它常驻在名单末尾：
    // 三句说明 + 一串地址 + 输入框 + 两颗按钮，把整页最低处压成一块设置面板，既抢名单的
    // 视线，也和「浏览 / 安装」的主语气不是一回事。现在默认收成一行：标题 + 当前档位；
    // 展开才出正文。收起态那句话照旧在（玩家不会以为这里还是默认源）。
    var expanded by rememberSaveable { mutableStateOf(false) }
    ShellDisclosureHeader(
        title = copy.endpointTitle,
        expanded = expanded,
        onToggle = { expanded = !expanded },
        accent = EratwInk.accent(),
        badge = MarketEndpointUi.endpointStatus(copy, endpoint),
    )
    ShellVisibility(
        visible = expanded,
        enter = ShellMotion.disclosureEnter(),
        exit = ShellMotion.disclosureExit(),
    ) {
        EratwText(text = copy.endpointIntro, tone = EratwTextTone.NOTE)
        Spacer(Modifier.height(MARKET_FIELD_GAP))
        // 显式读数：当前生效的那串地址（market-source.ts SourceRowUi.address :89）
        EratwText(text = endpoint, tone = EratwTextTone.MUTED)
        Spacer(Modifier.height(MARKET_FIELD_GAP))
        OutlinedTextField(
            value = state.endpointDraft,
            onValueChange = actions.onEndpointDraftChange,
            singleLine = true,
            textStyle = ShellType.Body,
            colors = ShellField.outlined(),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(MARKET_FIELD_GAP))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EratwFilledButton(
                text = copy.endpointSave,
                onClick = actions.onEndpointSave,
                enabled = state.installingKey == null,
            )
            // 恢复默认走同一条保存通路（空草稿 = reset，market-source.ts :189-196）；只在覆盖态出现（showReset :129）
            if (MarketEndpointUi.isOverridden(endpoint)) {
                EratwGhostButton(
                    text = copy.endpointReset,
                    onClick = actions.onEndpointReset,
                    enabled = state.installingKey == null,
                )
            }
        }
    }
}

/** 卸载确认弹窗：一次确认门（actions.ts runUninstall :237-254——未确认前一个字节都不动、连服务都不叫）。 */
@Composable
internal fun MarketUninstallDialog(
    state: MarketViewModel.MarketUiState,
    copy: MarketCopy,
    actions: MarketChromeActions,
) {
    val pending = state.pendingUninstall ?: return
    EratwDialogCard(
        onDismissRequest = actions.onUninstallCancel,
        maxWidth = MARKET_CONFIRM_MAX_WIDTH,
        maxHeight = MARKET_CONFIRM_MAX_HEIGHT,
        immersive = false,
    ) {
        EratwText(
            text = copy.fill(copy.uninstallConfirmTitleFormat, pending.rec.name),
            tone = EratwTextTone.HEADLINE,
        )
        EratwText(text = copy.uninstallConfirmBody, tone = EratwTextTone.NOTE)
        Spacer(Modifier.height(8.dp))
        EratwButtonRow {
            EratwGhostButton(text = copy.uninstallConfirmCancel, onClick = actions.onUninstallCancel)
            EratwFilledButton(
                text = copy.uninstallConfirmOk,
                onClick = actions.onUninstallConfirm,
                enabled = state.installingKey == null,
                container = EratwInk.danger(),
            )
        }
    }
}

/**
 * 行级小组件（行卡片 / 徽章 / chips / 进度条）：与分区级组件分一组，摆位与判定照旧全在
 * 状态与话术函数里，这里只渲染。
 */
internal object MarketRowParts {

    /** 内联状态行那一句（market-view.ts 的 mk-note 口径：一切正常不该有废话，空串不占行）。 */
    @Composable
    fun MarketNoteLine(state: MarketViewModel.MarketUiState) {
        if (state.note.isBlank()) return
        EratwText(
            text = state.note,
            tone = EratwTextTone.NOTE,
            colorOverride = if (state.noteWarn) EratwInk.danger() else null,
        )
    }

    /** 过滤 chip：选中档亮底亮边，未选中档发丝边（骨架在 `ui/design/ShellFilterChip`）。 */
    @Composable
    fun MarketChip(
        text: String,
        selected: Boolean,
        onClick: () -> Unit,
        glyph: ShellGlyph? = null,
    ) {
        ShellFilterChip(text = text, selected = selected, onClick = onClick, glyph = glyph)
    }

    /**
     * 包行（WORKSHOP-1 紧凑化）：56×56 封面缩略 + 三行文字（名字 / 作者·版本·体积 /
     * 下载量·收藏）+ 行尾一颗主行动。点击整行展开详情的行为不变，判定仍全在状态与话术里。
     *
     * 行尾动作补齐了「下载 → 启用」的下一步：已下载且游戏侧未生效时给「启用」（桥），
     * 已生效时只留一句「已启用」——不再让玩家为了一颗按钮跑去「我的库」找同一条。
     */
    @Composable
    fun MarketPackRow(
        row: MarketViewModel.MarketRow,
        state: MarketViewModel.MarketUiState,
        copy: MarketCopy,
        actions: MarketChromeActions,
    ) {
        val key = MarketViewModel.indexRowKey(row.entry)
        var expanded by remember(key) { mutableStateOf(false) }
        val pending = state.installedRows.firstOrNull {
            it.rec.kind == row.entry.kind && it.rec.id == row.entry.id && it.gameEffective != true
        }
        ShellListRow(onClick = { expanded = !expanded }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MarketCoverBox(row = row)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = row.entry.name,
                            color = EratwInk.text(),
                            // 行标题加重一档：一屏十几行里「包名」必须是第一读级，
                            // 与作者 / 体积那行弱读数拉开层级（M3：列表主文本 titleSmall 档）。
                            style = ShellType.Body.copy(fontWeight = FontWeight.Medium),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(6.dp))
                        MarketBadge(text = MarketOptimistic.kindLabel(row.entry.kind))
                        row.entry.gameId?.let { gid ->
                            Spacer(Modifier.width(4.dp))
                            MarketBadge(text = gid)
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = copy.fill(
                            copy.rowMetaFormat,
                            row.entry.author,
                            row.entry.version,
                            MarketReadouts.formatBytes(row.entry.zipBytes),
                        ),
                        color = EratwInk.textMuted(),
                        style = ShellType.Label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = MarketReadouts.downloadCountPhrase(
                                copy,
                                MarketStatsUi.downloadsFor(state.stats, row.entry.zipUrl),
                            ),
                            color = EratwInk.textDim(),
                            style = ShellType.Label,
                        )
                        if (!row.appOk) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = copy.fill(copy.minAppVersionFormat, row.entry.minAppVersion),
                                color = EratwInk.amber(),
                                style = ShellType.Label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        val favorited =
                            MarketContract.favoriteKey(row.entry.kind, row.entry.id) in state.favorites
                        TextButton(
                            onClick = { actions.onToggleFavorite(row) },
                            modifier = Modifier.heightIn(min = ShellSpace.RowMinHeight),
                            contentPadding = ShellButton.CompactPadding,
                            colors = ShellButton.text(
                                if (favorited) EratwInk.accent() else EratwInk.textDim(),
                            ),
                        ) {
                            Text(
                                text = if (favorited) copy.favoriteAdded else copy.favoriteAdd,
                                style = ShellType.Label,
                            )
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                MarketRowPrimaryAction(
                    row = row,
                    state = state,
                    copy = copy,
                    actions = actions,
                    pending = pending,
                )
            }
            if (state.installingKey == key) {
                Spacer(Modifier.height(6.dp))
                MarketProgressBar(progress = state.progress)
                // 取消只对资源包生效：普通包的安装链没有取消探针，不摆一颗点了没用的钮。
                // 词面复用市场域既有的取消字（同表三语，不新增文案键）。
                if (MarketResourceInstallUi.isResource(row.entry)) {
                    Spacer(Modifier.height(6.dp))
                    EratwGhostButton(
                        text = copy.uninstallConfirmCancel,
                        onClick = actions.onCancelInstall,
                    )
                }
            }
            // 更新事实（可更新到 X / 已安装 …）只在本机装过时才有内容；一行小字，不另开一块。
            if (row.appOk) {
                MarketPhrases.updatePhrase(copy, row).takeIf { it.isNotEmpty() }?.let {
                    Spacer(Modifier.height(2.dp))
                    Text(text = it, color = EratwInk.textMuted(), style = ShellType.Label, maxLines = 1)
                }
            }
            ShellVisibility(
                visible = expanded,
                enter = ShellMotion.rowEnter(),
                exit = ShellMotion.rowExit(),
            ) {
                Spacer(Modifier.height(MARKET_FIELD_GAP))
                MarketRowDetails(row = row, copy = copy)
            }
        }
    }

    /**
     * 行尾主行动：装 / 更新 / 启用 / 已启用四态单选。
     *
     * [pending] = 同一 `(kind,id)` 在库里且游戏侧没生效的那条；它只在「已下载且最新」时
     * 才被用到（[MarketViewModel.MarketRow.installed]），此时主行动从「无」变成「启用」。
     * 忙态（别的行在装）按既有单飞闸禁用，不演假可点。
     */
    @Composable
    private fun MarketRowPrimaryAction(
        row: MarketViewModel.MarketRow,
        state: MarketViewModel.MarketUiState,
        copy: MarketCopy,
        actions: MarketChromeActions,
        pending: MarketViewModel.MarketInstalledRow?,
    ) {
        val installingThis = state.installingKey == MarketViewModel.indexRowKey(row.entry)
        when {
            installingThis -> Unit
            row.action != MarketViewModel.MarketRowAction.NONE -> EratwFilledButton(
                // 资源包这一键是「下载并导入游戏」，不是普通包的「下载」——按 kind 分流，
                // 文案全在 [MarketResourceInstallUi] 取，Card 不自己拼字。
                text = if (MarketResourceInstallUi.isResource(row.entry)) {
                    MarketResourceInstallUi.installButton(copy, row.action)
                } else {
                    when (row.action) {
                        MarketViewModel.MarketRowAction.INSTALL -> copy.actionInstall
                        MarketViewModel.MarketRowAction.UPDATE -> copy.actionUpdate
                        MarketViewModel.MarketRowAction.NONE -> copy.actionInstall
                    }
                },
                onClick = { actions.onInstall(row) },
                enabled = state.installingKey == null,
            )
            row.installed && pending != null -> EratwFilledButton(
                text = copy.bridgeInstallButton,
                onClick = { actions.onBridgeImport(pending) },
                enabled = MarketBridgeUi.bridgeImportEnabled(state),
            )
            row.installed -> Text(
                // 资源包没有游戏侧开关台账，落「已导入游戏」而不是「已启用」（那是口上/Mod 包的状态）。
                text = if (MarketResourceInstallUi.isResource(row.entry)) {
                    copy.resourceImported
                } else {
                    copy.workshopGameActive
                },
                color = EratwInk.accent(),
                style = ShellType.Label,
            )
            else -> Unit
        }
    }

    /** 安装进度条：总数已知给确定性比例，未知给匀速扫描（不编假百分比，market-panel.ts:253-260）。 */
    @Composable
    fun MarketProgressBar(progress: MarketViewModel.MarketProgress?) {
        val frac = progress?.takeIf { it.totalBytes > 0 }?.let {
            (it.doneBytes.toFloat() / it.totalBytes.toFloat()).coerceIn(0f, 1f)
        }
        // 轨道与带高交给 ShellProgress：与设置页首扫、口上卡读清单是同一档细带。
        ShellProgress(
            accent = EratwInk.accent(),
            progress = frac,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    /** 详情展开区：license / summary / sourceUrl / 文件计数（机器读数只进这一层）。 */
    @Composable
    fun MarketRowDetails(row: MarketViewModel.MarketRow, copy: MarketCopy) {
        Column {
            EratwText(text = copy.detailTitle, tone = EratwTextTone.NOTE)
            EratwText(text = copy.fill(copy.detailLicenseFormat, row.entry.license), tone = EratwTextTone.NOTE)
            row.entry.summary?.let {
                EratwText(text = copy.fill(copy.detailSummaryFormat, it), tone = EratwTextTone.NOTE)
            }
            row.entry.sourceUrl?.let {
                EratwText(text = copy.fill(copy.detailSourceFormat, it), tone = EratwTextTone.MUTED)
            }
            EratwText(
                text = copy.fill(
                    copy.detailFilesFormat,
                    row.entry.fileCount,
                    MarketReadouts.formatBytes(row.entry.unpackedBytes),
                ),
                tone = EratwTextTone.MUTED,
            )
        }
    }

    /**
     * 已装卡（WORKSHOP-1）：名 + 状态点 / 元信息 / 来源与摘要前缀 / 一行动作。
     *
     * 三档状态不再都折成一句灰字：true = 已生效（绿）、false = 台账有旧版（琥珀）、
     * null = 库里有但从未接进游戏（暗）。只有「没生效」的两档才给主按钮「启用」——
     * 已生效那份给一颗「重新启用」只会让玩家以为状态坏了。
     */
    @Composable
    fun MarketInstalledCard(
        row: MarketViewModel.MarketInstalledRow,
        state: MarketViewModel.MarketUiState,
        copy: MarketCopy,
        actions: MarketChromeActions,
    ) {
        val live = row.gameEffective
        // 桥的忙态占的是这一行的行键（SettingsActivity.marketBridgeImport 传 row.key），
        // 所以进度条能钉在被按的那张卡上：编译 / 落盘没有字节可读，用不确定带而不是假百分比。
        val enabling = state.installingKey == row.key
        ShellListRow {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = row.rec.name,
                    color = EratwInk.text(),
                    style = ShellType.Body,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                MarketBadge(text = row.kindLabel)
                Spacer(Modifier.width(8.dp))
                ShellStatusDot(
                    text = when (live) {
                        true -> copy.installedGameEffective
                        false -> copy.installedGameNotEffective
                        null -> copy.workshopGamePending
                    },
                    tone = when (live) {
                        true -> EratwInk.accent()
                        false -> EratwInk.amber()
                        null -> EratwInk.textDim()
                    },
                    modifier = Modifier.widthIn(max = 148.dp),
                )
            }
            Spacer(Modifier.height(3.dp))
            Text(
                text = copy.fill(
                    copy.rowMetaFormat,
                    row.rec.author,
                    row.rec.version,
                    MarketReadouts.formatBytes(row.rec.bytes),
                ),
                color = EratwInk.textMuted(),
                style = ShellType.Label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = row.sourceLabel,
                    color = EratwInk.textDim(),
                    style = ShellType.Label,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                row.digestPrefix?.let {
                    Text(
                        text = copy.fill(copy.installedDigestFormat, it),
                        color = EratwInk.textDim(),
                        style = ShellType.Label,
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.height(MARKET_FIELD_GAP))
            if (enabling) {
                ShellProgress(accent = EratwInk.accent(), progress = null)
                Spacer(Modifier.height(MARKET_FIELD_GAP))
            }
            // 启用 + 卸载同行：两颗键共用 installingKey 一把单飞闸（桥的旧版清理随导入自动做，
            // 不弹框）。已生效时只留卸载 —— 没有下一步可走，不摆一颗点不动的灰钮。
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (live != true) {
                    EratwFilledButton(
                        text = copy.bridgeInstallButton,
                        onClick = { actions.onBridgeImport(row) },
                        enabled = MarketBridgeUi.bridgeImportEnabled(state),
                    )
                }
                Spacer(Modifier.weight(1f))
                EratwGhostButton(
                    text = copy.uninstallConfirmOk,
                    onClick = { actions.onUninstallRequest(row) },
                    enabled = MarketBridgeUi.bridgeImportEnabled(state),
                )
            }
        }
    }

    /** 小徽章（kind / gameId 只作展示不过滤；字符不当图标用，框里只有文字）。骨架在 `ShellListBadge`。 */
    @Composable
    private fun MarketBadge(text: String) {
        ShellListBadge(text = text)
    }
}

/**
 * 「装进游戏」的纯投影半边（CONTRACT-MKM-W3-UI2）：桥五态 → 状态行人话、忙态短语、单飞闸。
 * 与 MarketPhrases 同款纪律——纯 JVM 函数零 Android/Compose 依赖，宿主（SettingsActivity 的
 * marketBridgeImport）与定向单测共用同一条判定；Compose 层只渲染。五态的形状权威 =
 * [MarketBridgeOutcome]（封闭密封族「五态不许加」），本对象不复制那份定义。
 */
internal object MarketBridgeUi {

    /** 进行中那句：{0} 包名（桥无进度回调缝，一句进行中顶到底）。 */
    fun bridgeBusyPhrase(copy: MarketCopy, name: String): String =
        copy.fill(copy.bridgeBusyFormat, name)

    /**
     * 忙拒那句（A-4）：`mods/rt2` 写闸被另一条入口（补丁导入 / 重新编译）占着，本次桥
     * 根本没起跑、一个字节没动 —— 必须给玩家一句可辨结果，不能只留日志。
     */
    fun bridgeRejectedRt2Busy(copy: MarketCopy, name: String): String =
        copy.fill(copy.bridgeRejectedRt2BusyFormat, name)

    /**
     * 桥五态 → 状态行一句人话（契约 §2.2 的 JVM 级调用链）。[MarketBridgeOutcome] 是封闭
     * 密封族（其 KDoc：「五态不许加」），when 穷尽 = 无未知态的编译级保证；五句互异、全部
     * 不 blank 由 MarketViewModelTest 钉死。ImportFailed 的 failure 原文**不上屏**（契约
     * §2.4，照 W1 拒因 detail 不进玩家文案纪律）：{1} 槽只接失败类别人话——复用既有导入
     * 失败句式 [modImportFailureTitle]（类别词面单源在 ModImportCopy，不复制第二份），
     * 语言随市场文案表的 lang 单路取（AGENTS 文案表约定：取语言只有一条路）。
     */
    fun bridgeNote(
        copy: MarketCopy,
        name: String,
        outcome: MarketBridgeOutcome,
        hotQueued: Boolean = false,
    ): String {
        if (hotQueued && outcome is MarketBridgeOutcome.Ok) {
            return copy.fill(copy.bridgeHotOkFormat, outcome.packageId)
        }
        return when (outcome) {
            is MarketBridgeOutcome.Ok -> copy.fill(copy.bridgeOkFormat, outcome.packageId)
            MarketBridgeOutcome.NotFound -> copy.bridgeNotFound
            MarketBridgeOutcome.EmptyPack -> copy.bridgeEmptyPack
            is MarketBridgeOutcome.ImportFailed -> copy.fill(
                copy.bridgeFailedFormat,
                name,
                modImportFailureTitle(outcome.failure.kind, ModImportCopy.of(copy.lang)),
            )
            is MarketBridgeOutcome.LedgerFailed -> copy.bridgeLedgerFailed
        }
    }

    /**
     * 单飞闸：装进游戏与装/更新/卸载/手动清扫共用 installingKey 一把互斥（market-panel.ts
     * :244-307 的单键互斥口径；清扫占 [MarketViewModel.SWEEP_GATE_KEY] 哨兵，CONTRACT-MKM-W5-GC
     * 余项 D2）。忙态判据共两把、没有第三条口径：市场侧 [installingKey] + `mods/rt2` 进程级
     * 写闸（[rt2Busy] = `RT2_WRITE_GATE.isBusy`，A-4）；判据本体在
     * [bridgeImportAllowed]（跟着写者走），行按钮 disabled 与宿主入口（marketBridgeImport 的
     * 第二道挡）同一函数单源，进行中重复点击进不到第二次 import。
     *
     * [rt2Busy] 暂给默认 false：宿主调用点（`SettingsActivity:1865`）归 A3 第二段，接线时
     * 必须传闸读数 —— 本段只落地纯判据与单测，不改现有行为。
     */
    fun bridgeImportEnabled(
        state: MarketViewModel.MarketUiState,
        rt2Busy: Boolean = false,
    ): Boolean = bridgeImportAllowed(state.installingKey, rt2Busy)
}

/**
 * E1 封面判据（纯函数，JVM 可测）。
 *
 * `coverUrl` 在 MarketVerifierImpl（:57-67）已过封面闸：缺席或不合格的都被抹成 null 并计
 * `coverIgnored`。这里只做**渲染侧**的最后一判：能不能当远程图片取。不合法就回落到占位，
 * 绝不把空串 / 相对路径 / 非 http(s) 交给图片层（那是崩溃与 FileUriExposed 的入口）。
 *
 * 真机是否真去网络取字节属图片层职责（本仓无 Coil，远程解码 TODO(verify) 真机）；
 * 本对象只保证「给图片层的 url 一定是可取的 http(s)，否则占位」。
 */
internal object MarketCover {
    sealed class Decision {
        data class Render(val url: String) : Decision()
        data object Placeholder : Decision()
    }

    fun decision(coverUrl: String?): Decision {
        val url = coverUrl?.trim().takeUnless { it.isNullOrEmpty() }
        val usable = url != null &&
            (url.lowercase().startsWith("http://") || url.lowercase().startsWith("https://"))
        return if (usable) Decision.Render(url!!) else Decision.Placeholder
    }
}

/**
 * E1 封面缩略位（WORKSHOP-1：52dp 满宽容 → 56×56 圆角方图）。
 *
 * 判据仍是 [MarketCover.decision]（只放行 http(s)）；占位不写第二种底色：面 = 铜金分区色
 * 12% 洗底，字 = 包名首字（中文取第一个字、英文取首字母）。首字占位比一整条灰带更像
 * 「这本书的封面」，也让同一屏十几行有可扫的锚点。
 */
@Composable
private fun MarketCoverBox(
    row: MarketViewModel.MarketRow,
    size: Dp = MARKET_COVER_SIZE,
) {
    val decision = MarketCover.decision(row.entry.coverUrl)
    val initial = row.entry.name.trim().take(1).ifEmpty { "·" }
    val placeholder: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .size(size)
                .clip(ShellShape.Inset)
                .background(EratwInk.zoneWorkshop().copy(alpha = 0.14f))
                // 发丝描边给占位一块「封面」的边界：没有它，淡铜方块在深色底上读成
                // 一坨没对齐的底色，首字像浮在行里。
                .border(BorderStroke(1.dp, EratwInk.zoneWorkshop().copy(alpha = 0.32f)), ShellShape.Inset),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initial,
                color = EratwInk.zoneWorkshop(),
                style = ShellType.Figure,
                maxLines = 1,
            )
        }
    }
    when (decision) {
        // E1：可取的 http(s) ⇒ 真取图；失败时 MarketCoverImage 自己回落到 placeholder。
        is MarketCover.Decision.Render -> MarketCoverImage(
            url = decision.url,
            height = size,
            fallback = placeholder,
            modifier = Modifier.size(size).clip(ShellShape.Inset),
        )
        MarketCover.Decision.Placeholder -> placeholder()
    }
}

/** 封面缩略边长：56dp = 行内两行文字的自然高度，不把行撑成卡片。 */
private val MARKET_COVER_SIZE = 56.dp

/** 确认弹窗封顶：窄屏也留得下两颗按钮。 */
private val MARKET_CONFIRM_MAX_WIDTH = 420.dp
private val MARKET_CONFIRM_MAX_HEIGHT = 320.dp

/** 筛选片间距：档位之间只留一口气，合成一条连续的带。 */
private val MARKET_CHIP_GAP = 6.dp

/** 收藏档与 kind 档之间的竖发丝高度：比片矮一半，读成「分隔」而不是「另一枚片」。 */
private val MARKET_CHIP_RULE_HEIGHT = 18.dp

/** 行内元素间距（元信息 → 统计 → 动作 → 进度）：同一张卡里的节奏值。 */
private val MARKET_FIELD_GAP = 8.dp

/** 首读占位行数：三行足够读出「在加载」，再多就比真名单还长。 */
private const val MARKET_SKELETON_LINES = 3
