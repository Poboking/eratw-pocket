package com.eratw.port.android.market

import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import com.eratw.port.android.BitmapFactoryModUiImageDecoder
import com.eratw.port.android.MAX_MOD_UI_IMAGE_BYTES
import com.eratw.port.android.ModUiImageDecoder
import com.eratw.port.android.ModUiImageFailure
import com.eratw.port.android.looksLikeSupportedImageContainer
import com.eratw.port.android.ui.EratwInk
import com.eratw.port.android.ui.EratwText
import com.eratw.port.android.ui.EratwTextTone
import com.eratw.port.android.ui.design.ShellMotion
import com.kotera.port.platform.net.HttpsRedirects
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * E1 市场封面的**取字节 / 解码 / 缓存 / 渲染**（玩家面真接线，2026-11-30）。
 *
 * 改前：`MarketCoverBox`（`MarketUi.kt:782`）只摆一个同形占位框，`coverUrl` 到了渲染层就断掉
 * （KDoc 自认「本仓无远程图片加载器」）。改后：判据仍是 [MarketCover.decision]（只放行 http(s)），
 * 通过后真的去取字节、解码、上 `Image`；任何一步失败都回落到原占位框。
 *
 * ## 为什么**不**引图片库（选型理由，阿尼要求一句）
 *
 * 仓里已有可注入解码器 `ModUiImage`（`BitmapFactoryModUiImageDecoder` + 容器白名单
 * `looksLikeSupportedImageContainer` + 单文件上限 `MAX_MOD_UI_IMAGE_BYTES`），本文件只补「远程
 * 取字节 + 小缓存」两件，**dex 增量 0、许可证增量 0、离线可构建**。Coil 一类库会带 ~2 MB 依赖
 * 与自有缓存/线程池，而这里要的只是「一张 52dp 缩略图，失败就占位」。
 *
 * ## 失效面（每一条都只降级，不抛到 Compose 主线程）
 *
 * - URL 不是 http(s) / 空 ⇒ 不取（判据在 [MarketCover.decision]，本文件只兜第二道）；
 * - 连接失败 / 超时 / 非 200 / 少读 ⇒ [ModUiImageFailure.MISSING]；
 * - 字节超 [MAX_COVER_BYTES]（与资源面单文件同源）⇒ [ModUiImageFailure.TOO_LARGE]，**边读边数**，
 *   不把超大响应整份读进堆；
 * - 容器魔数不在 PNG/JPEG/WebP 白名单 ⇒ [ModUiImageFailure.UNSUPPORTED_FORMAT]；
 * - 解码抛 `OutOfMemoryError` ⇒ [ModUiImageFailure.OUT_OF_MEMORY]；其余异常/返回 null
 *   ⇒ [ModUiImageFailure.DECODE_FAILED]。
 *
 * 网络与解码都在 IO 线程（`LaunchedEffect` + `withContext`），主线程只拿结果。
 */

/** 封面字节上限：与资源面单文件上限同源（同一张缩略图，凭什么两张尺子）。 */
internal val MAX_COVER_BYTES: Int = MAX_MOD_UI_IMAGE_BYTES

/** 连接/读取超时：市场封面试不到就让位，不许拖住卡片的第一次上屏。 */
internal const val COVER_TIMEOUT_MS: Int = 5_000

/** 内存缓存容量（张）：一屏可见约十来张，留一屏的量就够，切回来不重新下载。 */
internal const val COVER_CACHE_CAPACITY: Int = 16

/** 封面字节口径（纯函数，JVM 可测）：能不能取、取多少停手。 */
internal object MarketCoverFetch {

    /** 只认 http(s)：`file://` / 相对路径 / 空串一律不取（防 FileUriExposed 与崩溃）。 */
    fun isFetchable(url: String): Boolean {
        val trimmed = url.trim()
        val scheme = if (trimmed.isEmpty()) {
            null
        } else {
            runCatching { URI(trimmed).scheme?.lowercase() }.getOrNull()
        }
        return scheme == "http" || scheme == "https"
    }

    /**
     * 有界读取：超过 [maxBytes] 立刻返回 null（**不读完**），避免超大响应把堆打满。
     *
     * 返回 null 与「读失败」同一条降级路径——封面拿不到就占位，不上屏错误文案。
     */
    fun readBounded(stream: InputStream, maxBytes: Int = MAX_COVER_BYTES): ByteArray? {
        val out = ByteArrayOutputStream(minOf(maxBytes, READ_CHUNK_BYTES))
        val buffer = ByteArray(READ_CHUNK_BYTES)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buffer, 0, read)
        }
        return if (total == 0) ByteArray(0) else out.toByteArray()
    }

    /**
     * 真取一次封面字节（IO 线程调用）。`null` = 拿不到（任何原因），调用方一律占位。
     *
     * 不记日志：封面的成败是玩家面噪声，失败原因由 [MarketCoverImage] 的降级状态体现。
     */
    fun fetch(url: String, timeoutMs: Int = COVER_TIMEOUT_MS): ByteArray? {
        if (!isFetchable(url)) return null
        return runCatching {
            // 逐跳重定向核复用 mod-runtime 唯一实现 HttpsRedirects（F-H-02）：每一跳发请求前过
            // https 闸、跳数封顶，不再交给 HttpURLConnection 自动跟跳（中间明文跳不经过闸）。
            val terminal = HttpsRedirects.follow(
                startUrl = url.trim(),
                open = { u -> u.openConnection() as HttpURLConnection },
                configure = { conn ->
                    conn.connectTimeout = timeoutMs
                    conn.readTimeout = timeoutMs
                    conn.requestMethod = "GET"
                    // 市场封面是公开图片，不带任何身份；UA 标明来源便于端点侧统计。
                    conn.setRequestProperty("User-Agent", COVER_USER_AGENT)
                },
            )
            try {
                if (terminal.status != HttpURLConnection.HTTP_OK) return@runCatching null
                terminal.conn.inputStream.use { readBounded(it) }
            } finally {
                terminal.conn.disconnect()
            }
        }.getOrNull()
    }

    private const val READ_CHUNK_BYTES: Int = 16 * 1024
    private const val COVER_USER_AGENT: String = "eratw-android-cover/1"
}

/** 解码结论：要么可上 `Image`，要么回落到调用方给的占位。 */
internal sealed interface MarketCoverDecode<out B> {
    data class Ready<B>(val image: B) : MarketCoverDecode<B>

    /** 降级理由只进日志/诊断，不上玩家面。 */
    data class Placeholder(val reason: ModUiImageFailure) : MarketCoverDecode<Nothing>
}

/**
 * 字节 → 图：守卫顺序与 `ModUiImageLoader` 逐条同形（同一个上限、同一个容器白名单、同样把
 * `OutOfMemoryError` 当降级），只是形参是 URL 场景而不是 `ModUiElement.Image`。
 *
 * 泛型 [B] 是为了 JVM 单测：`app` 单测环境没有 Robolectric，`Bitmap` 不可实例化。
 */
internal fun <B> decodeCoverBytes(
    bytes: ByteArray?,
    decoder: ModUiImageDecoder<B>,
    maxBytes: Int = MAX_COVER_BYTES,
): MarketCoverDecode<B> {
    val reason = when {
        bytes == null -> ModUiImageFailure.MISSING
        bytes.isEmpty() -> ModUiImageFailure.EMPTY
        bytes.size > maxBytes -> ModUiImageFailure.TOO_LARGE
        !looksLikeSupportedImageContainer(bytes) -> ModUiImageFailure.UNSUPPORTED_FORMAT
        else -> null
    }
    if (reason != null) return MarketCoverDecode.Placeholder(reason)
    val decoded = runCatching { decoder.decode(bytes!!, maxSidePx = null) }
    return decoded.fold(
        onSuccess = { image ->
            if (image == null) {
                MarketCoverDecode.Placeholder(ModUiImageFailure.DECODE_FAILED)
            } else {
                MarketCoverDecode.Ready(image)
            }
        },
        onFailure = { failure ->
            val kind = if (failure is OutOfMemoryError) {
                ModUiImageFailure.OUT_OF_MEMORY
            } else {
                ModUiImageFailure.DECODE_FAILED
            }
            MarketCoverDecode.Placeholder(kind)
        },
    )
}

/** 封面内存缓存（LRU）：键 = 原样 url，值 = 已解码的图。容量小、只活一个进程。 */
internal class MarketCoverCache<V : Any>(private val capacity: Int = COVER_CACHE_CAPACITY) {

    init {
        require(capacity > 0) { "封面缓存容量必须为正：$capacity" }
    }

    private val entries = object : LinkedHashMap<String, V>(capacity, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?): Boolean =
            size > capacity
    }

    fun get(url: String): V? = entries[url]

    fun put(url: String, value: V) {
        entries[url] = value
    }

    /** 当前条目数（测试用）。 */
    internal fun size(): Int = entries.size

    private companion object {
        const val LOAD_FACTOR: Float = 0.75f
    }
}

/** 渲染态：加载中与失败都走同一块占位（避免布局跳动，也不闪错误）。 */
internal sealed interface MarketCoverRenderState<out B> {
    data object Loading : MarketCoverRenderState<Nothing>
    data class Ready<B>(val image: B) : MarketCoverRenderState<B>
    data class Failed(val reason: ModUiImageFailure) : MarketCoverRenderState<Nothing>
}

/** 进程级封面缓存（生产用；单测不碰这个实例）。 */
private val marketCoverCache: MarketCoverCache<Bitmap> = MarketCoverCache()

/**
 * 市场封面位（E1 真接线）：`url` 已过 [MarketCover.decision]，这里取字节 → 解码 → 上 `Image`。
 *
 * 任何失败都调用 [fallback]（调用方摆原占位框），绝不把异常抛回 Compose。
 *
 * 图上屏用一档淡入盖在占位框上：字节回来前玩家已经盯着首字占位，直接硬切会让整行「闪一下」；
 * 占位留到图完全显出来才被覆盖（同一坐标，无位移）。时长走 [ShellMotion.content]，关掉系统
 * 动画时直接落到终态，占位仍在（静态态不依赖动效也读得懂）。
 *
 * @param url 已判可取的 http(s) 地址（[MarketCover.Decision.Render] 的 payload）
 * @param height 封面高度（调用方给，与卡内布局同源）
 * @param fallback 占位渲染（失败 / 加载中都走它）
 */
@Composable
internal fun MarketCoverImage(
    url: String,
    height: Dp,
    fallback: @Composable () -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    contentScale: ContentScale = ContentScale.Crop,
) {
    var state by remember(url) {
        val cached = marketCoverCache.get(url)
        mutableStateOf<MarketCoverRenderState<Bitmap>>(
            if (cached != null) MarketCoverRenderState.Ready(cached) else MarketCoverRenderState.Loading,
        )
    }
    LaunchedEffect(url) {
        if (state is MarketCoverRenderState.Ready) return@LaunchedEffect
        val bytes = withContext(Dispatchers.IO) { MarketCoverFetch.fetch(url) }
        val decoded = withContext(Dispatchers.Default) {
            decodeCoverBytes(bytes, BitmapFactoryModUiImageDecoder)
        }
        state = when (decoded) {
            is MarketCoverDecode.Ready -> {
                marketCoverCache.put(url, decoded.image)
                MarketCoverRenderState.Ready(decoded.image)
            }
            is MarketCoverDecode.Placeholder -> MarketCoverRenderState.Failed(decoded.reason)
        }
    }
    val ready = state as? MarketCoverRenderState.Ready
    val imageAlpha by animateFloatAsState(
        targetValue = if (ready != null) 1f else 0f,
        animationSpec = ShellMotion.content(),
        label = "market-cover-alpha",
    )
    Box(modifier = modifier.height(height)) {
        fallback()
        if (ready != null) {
            Image(
                bitmap = ready.image.asImageBitmap(),
                contentDescription = null,
                contentScale = contentScale,
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = imageAlpha }
                    .background(EratwInk.raised()),
            )
        }
    }
}
