package com.eratw.port.android.market


import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import com.eratw.port.android.SegmentedSwitcher
import com.eratw.port.android.ui.EratwGhostButton
import com.eratw.port.android.ui.EratwInk
import com.eratw.port.android.ui.EratwText
import com.eratw.port.android.ui.EratwTextTone
import com.eratw.port.android.ui.design.ShellAmbientGlow
import com.eratw.port.android.ui.design.ShellButton
import com.eratw.port.android.ui.design.ShellEdgeFades
import com.eratw.port.android.ui.design.ShellField
import com.eratw.port.android.ui.design.ShellGlyph
import com.eratw.port.android.ui.design.ShellIcon
import com.eratw.port.android.ui.design.ShellIconDefaults

import com.eratw.port.android.ui.design.ShellPress
import com.eratw.port.android.ui.design.ShellShape
import com.eratw.port.android.ui.design.ShellSideFades
import com.eratw.port.android.ui.design.ShellSpace
import com.eratw.port.android.ui.design.ShellType
import com.eratw.port.android.ui.design.rememberShellFade
import com.eratw.port.android.ui.design.shellFocusGlow
import com.eratw.port.android.ui.design.shellGlassSurface
import com.eratw.port.android.ui.design.shellHalo

/**
 * 创意工坊整页（WORKSHOP-1/2 → 2026-12-04 迁为设置页独立标签档）：浏览 / 我的库 / 发布
 * 三档共用这一页，不是 Dialog、也不是新 Activity。它曾是「市场入口卡 + 覆盖层」两段式，
 * 主人拍板改成与移植版 / 原版引擎 / Mod / 关于并列的第五档——逛包是目的地，不是设置项。
 *
 * ## 信息架构
 * - **浏览**：搜索（名字 / 作者 / 编号）+ kind / 已下载 / 收藏 chips + 组内排序 + 虚拟化列表。
 * - **我的库**：已装（占用 / 待启用 / 状态点 / 启用 / 卸载）+ 底部可展开的源地址。
 * - **发布**（WORKSHOP-2）：类型卡 + 文件区 + 元数据 + 钉底上传条；原 620×720 Dialog 已拆掉。
 *
 * ## [embedded] 两副面孔
 * - `false`（覆盖层原形态，留给其它宿主 / 测试）：自吃背景与安全区，顶栏带返回钮，
 *   系统返回先回浏览档、再按退出本页；
 * - `true`（设置页标签档）：背景与安全区由设置页壳层统一管，顶栏收成「铜金首字条 +
 *   标题 + 读数 + 拉取」的紧凑页头（返回钮摘除——换目的地用标签条就够，页内再摆一颗
 *   返回是同一意思摆两次）；系统返回经 `actions.onDismiss` 回 Mod 档。
 *
 * 渲染零判定：[MarketViewModel.MarketUiState] 是唯一状态源，本文件只做摆位与取词；
 * 发布态（[WorkshopPublishHost]）是作者面的另一条线，与安装状态机没有一格重叠。
 */
@Composable
internal fun WorkshopPage(
    state: MarketViewModel.MarketUiState,
    copy: MarketCopy,
    actions: MarketChromeActions,
    serviceReady: Boolean,
    /**
     * 发布档的宿主接线（WORKSHOP-2）。`null` = 这个宿主没接发布 ⇒ 档位整格不出现，
     * 顶栏也不给发布入口（不演死按钮）。
     */
    publish: WorkshopPublishHost? = null,
    /** true = 作为设置页的 WORKSHOP 标签档渲染（页头紧凑、不吃背景与安全区、无返回钮）。 */
    embedded: Boolean = false,
) {
    var tab by rememberSaveable { mutableStateOf(WorkshopTab.BROWSE) }
    // 宿主没接发布时，存档恢复出来的 PUBLISH 档要退回浏览档——不然正文是一块空白。
    val shownTab = if (publish == null && tab == WorkshopTab.PUBLISH) WorkshopTab.BROWSE else tab
    // 表单状态提到页面级：切到「我的库」再切回来，填了一半的元数据不该被重组丢掉。
    // key 用 prefill：换了一批文件（解包出一份旧清单）才换一张新表单。
    //
    // 这里**只记住表单，不记住宿主**（2026-12-04 修「选完文件毫无反应」）：host 是一份
    // 不可变快照，里面装着 files / state / channelReady，选一批文件、换一次上传状态都会
    // 产生新实例；把 host 一起 remember 进场景，页面读到的永远是「刚打开工坊那一刻」的
    // 空文件表与 Idle 状态，玩家选完 zip 或散文件后界面上什么都不会变。表单要跨档存活，
    // 宿主必须每次重组现取。
    val publishForm = remember(publish?.prefill) {
        publish?.let { PublishForm(it.prefill, it.copy.defaultLicense) }
    }
    val publishScene = publishForm?.let { form ->
        publish?.let { WorkshopPublishScene(it, form) }
    }
    // 本页要自己吃系统返回：有子档先回浏览档，再按才交回宿主（覆盖层 = 关页；
    // 标签档 = 回 Mod 档）。不接这一步，从工坊里按返回会直接退出设置页回桌面。
    BackHandler {
        if (shownTab != WorkshopTab.BROWSE) tab = WorkshopTab.BROWSE else actions.onDismiss()
    }
    Box(
        modifier = if (embedded) {
            Modifier.fillMaxSize()
        } else {
            Modifier
                .fillMaxSize()
                .background(EratwInk.background())
                .safeDrawingPadding()
        },
    ) {
        // 铜金氛围光（呼吸档）：工坊是 Mod 域的「深空橱窗」，玻璃页头要有东西可透才成立。
        // 关于页同用这一件但不开呼吸——「逛」的页面光才活着，「看一眼」的页面保持安静。
        if (embedded) {
            ShellAmbientGlow(
                accent = EratwInk.zoneWorkshop(),
                modifier = Modifier.matchParentSize(),
                breathing = true,
            )
        }
        Column(modifier = Modifier.fillMaxSize()) {
            val screen = WorkshopScreen(state, copy, actions, serviceReady)
            WorkshopTopBar(screen, embedded)
            // 顶栏与档位条之间压一道发丝：抬头是「这一页叫什么」，档位是「这一页的三种任务」，
            // 两者不是同一层；没有这道线时，抬头与档位条会读成一条厚工具栏。
            MarketHairline()
            WorkshopTabs(
                selected = shownTab,
                copy = copy,
                publishAvailable = publish != null,
                onSelected = { newTab -> tab = newTab },
            )
            WorkshopBody(
                screen = screen,
                tab = shownTab,
                publish = publishScene,
                onBrowse = { tab = WorkshopTab.BROWSE },
            )
        }
    }
    MarketUninstallDialog(state = state, copy = copy, actions = actions)
}

/** 页头两行：标题（embedded 顶起铜金分区色）+ 概览读数副题。从 [WorkshopTopBar] 拆出守行长。 */
@Composable
private fun WorkshopHeaderTitles(
    state: MarketViewModel.MarketUiState,
    copy: MarketCopy,
    embedded: Boolean,
) {
    Text(
        text = copy.workshopTitle,
        color = if (embedded) EratwInk.zoneWorkshop() else EratwInk.text(),
        style = ShellType.Title,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    Text(
        text = workshopSubtitle(state, copy),
        color = EratwInk.textMuted(),
        style = ShellType.Label,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * 工坊页的公共环境：状态、话术、行动作、服务装配。三项以上的共用参数打包进这一枚，
 * 顶栏与正文各自只拿需要的那一件，不再把同一串参数背两遍。
 */
private class WorkshopScreen(
    val state: MarketViewModel.MarketUiState,
    val copy: MarketCopy,
    val actions: MarketChromeActions,
    val serviceReady: Boolean,
)

/**
 * 正文区：宽屏（平板 / 折叠展开）不让正文拉成一条 1000dp 的长带——居中限宽，行仍然可扫。
 * 服务未装配时只出「一句实话 + 返回」，不演一套点不动的浏览器；发布档例外——它不依赖
 * 市场服务，只要宿主接了上传通道就照常可用。
 *
 * 换档时整块走一档 [rememberShellFade]：三档共用同一根面板，硬切会像闪屏；淡入只动 alpha、
 * 不动布局，玩家从浏览滚到「我的库」再切回来，滚动位置与表单输入都留在原处。
 */
@Composable
private fun ColumnScope.WorkshopBody(
    screen: WorkshopScreen,
    tab: WorkshopTab,
    publish: WorkshopPublishScene?,
    onBrowse: () -> Unit,
) {
    val state = screen.state
    val copy = screen.copy
    val actions = screen.actions
    val serviceReady = screen.serviceReady
    val zoneFade = rememberShellFade(key = tab)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f)
            .widthIn(max = WORKSHOP_CONTENT_MAX_WIDTH)
            .graphicsLayer { alpha = zoneFade }
            .align(Alignment.CenterHorizontally),
    ) {
        if (!serviceReady && tab != WorkshopTab.PUBLISH) {
            Column(modifier = Modifier.fillMaxSize().padding(horizontal = WORKSHOP_SIDE_PADDING)) {
                Spacer(Modifier.height(12.dp))
                EratwText(
                    text = copy.serviceMissing,
                    tone = EratwTextTone.NOTE,
                    colorOverride = EratwInk.amber(),
                )
                Spacer(Modifier.height(12.dp))
                TextButton(
                    onClick = actions.onDismiss,
                    colors = ShellButton.text(EratwInk.textDim()),
                ) {
                    Text(copy.workshopBack, style = ShellType.Body)
                }
            }
        } else {
            when (tab) {
                WorkshopTab.BROWSE -> WorkshopBrowseTab(state, copy, actions)
                WorkshopTab.LIBRARY -> MarketLibraryBody(
                    state = state,
                    copy = copy,
                    actions = actions,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = WORKSHOP_SIDE_PADDING, vertical = 4.dp),
                    onBrowse = onBrowse,
                )
                WorkshopTab.PUBLISH -> {
                    // 只有宿主接了发布且表单已建好才进得来（档位本身也由同一条件出现）。
                    if (publish != null) {
                        WorkshopPublishTab(scene = publish)
                    }
                }
            }
        }
    }
}

/**
 * 顶栏：标题 + 概览读数 + 拉取。标题区可压缩，按钮永远可点。
 *
 * embedded（设置页标签档）时收成紧凑页头：铜金首字条顶起「这是工坊域」的身份，返回钮
 * 摘除——目的地切换已由设置页的标签条承担，页内再摆一颗返回是同一意思摆两次（M3：
 * 导航控件不重复）。非 embedded 保留覆盖层原形态（返回钮吃 `actions.onDismiss`）。
 */
@Composable
private fun WorkshopTopBar(screen: WorkshopScreen, embedded: Boolean) {
    val state = screen.state
    val copy = screen.copy
    val actions = screen.actions
    val serviceReady = screen.serviceReady
    Row(
        modifier = (
            if (embedded) {
                // 玻璃页头：浮在呼吸氛围光上的半透明面（透出底下那团铜金才成立「玻璃」），
                // 左右留 8dp 让它读成一条悬浮横带。2026-12-04 去流光波：原先这里套的是
                // 液态玻璃面（同一副配方 + 一道无限循环的横扫光带），现改用静态玻璃面 ——
                // 横扫不解释任何状态，只是让页头永远在动。
                Modifier
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .shellGlassSurface(EratwInk.zoneWorkshop())
            } else {
                Modifier
            }
            )
            .fillMaxWidth()
            .heightIn(min = if (embedded) WORKSHOP_EMBEDDED_BAR_HEIGHT else WORKSHOP_TOP_BAR_HEIGHT)
            .padding(
                start = if (embedded) 10.dp else 6.dp,
                end = if (embedded) 4.dp else 6.dp,
                top = 4.dp,
                bottom = 4.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!embedded) {
            TextButton(
                onClick = actions.onDismiss,
                modifier = Modifier.heightIn(min = ShellSpace.RowMinHeight),
                contentPadding = ShellButton.CompactPadding,
                colors = ShellButton.text(EratwInk.textDim()),
            ) {
                Text(copy.workshopBack, style = ShellType.Label)
            }
        } else {
            WorkshopZoneMark()
            Spacer(Modifier.width(8.dp))
        }
        Column(modifier = Modifier.weight(1f).padding(horizontal = if (embedded) 0.dp else 4.dp)) {
            WorkshopHeaderTitles(state, copy, embedded)
        }
        if (serviceReady) {
            WorkshopPullButton(state.busy, actions.onPull, copy)
        }
    }
}

/** 分区身份条：铜金渐变竖条 + 外扩微光。工坊读成 Mod 域的另一半，深空里的金属不该是块死色。 */
@Composable
private fun WorkshopZoneMark() {
    Box(
        modifier = Modifier
            .size(22.dp)
            .shellHalo(EratwInk.zoneWorkshop(), alpha = 0.20f),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(ShellSpace.AccentBar)
                .height(20.dp)
                .clip(ShellShape.Bar)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            EratwInk.zoneWorkshop(),
                            EratwInk.zoneWorkshop().copy(alpha = ZONE_MARK_BOTTOM_ALPHA),
                        ),
                    ),
                ),
        )
    }
}

/** 拉取钮：挂刷新字形（整排文字按钮里唯一会「转圈等待」的动作，给一个可寻的锚）。 */
@Composable
private fun WorkshopPullButton(busy: Boolean, onPull: () -> Unit, copy: MarketCopy) {
    TextButton(
        onClick = onPull,
        enabled = !busy,
        modifier = Modifier.heightIn(min = ShellSpace.RowMinHeight),
        contentPadding = ShellButton.CompactPadding,
        colors = ShellButton.text(EratwInk.textDim()),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ShellIcon(
                glyph = ShellGlyph.REFRESH,
                tint = if (busy) {
                    EratwInk.textDim().copy(alpha = ShellIconDefaults.DISABLED_ALPHA)
                } else {
                    EratwInk.textDim()
                },
                size = 15.dp,
            )
            Text(copy.pullButton, style = ShellType.Label)
        }
    }
}

/** 三档切换贴着顶栏：它是「同一页里的三种任务」，不是另一层导航。发布档由宿主的接线决定出不出。 */
@Composable
private fun WorkshopTabs(
    selected: WorkshopTab,
    copy: MarketCopy,
    publishAvailable: Boolean,
    onSelected: (WorkshopTab) -> Unit,
) {
    val tabs = if (publishAvailable) WorkshopTab.entries else WorkshopTab.entries.filter { it != WorkshopTab.PUBLISH }
    SegmentedSwitcher(
        options = tabs,
        selected = selected,
        labelOf = { it.label(copy) },
        onSelected = { newTab ->
            if (selected != newTab) onSelected(newTab)
        },
        modifier = Modifier.padding(horizontal = WORKSHOP_SIDE_PADDING, vertical = 6.dp),
    )
    Spacer(Modifier.height(4.dp))
}

/**
 * 浏览档：搜索 / 过滤 / 排序 / 名单整页一根 verticalScroll（2026-12-05 WORKSHOP-PLAIN 第二步）。
 *
 * 与「我的库」档同款已验证范式：不依赖 Column 的 weight 剩余高度分配，也不嵌 LazyColumn。
 * 真机（vivo V2199A）实测浏览档的 weight + 虚拟化路径整段不组合——摘 AnimatedVisibility
 * 之后列表区仍空白，而 verticalScroll 的「我的库」档一直正常。工坊包量级小，整页滚动
 * 没有虚拟化收益、却是唯一在真机验证过的稳定形态；搜索框/过滤/排序随页面滚动。
 */
@Composable
private fun WorkshopBrowseTab(
    state: MarketViewModel.MarketUiState,
    copy: MarketCopy,
    actions: MarketChromeActions,
) {
    val scrollState = rememberScrollState()
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = WORKSHOP_SIDE_PADDING)
                .verticalScroll(scrollState),
        ) {
            MarketRowParts.MarketNoteLine(state = state)
            MarketUpdateBar(state = state, copy = copy, actions = actions)
            Spacer(Modifier.height(6.dp))
            // 浏览档三件套直接渲染，不包 AnimatedVisibility：visible 恒 true 时 enter 动画
            // 从不播放（死代码），而真机上该包装曾成为组合断树载体（2026-12-05 取证）。
            WorkshopSearchField(state = state, copy = copy, actions = actions)
            Spacer(Modifier.height(2.dp))
            MarketFilterChips(state = state, copy = copy, actions = actions)
            WorkshopSortRow(state = state, copy = copy, actions = actions)
            Spacer(Modifier.height(4.dp))
            MarketBrowseBody(
                state = state,
                copy = copy,
                actions = actions,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        // 名单滚动时上下两端渐隐（产品结构钉子：名单必须挂边缘渐隐）。verticalScroll 的
        // ScrollState 直接派生可滚方向，不依赖 LazyListState——真机已验证同款的「我的库」
        // 档用的也是这根滚动状态族。
        ShellEdgeFades(
            top = scrollState.value > 0,
            bottom = scrollState.value < scrollState.maxValue,
            color = EratwInk.background(),
        )
    }
}

/**
 * 搜索框：整条都是输入面，清空是**框内**的一枚动作（48dp 热区），不是另起一颗按钮。
 *
 * 有词才出现、点一下就回到完整索引：搜索是玩家自己刚做的事，恢复路径必须留在做这件事的地方。
 * 清空钮只有字形，语义名从文案表取（读屏念得出「清空搜索」）。
 */
@Composable
private fun WorkshopSearchField(
    state: MarketViewModel.MarketUiState,
    copy: MarketCopy,
    actions: MarketChromeActions,
) {
    val query = state.browseQuery
    val clearAction: (@Composable () -> Unit)? = if (query.isBlank()) {
        null
    } else {
        { SearchClearAction(label = copy.workshopClearSearch, onClick = { actions.onBrowseQueryChange("") }) }
    }
    // 聚焦光晕（2026-12-04 工坊美化）：打字的那块面微微发铜金——「我在往哪输入」不只靠
    // 边框变色回答。失焦 200ms 收掉，不常驻。
    var focused by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = query,
        onValueChange = actions.onBrowseQueryChange,
        singleLine = true,
        textStyle = ShellType.Body,
        shape = ShellShape.Chip,
        leadingIcon = {
            ShellIcon(
                glyph = ShellGlyph.SEARCH,
                tint = if (focused) EratwInk.zoneWorkshop() else EratwInk.textMuted(),
                modifier = Modifier.padding(start = 8.dp),
            )
        },
        placeholder = {
            Text(
                text = copy.workshopSearchHint,
                color = EratwInk.textMuted(),
                style = ShellType.Body,
                maxLines = 1,
            )
        },
        trailingIcon = clearAction,
        colors = ShellField.outlined(),
        modifier = Modifier
            .fillMaxWidth()
            .shellFocusGlow(accent = EratwInk.zoneWorkshop(), active = focused)
            .onFocusChanged { focused = it.isFocused },
    )
}

/** 框内清空钮：字形收进图标体系（CLOSE），热区撑到 [ShellSpace.TouchMin]，按压叠色与行内控件同源。 */
@Composable
private fun SearchClearAction(
    label: String,
    onClick: () -> Unit,
) {
    val pressSource = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .size(ShellSpace.TouchMin)
            .semantics { contentDescription = label }
            .clickable(interactionSource = pressSource, indication = null, onClick = onClick)
            .background(ShellPress.tint(pressSource, EratwInk.text())),
        contentAlignment = Alignment.Center,
    ) {
        ShellIcon(glyph = ShellGlyph.CLOSE, tint = EratwInk.textMuted(), size = 15.dp)
    }
}

/**
 * 过滤后为空的恢复面：一句「为什么空」+ 把造成空的那一维各自的清除入口。
 *
 * 空态不是终点：玩家刚刚输了一个搜不到的词、或叠了两个互斥的档，下一步就是把它们撤掉。
 * 两枚按钮只在对应维度真的生效时才出现（没词的「清空搜索」是死按钮，M3 反模式）。
 */
@Composable
internal fun WorkshopFilterEmpty(
    state: MarketViewModel.MarketUiState,
    copy: MarketCopy,
    actions: MarketChromeActions,
) {
    val queryActive = state.browseQuery.isNotBlank()
    val filtersActive = state.filterKind != null || state.downloadedOnly || state.favoritesOnly
    Column(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        EratwText(text = emptyFilterText(state, copy), tone = EratwTextTone.NOTE)
        if (queryActive || filtersActive) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (queryActive) {
                    EratwGhostButton(
                        text = copy.workshopClearSearch,
                        onClick = { actions.onBrowseQueryChange("") },
                    )
                }
                if (filtersActive) {
                    EratwGhostButton(
                        text = copy.workshopClearFilters,
                        onClick = {
                            actions.onFilterKind(null)
                            actions.onDownloadedOnly(false)
                            actions.onFavoritesOnly(false)
                        },
                    )
                }
            }
        }
    }
}

/** 排序条：一行可滚的小 chip；排序只改组内顺序，不改 KINDS 组序。 */
@Composable
private fun WorkshopSortRow(
    state: MarketViewModel.MarketUiState,
    copy: MarketCopy,
    actions: MarketChromeActions,
) {
    val scroll = rememberScrollState()
    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(scroll),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EratwText(text = copy.workshopSortLabel, tone = EratwTextTone.MUTED)
            MarketViewModel.MarketBrowseSort.entries.forEach { sort ->
                MarketRowParts.MarketChip(
                    text = when (sort) {
                        MarketViewModel.MarketBrowseSort.DOWNLOADS -> copy.workshopSortDownloads
                        MarketViewModel.MarketBrowseSort.NAME -> copy.workshopSortName
                        MarketViewModel.MarketBrowseSort.SIZE -> copy.workshopSortSize
                    },
                    selected = state.browseSort == sort,
                    onClick = { actions.onBrowseSort(sort) },
                )
            }
        }
        ShellSideFades(
            start = scroll.canScrollBackward,
            end = scroll.canScrollForward,
            color = EratwInk.background(),
        )
    }
}

/** 顶栏副题：包数 / 已装 / 占用一条读完；快照还没回来时退回域说明句（不演假零）。 */
private fun workshopSubtitle(
    state: MarketViewModel.MarketUiState,
    copy: MarketCopy,
): String {
    val snap = state.snapshot ?: return copy.subtitle
    return copy.fill(
        copy.workshopEntrySummaryFormat,
        snap.packs.size,
        state.installedRows.size,
        MarketReadouts.formatBytes(snap.installedBytes),
    )
}

/**
 * 工坊内的三档：浏览 / 我的库 / 发布。
 *
 * 发布档（WORKSHOP-2）从 Dialog 升进来，是因为它和「逛包」是同一件事的两端：作者发的东西
 * 就是玩家在这里逛的东西。宿主没接发布时整格不出现，档位由 [WorkshopPage] 的 `publish` 决定。
 */
private enum class WorkshopTab {
    BROWSE,
    LIBRARY,
    PUBLISH,
    ;

    fun label(copy: MarketCopy): String = when (this) {
        BROWSE -> copy.workshopBrowseTab
        LIBRARY -> copy.workshopLibraryTab
        PUBLISH -> copy.publishButton
    }
}

internal val WORKSHOP_SIDE_PADDING = 12.dp
private val WORKSHOP_TOP_BAR_HEIGHT = 52.dp

/** embedded 页头高度：标签条已在头顶交代「在哪一档」，这里只留标题与读数一气的紧凑高度。 */
private val WORKSHOP_EMBEDDED_BAR_HEIGHT = 44.dp

/** 身份条纵向渐变的下端透明度：上端全色、下端沉入背景，读成金属反光而非贴纸。 */
private const val ZONE_MARK_BOTTOM_ALPHA = 0.62f

/** 内容最大宽度：超过这一档，行卡两侧只剩空白，扫读反而变累。 */
private val WORKSHOP_CONTENT_MAX_WIDTH = 760.dp
