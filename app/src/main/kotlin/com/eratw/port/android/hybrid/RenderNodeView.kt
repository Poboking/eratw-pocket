package com.eratw.port.android.hybrid

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.eratw.port.platform.image.ThumbKey
import com.kotera.port.render.api.RenderEmphasis
import com.kotera.port.render.api.RenderNode
import com.kotera.port.render.api.RenderNodeValidator
import com.kotera.port.render.api.RenderTokenSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 声明式节点树的**唯一**绘制入口（v25 渲染开放面，HYBRID-OPEN-W4A）。
 *
 * 设计口径：
 * 1. RenderNode 是作者面的闭集（7 种原语），本文件把每一种映射到壳层既有组件与令牌；
 *    宿主不认识包，也不认识「美化包」这一概念。
 * 2. **禁止裸色与裸字号**：颜色 / 字号 / 间距 / 圆角一律经 [DeclarativeSkin] 从壳层令牌取，
 *    本文件不出现任何字面色值与字号。新增绘制分支时必须先加令牌映射，不许在调用点写字面量。
 * 3. 结构合法性由 RenderNodeValidator 在进入槽位前复核（深度 / 节点数 / 文本长度 / key 唯一）；
 *    本文件因此不做二次防御，只保证「绘制不出来时不抛」（按钮回调仍然是唯一副作用）。
 * 4. 与既有 5 种内置载荷并行：内置接管面继续走 HybridPilotFragments，本入口只服务
 *    [HybridFragmentPayload.Declarative]。
 * 5. 图片槽（[RenderNode.ImageSlot]）只认**整图资源名**：`name` 必须是 GameImageFiles 能按名
 *    定位到的单张图片。**CSV 工作表子区域不支持**——子区域要按裁切矩形从原表里切，而缩略图解码器
 *    只有文件级采样，对它返回 null，本入口一律 altText 占位（不猜测、不返回错图、不回退整图解码）。
 *
 * 线程口径：Compose 重组在 UI 线程；本文件不读偏好表、不自己起线程、不做文件 IO。缩略图解码统一
 * 走 SpriteThumbCache 的后台 worker：命中直接画内存位图，未命中只登记请求并画 altText 占位，
 * 解码完成经监听回调**切回主线程**引发一次重组。
 *
 * @param root 校验过的节点树根
 * @param tokens 本包语义令牌（null = 缺省档）
 * @param onSubmit 按钮提交回调（走壳层同一条提交链）
 * @param modifier 外层约束（由覆盖层槽位给）
 */
@Composable
fun RenderNodeView(
    root: RenderNode,
    tokens: RenderTokenSet? = null,
    onSubmit: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val skin = declarativeSkin(tokens)
    Box(modifier = modifier) {
        RenderNodeContent(root, skin, onSubmit)
    }
}

/** 递归绘制一个节点；节点闭集之外的实现由 sealed 编译期穷尽。 */
@Composable
private fun RenderNodeContent(node: RenderNode, skin: DeclarativeSkin, onSubmit: (String) -> Unit) {
    when (node) {
        is RenderNode.Row -> RowNode(node, skin, onSubmit)
        is RenderNode.Column -> ColumnNode(node, skin, onSubmit)
        is RenderNode.Text -> TextNode(node, skin)
        is RenderNode.Gauge -> GaugeView(node, skin)
        is RenderNode.Button -> ButtonNode(node, skin, onSubmit)
        is RenderNode.Badge -> BadgeNode(node, skin)
        is RenderNode.ImageSlot -> ImageSlotView(node, skin)
    }
}

@Composable
private fun RowNode(node: RenderNode.Row, skin: DeclarativeSkin, onSubmit: (String) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(skin.gap * node.gapUnit),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (child in node.children) RenderNodeContent(child, skin, onSubmit)
    }
}

@Composable
private fun ColumnNode(node: RenderNode.Column, skin: DeclarativeSkin, onSubmit: (String) -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(skin.gap * node.gapUnit),
    ) {
        for (child in node.children) RenderNodeContent(child, skin, onSubmit)
    }
}

@Composable
private fun TextNode(node: RenderNode.Text, skin: DeclarativeSkin) {
    val muted = node.emphasis == RenderEmphasis.CAPTION || node.emphasis == RenderEmphasis.LABEL
    Text(
        text = node.text,
        color = if (muted) skin.muted else skin.text,
        style = typed(skin, node.emphasis),
        // 与 RenderNodeValidator.MAX_TEXT_LINES 同源：Compose 的 maxLines 必须为正，
        // 校验器已拒载越界树，这里再夹一次防「未经校验的代码树」直接进渲染（R11）。
        maxLines = node.maxLines.coerceIn(1, RenderNodeValidator.MAX_TEXT_LINES),
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(vertical = TextRowPadding),
    )
}

@Composable
private fun ButtonNode(node: RenderNode.Button, skin: DeclarativeSkin, onSubmit: (String) -> Unit) {
    Button(
        onClick = { onSubmit(node.submitValue) },
        shape = RoundedCornerShape(skin.radius),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (node.primary) skin.accent else skin.surface,
            contentColor = if (node.primary) skin.shell.colors.surfaceAlt else skin.text,
        ),
        contentPadding = PaddingValues(horizontal = skin.space, vertical = ButtonVerticalPadding),
    ) {
        Text(text = node.label, style = typed(skin, RenderEmphasis.LABEL), maxLines = 1)
    }
}

@Composable
private fun BadgeNode(node: RenderNode.Badge, skin: DeclarativeSkin) {
    val detail = node.detail
    Text(
        text = if (detail.isEmpty()) node.label else node.label + " " + detail,
        color = skin.accent,
        style = typed(skin, RenderEmphasis.LABEL),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(RoundedCornerShape(skin.radius))
            .background(skin.shell.wash(skin.accent))
            .padding(horizontal = BadgeHorizontalPadding, vertical = BadgeVerticalPadding),
    )
}

/**
 * 图片槽：命中缩略图就画位图，未命中画既有占位（背景 + 边框 + altText 语义）。
 *
 * LOD 目标边长按当前 density **一次换算**（remember 住 [LocalDensity]，不逐帧重算）：同一槽位
 * 每帧换一个 px 值会把缓存打出互不命中的条目，屏上表现为忽明忽暗。
 *
 * 组装契约（[SpriteThumbCache]）：[SpriteThumbCache.get] 命中即返、未命中只入队并返 null，
 * 所以本函数在 UI 线上零文件 IO。两条监听（解码完成 / 逐出）都在 worker 线程回调，必须
 * scope.launch(Dispatchers.Main) 切回主线程才能置状态：
 * - **解码完成** → 翻一次 tick，重组时重新 get（命中即画）；
 * - **逐出**（含 trimCaches 一次清空） → 也翻一次 tick，让重组落在 1 s 回收宽限之内：重组时
 *   get 未命中 ⇒ 返 null 画 altText 并重新入队解码，绝不会把已回收的位图交给 Canvas 重绘。
 * 没有 cache（壳层没接这一路）、资源名为空、解码失败（含 1s 失败负缓存期）一律 altText
 * 占位，**不回退整图解码、不在 UI 线程解码**。
 */
@Composable
private fun ImageSlotView(node: RenderNode.ImageSlot, skin: DeclarativeSkin) {
    val density = LocalDensity.current
    val maxSidePx = remember(density, node.maxSideDp) {
        with(density) { node.maxSideDp.dp.roundToPx() }
    }
    val resource = node.name
    // 不 remember：自动化装配可能晚于首帧（holder 由会话开启时安装），记住 null 会让已上屏的槽位
    // 再也接不上缓存。currentOrCreate 稳态只是一次 volatile 读，每次组合调它不比 remember 贵。
    val cache = SpriteThumbCacheHolder.currentOrCreate()
    var decodeTick by remember { mutableIntStateOf(0) }
    // 读值挂在 tick 上：解码回调只翻一次 tick，重组时重新取（此时命中），未命中期间不重复入队。
    val bitmap = remember(decodeTick, cache, resource, maxSidePx) {
        if (cache == null || resource.isEmpty() || maxSidePx <= 0) {
            null
        } else {
            cache.get(resource, maxSidePx)
        }
    }
    val scope = rememberCoroutineScope()
    DisposableEffect(cache, resource, maxSidePx) {
        // 同一个「键匹配」回调挂两条通道：解码完成 → 手上没有位图，该取一次；
        // 逐出（含 trimCaches 一次性清空） → 手上的位图即将被回收，必须重新取。
        val onKeyEvent: (ThumbKey) -> Unit = { key ->
            if (key.resource == resource && key.maxSidePx == maxSidePx) {
                // 两条回调都在 worker 线程：必须切主线程再置状态（Compose 状态只许 UI 线程写）。
                scope.launch(Dispatchers.Main) { decodeTick++ }
            }
        }
        // 逐出通知是「还没 recycle、但已经在 1 s 宽限队列里」的那一刻发出的，所以本回调保证
        // 重组落在回收之前：重组时 get 未命中 ⇒ 返 null 画 altText 并重新入队解码，绝不会
        // 把已回收的位图交给 Canvas 重绘（绘制分支另有 !bitmap.isRecycled 兜底）。
        val removeDecoded = cache?.addDecodeListener(onKeyEvent)
        val removeEvicted = cache?.addEvictListener(onKeyEvent)
        onDispose {
            removeDecoded?.invoke()
            removeEvicted?.invoke()
        }
    }
    Box(
        modifier = Modifier
            .size(node.maxSideDp.dp)
            .clip(RoundedCornerShape(skin.radius))
            .background(skin.surface)
            .border(HairlineWidth, skin.border, RoundedCornerShape(skin.radius))
            .semantics { contentDescription = node.altText },
    ) {
        // isRecycled 兜底：缓存逐出走 1 s 宽限后交给 recycler，若某次重组恰好落在宽限之后，
        // 手上前一刻拿到的位图可能已经回收；直接交给 Canvas 会抛「recycled bitmap」。
        if (bitmap != null && !bitmap.isRecycled) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** 仪表条：标签 + 读数 + 细比例条（比例条颜色取本包 accent，轨道取壳层面板色）。 */
@Composable
private fun GaugeView(node: RenderNode.Gauge, skin: DeclarativeSkin) {
    val ratio = if (node.max > 0) {
        (node.current.toFloat() / node.max.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(GaugeRowGap),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = node.label, color = skin.muted, style = typed(skin, RenderEmphasis.LABEL), maxLines = 1)
            Text(
                text = node.current.toString() + "/" + node.max,
                color = skin.text,
                style = typed(skin, RenderEmphasis.LABEL),
                maxLines = 1,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(GaugeBarHeight)
                .clip(RoundedCornerShape(skin.shell.shape.barRadius))
                .background(skin.shell.colors.surface),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(ratio)
                    .fillMaxHeight()
                    .background(skin.accent),
            )
        }
    }
}
