package com.eratw.port.android.market

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eratw.port.android.market.MarketPackBuilder.DraftProblem
import com.eratw.port.android.ui.EratwFilledButton
import com.eratw.port.android.ui.EratwGhostButton
import com.eratw.port.android.ui.EratwInk
import com.eratw.port.android.ui.EratwText
import com.eratw.port.android.ui.EratwTextTone
import com.eratw.port.android.ui.design.ShellMotion
import com.eratw.port.android.ui.design.ShellProgress
import com.eratw.port.android.ui.design.ShellShape
import com.eratw.port.android.ui.design.ShellSpace
import com.eratw.port.android.ui.design.ShellType

/**
 * 发布档的宿主接线包（WORKSHOP-2）。
 *
 * 为什么打包成一个类而不是继续往 [WorkshopPage] 加六个参数：发布是作者面的独立任务，
 * 它的状态（文件集 / 上传回执 / 通道开关 / 预填）与玩家面的 `MarketUiState` 没有一格重叠；
 * 打包后页面只多一个可空参数——`null` 就是「这个宿主没接发布」，档位整格不出现（不演死按钮）。
 */
internal class WorkshopPublishHost(
    val copy: MarketPublishCopy,
    val files: List<MarketPackBuilder.SourceFile>,
    val state: MarketPublishState,
    /** 构建期是否配了发布端点与口令；false = 一键上传不可用（调试包 / 未注入）。 */
    val channelReady: Boolean,
    /** 已有 zip 解包时用来预填（作者从旧包改版发布是最常见的路径）。 */
    val prefill: MarketPackBuilder.Draft?,
    /** 正在读选中的文件：文件卡给进度条与一句实话，选择按钮置灰（防重入读两批）。 */
    val reading: Boolean,
    val actions: MarketPublishActions,
)

/**
 * 发布档的页面级场景：宿主接线 + 表单实例。
 *
 * 表单要跨档位存活（切去「我的库」再切回来不该丢填了一半的元数据），所以它由
 * [WorkshopPage] `remember` 住；**宿主不记住**——它每次重组都是新快照（选文件、上传进度都
 * 换实例），记住它等于把页面钉在打开工坊那一刻（2026-12-04「选完文件没反应」）。
 * 页面正文只认这一个参数，不再各传一份。
 */
internal class WorkshopPublishScene(
    val host: WorkshopPublishHost,
    val form: PublishForm,
)

/**
 * 发布档（作者面）：把原来的 620×720 Dialog 摊成整屏页的第三格。
 *
 * 三条交互口径沿用 Dialog 时代的裁定，只是换了容器：
 * 1. **上传中锁输入、不锁页**：参数会进 `pack.json`，传的过程中还能改会让人以为改了就生效；
 *    所以表单置灰，但底栏留「取消上传」——弱网下几十 MB 可能传几分钟，没有出口等于卡死。
 * 2. **点上传先校验**：判定与 [MarketPackBuilder.build] 同源（[MarketDraftCheck.currentProblem]），
 *    第一条问题钉到对应栏位；与栏无关的问题（空选 / 超限）落在底栏上方。
 * 3. **通道未启用时先说清楚**：底栏直接给 [MarketPublishCopy.offlineNote] 并禁掉上传。
 *
 * 版面为什么是「滚动表单 + 钉底操作条」：横屏可用高只有 320~420dp，整页滚动会让上传按钮
 * 跟着表单一起滚走；按钮是这一档唯一的目的地，必须永远可点。宽屏（≥500dp）下元数据两列并排，
 * 窄屏一列到底——同一个字段组，不是两套表单。
 */
@Composable
internal fun WorkshopPublishTab(
    scene: WorkshopPublishScene,
    modifier: Modifier = Modifier,
) {
    val host = scene.host
    val copy = host.copy
    val busy = host.state is MarketPublishState.Uploading
    // 校验是纯函数且很便宜（几条正则 + 长度），随每次输入重算即可，不需要记住上一次结果。
    val draft = scene.form.toDraft()
    val problem = MarketDraftCheck.currentProblem(draft, host.files)
    // 换了一批文件（prefill 变）就把「试过一次」重置：上一批的未填提示不该跟到新表单上。
    var submitAttempted by remember(host.prefill) { mutableStateOf(false) }
    val fieldError = if (submitAttempted && problem != null) problemText(copy, problem) else null
    // 读取失败只在「一个文件都没进来」时贴到文件卡上：上传失败的 Failed 不该在文件区再喊一遍。
    val readError = (host.state as? MarketPublishState.Failed)
        ?.takeIf { host.files.isEmpty() }
        ?.let { failedText(copy, it.code, it.args, it.message) }

    Column(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = WORKSHOP_SIDE_PADDING),
        ) {
            PublishIntro(host = host)
            Spacer(Modifier.height(14.dp))
            SectionLabel(copy.kindLabel)
            Spacer(Modifier.height(8.dp))
            PublishKindTiles(copy = copy, form = scene.form, busy = busy)
            Spacer(Modifier.height(6.dp))
            EratwText(text = copy.kindHint, tone = EratwTextTone.MUTED)
            Spacer(Modifier.height(14.dp))
            SectionLabel(copy.sectionFiles)
            Spacer(Modifier.height(8.dp))
            PublishFilesSection(
                copy = copy,
                files = host.files,
                busy = busy,
                reading = host.reading,
                readError = readError,
                onPickFiles = host.actions.onPickFiles,
            )
            Spacer(Modifier.height(14.dp))
            SectionLabel(copy.sectionBasics)
            Spacer(Modifier.height(8.dp))
            PublishFieldGrid(
                copy = copy,
                form = scene.form,
                busy = busy,
                fieldError = fieldError,
                errorField = problem?.field,
            )
            PublishResultBlock(copy = copy, state = host.state)
            Spacer(Modifier.height(16.dp))
        }
        PublishDock(
            host = host,
            problem = problem,
            showProblem = submitAttempted,
            onSubmit = {
                if (problem != null) submitAttempted = true else host.actions.onSubmit(draft)
            },
        )
    }
}

/** 页头：标题 + 一句流程说明 + 从旧包改版时的预填提示。 */
@Composable
private fun PublishIntro(host: WorkshopPublishHost) {
    val copy = host.copy
    Spacer(Modifier.height(8.dp))
    EratwText(text = copy.title, tone = EratwTextTone.HEADLINE)
    Spacer(Modifier.height(4.dp))
    EratwText(text = copy.intro, tone = EratwTextTone.NOTE)
    host.prefill?.let { prefill ->
        Spacer(Modifier.height(6.dp))
        EratwText(
            text = copy.fill(copy.prefillNoteFormat, prefill.name),
            tone = EratwTextTone.NOTE,
            colorOverride = EratwInk.accent(),
        )
    }
}

/** 分节标题：一行字 + 一道同色短规，不套卡（M3 反模式：每段都包一张卡）。 */
@Composable
private fun SectionLabel(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(width = 3.dp, height = 12.dp)
                .clip(ShellShape.Chip)
                .background(EratwInk.accent()),
        )
        Spacer(Modifier.size(6.dp))
        Text(text = text, color = EratwInk.text(), style = ShellType.Title)
    }
}

/**
 * 类型选择：2×2 卡格。
 *
 * 卡面默认只写**契约里的原始 kind 值**（`kojo-pack` / `dict-pack` / `template-pack` / `mod-pack`），
 * 与 `pack.json`、索引、台账里的字段值同一串字符。唯一例外 `kojo-pack`：玩家上传物几乎全是它
 * （2026-12-05 主人要求），主行给本地化标签「口上包」，原始机器值降为副行小字——既降低发错
 * 类型的概率，又不让人对不上自己发的包到底是什么。
 *
 * 四档硬编码是刻意的：第五种 kind（[MarketContract.KIND_RESOURCE]）是官方资源包，玩家只能
 * 下载、不能上传，所以这里**永远不摆资源包档**——即使有人构造出资源包草稿，[PublishForm]
 * 也会归一回可上传四项，发布的 kind 闸与 Worker 侧同为四项，三道口一致。
 */
@Composable
private fun PublishKindTiles(copy: MarketPublishCopy, form: PublishForm, busy: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in MarketContract.PUBLISH_KINDS.chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (kind in row) {
                    val label = copy.kindName(kind)
                    KindTile(
                        text = KindTileText(label = label, rawKind = kind.takeIf { it != label }),
                        selected = form.kind == kind,
                        busy = busy,
                        onClick = { form.kind = kind },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** 类型卡的一行字：主标签 + 可选的原始机器值副行（只有 `kojo-pack` 带副行）。 */
private class KindTileText(val label: String, val rawKind: String?)

/**
 * 类型卡：选中态 = 铜金描边 + 淡洗底 + 字形方块转亮，三重信号不只靠颜色（色弱也能看出描边变亮）。
 * 热区整卡可点；上传中禁用（参数会进 pack.json，传中改类型与传中改名字是同一类误解）。
 *
 * 三处颜色（底 / 描边 / 字）走同一条 [ShellMotion.content] 时间轴：选中是「同一张卡换了档」，
 * 不是四张卡里有一张突然被替换。三重信号也不只靠颜色：描边同时由 1dp 加粗到 1.5dp。
 * 语义用 `selectable + RadioButton`：四选一、读屏念得出当前项。
 */
@Composable
private fun KindTile(
    text: KindTileText,
    selected: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ink = kindTilePalette(selected)
    Row(
        modifier = modifier
            // 四张卡同高：kojo 卡多一行机器值，若让它单独变高，2×2 网格的基线就歪了。
            .heightIn(min = 62.dp)
            .clip(ShellShape.Inset)
            .background(ink.fill)
            .border(if (selected) 1.5.dp else 1.dp, ink.border, ShellShape.Inset)
            .selectable(
                selected = selected,
                enabled = !busy,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Text(
                text = text.label,
                color = ink.labelInk,
                style = ShellType.Title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (text.rawKind != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = text.rawKind,
                    color = ink.labelInk.copy(alpha = 0.62f),
                    style = ShellType.Label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 类型卡的选中调色板：三处颜色一起算，布局里只按角色取，不再散落三条 `animateColorAsState`。 */
private class KindTilePalette(
    val fill: Color,
    val border: Color,
    val labelInk: Color,
)

@Composable
private fun kindTilePalette(selected: Boolean): KindTilePalette {
    val border by animateColorAsState(
        targetValue = if (selected) EratwInk.zoneWorkshop() else EratwInk.border(),
        animationSpec = ShellMotion.content(),
        label = "publish-kind-border",
    )
    val fill by animateColorAsState(
        targetValue = if (selected) EratwInk.panelAlt() else EratwInk.panel(),
        animationSpec = ShellMotion.content(),
        label = "publish-kind-fill",
    )
    val labelInk by animateColorAsState(
        targetValue = if (selected) EratwInk.text() else EratwInk.textMuted(),
        animationSpec = ShellMotion.content(),
        label = "publish-kind-label",
    )
    return KindTilePalette(
        fill = fill,
        border = border,
        labelInk = labelInk,
    )
}

/**
 * 文件区：空选给一句实话 + 主按钮；有选给内嵌清单 + 「重新选择」。
 *
 * [readError] = 上一批没读进来的人话（空选 + 读取失败时才有值）。放在这里而不是只留在页尾
 * 回执块：作者刚在系统选择器里点了「确定」，目光还在这张卡上，隔着一整屏表单的底部报错
 * 等于没报（选完 zip 却「什么反应都没有」正是这么来的）。
 */
@Composable
private fun PublishFilesSection(
    copy: MarketPublishCopy,
    files: List<MarketPackBuilder.SourceFile>,
    busy: Boolean,
    reading: Boolean,
    readError: String?,
    onPickFiles: () -> Unit,
) {
    if (files.isEmpty()) {
        InsetPanel {
            // 读取中压过「还没选」：这一句是玩家按下确定之后唯一能看见的进展。
            EratwText(
                text = if (reading) copy.readingFiles else copy.noFiles,
                tone = if (reading) EratwTextTone.NOTE else EratwTextTone.MUTED,
            )
            if (reading) {
                Spacer(Modifier.height(8.dp))
                ShellProgress(accent = EratwInk.accent(), progress = null)
            }
            readError?.let { problem ->
                Spacer(Modifier.height(6.dp))
                EratwText(
                    text = problem,
                    tone = EratwTextTone.NOTE,
                    colorOverride = EratwInk.warn(),
                )
            }
            Spacer(Modifier.height(8.dp))
            EratwFilledButton(text = copy.pickFiles, onClick = onPickFiles, enabled = !busy && !reading)
        }
    } else {
        PublishFilesBlock(copy = copy, files = files)
        Spacer(Modifier.height(8.dp))
        EratwGhostButton(text = copy.rescanFiles, onClick = onPickFiles, enabled = !busy)
    }
}

/**
 * 钉底操作条：问题行 + 主行动。上传中主钮置灰并给「取消上传」；完成后主钮换成「在浏览器查看」。
 * 这一条永远可见——表单再长，目的地也不会被滚走。
 */
@Composable
private fun PublishDock(
    host: WorkshopPublishHost,
    problem: DraftProblem?,
    showProblem: Boolean,
    onSubmit: () -> Unit,
) {
    val copy = host.copy
    val state = host.state
    val actions = host.actions
    // 通道未启用 > 与栏无关的问题（空选 / 重复文件 / 总量超限）。栏位问题已经钉在栏下，
    // 这里再喊一遍就是重复噪音。
    val gate = when {
        !host.channelReady -> copy.offlineNote
        showProblem && problem != null && problem.field == null -> problemText(copy, problem)
        else -> null
    }
    MarketHairline()
    Column(modifier = Modifier.padding(horizontal = WORKSHOP_SIDE_PADDING, vertical = 8.dp)) {
        // 上传进度在钉底条上再给一条：表单很长，玩家按下上传时进度带可能在屏幕外；底栏是
        // 这一次任务的出口，必须始终答得出「在传 / 传了多少」。字节段给确定比例，打包 / 取消
        // 中（totalBytes 缺席）给扫描带——与表单里的回执同一口径，不编百分比。
        if (state is MarketPublishState.Uploading) {
            val ratio = if (state.totalBytes > 0 && state.sentBytes >= 0) {
                (state.sentBytes.toFloat() / state.totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                null
            }
            ShellProgress(accent = EratwInk.accent(), progress = ratio)
            Spacer(Modifier.height(8.dp))
        }
        if (gate != null) {
            EratwText(text = gate, tone = EratwTextTone.NOTE, colorOverride = EratwInk.warn())
            Spacer(Modifier.height(6.dp))
        }
        when (state) {
            is MarketPublishState.Uploading -> Row(verticalAlignment = Alignment.CenterVertically) {
                EratwGhostButton(text = copy.cancelUpload, onClick = actions.onCancelUpload)
                Spacer(Modifier.weight(1f))
                EratwFilledButton(text = copy.uploading, onClick = {}, enabled = false)
            }
            is MarketPublishState.Done -> Row(verticalAlignment = Alignment.CenterVertically) {
                EratwFilledButton(
                    text = copy.openPr,
                    onClick = { actions.onOpenPr(state.prUrl) },
                )
                Spacer(Modifier.weight(1f))
            }
            else -> Row(verticalAlignment = Alignment.CenterVertically) {
                EratwFilledButton(
                    text = copy.submit,
                    onClick = onSubmit,
                    enabled = host.files.isNotEmpty() && host.channelReady,
                )
                Spacer(Modifier.weight(1f))
            }
        }
    }
}

