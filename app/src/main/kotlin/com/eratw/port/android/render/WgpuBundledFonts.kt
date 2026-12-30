package com.eratw.port.android.render

import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import com.kotera.port.render.wgpu.WgpuRenderer
import java.io.IOException

/**
 * 随包字体 → Android wgpu 会话的**唯一注册口**（CONTRACT-CONVERGE-S4 §9 裁决 3 / P4-6 前置）。
 *
 * ## 为什么必须注册
 *
 * Rust 文本引擎（`crates/canvas/src/text_engine`）**不扫系统字体**：`fontdb::Database::new()`
 * 是空库，且 `layout()` 在没有注册任何字体时直接 `Err("文本引擎没有注册缺省字体")` 而 fail-closed。
 * 也就是说「一句都没注册」不是「字丑一点」，而是**整屏没有文字**——Android 侧在本次改动之前
 * 就是这个状态（桌面有 `DesktopWgpuWindow.registerBundledFonts`，Android 没有对应口子）。
 *
 * ## 三款字体的分工（与桌面逐项同源，不许各写一份）
 *
 * | 家族名（= FrameIR `GlyphKey.fontName` 的原文） | APK assets 路径 | 职责 |
 * |---|---|---|
 * | `Saitamaar` | `fonts/eratw-aa-subset.ttf` | 字符画/AA；**注册顺序第一** ⇒ 原生 `default_font` |
 * | `MS Gothic` | `fonts/eratw-gothic-subset.ttf` | 日文正文与 CJK 兜底（cosmic-text 的 sans/serif/mono 都指向它） |
 * | `Noto Sans SC` | `fonts/eratw-han-subset.otf` | 中文翻译用字（前两款 cmap 的补集） |
 *
 * 家族名不是随便起的：Rust 侧 `register_font(family, bytes)` 用 `frame_ir::font_id(family)`
 * 算 id，而帧里带的就是**排版期那个族名**的哈希 ⇒ 名字必须与 `GlyphKey.fontName` 逐字一致，
 * 改一个字就等于换了一个「找不到的字体」（于是全部退到 `default_font`，AA 之外的正文静默变丑）。
 * 桌面 `registerBundledFonts`（`DesktopWgpuWindow.kt:212-223`）用的是同一组串，这里是它的 Android 孪生。
 *
 * ## 失败口径：响亮 ≠ 抛异常
 *
 * 缺 assets / 原生拒收都**不抛**（一条注册把整个 wgpu 会话打死是最坏的降级方式），但必须
 * ① 每条写 `Log.e`（含家族名、路径、字节数、原生 lastError）② 落成 [WgpuFontReport] 交给
 * `WgpuRenderDiag` 的只读诊断（真机上一条命令就能读到「哪一款没注册上」）——
 * 「静默吞掉」正是本波要修的那个失效模式。
 */
object WgpuBundledFonts {

    private const val TAG = "EratwWgpuFonts"

    /** 最小可用字节数：LFS 指针文本约 132 B，正常子集都是几百 KB。低于它就是没 smudge。 */
    internal const val MIN_PLAUSIBLE_BYTES: Int = 64 * 1024

    /**
     * 登记表（顺序即注册顺序，与旧渲染层 [com.kotera.port.render.font.BundledFontFamilies] 九族对齐）：
     * `Sarasa Mono SC` 在首位是因为 Rust 把第一个成功注册的族当 `default_font`，旧渲染层缺省族也是
     * Sarasa；`Unifont` 紧随其后，让 cosmic-text 缺字回退先落到全码位兜底再问其它展示族，
     * 等价于旧 `GlyphFallback.chainFor` 的「请求族 → Sarasa → Unifont」。
     * 路径是 `render/src/jvmMain/resources/fonts` 的 9 个随包子集（`:render-canvas` 同步进 assets）。
     */
    val ENTRIES: List<WgpuBundledFont> = listOf(
        WgpuBundledFont("Sarasa Mono SC", "fonts/sarasa-mono-sc-subset.ttf"),
        WgpuBundledFont("Unifont", "fonts/unifont-subset.ttf"),
        WgpuBundledFont("Eratw WenKai Mono", "fonts/lxgw-wenkai-mono-subset.ttf"),
        WgpuBundledFont("Maple Mono CN", "fonts/maple-mono-cn-subset.ttf"),
        WgpuBundledFont("Eratw Xiaolai Mono", "fonts/xiaolai-mono-subset.ttf"),
        WgpuBundledFont("Saitamaar", "fonts/saitamaar-subset.ttf"),
        WgpuBundledFont("MisakiGothic", "fonts/misaki-gothic.ttf"),
        WgpuBundledFont("Fusion Pixel 12px", "fonts/fusion-pixel-12px-subset.ttf"),
        WgpuBundledFont("Ark Pixel 12px", "fonts/ark-pixel-12px-subset.ttf"),
    )

    /**
     * 把 [ENTRIES] 全部注册进 [renderer] 的当前会话，返回逐条结果。
     *
     * 调用时机有硬约束：**必须在 `attach` 成功之后、任何一帧 `submit` 之前**
     * （`WgpuRenderer.registerFont` 走 `handle.borrow`，未就绪时恒返回 `-1`；
     * 而 attach 会换新句柄并重建原生会话，所以 Surface 重建后要**重新注册**）。
     * Android 侧的落点是 `WgpuSurfaceView.onRendererReady`——它由 attach 成功那一刻回调。
     *
     * @param read 按 assets 相对路径取字节；读不到返回 `null`（**不抛**）
     * @param log 日志口：`(是否成功, 一行文本)`。缺省走 `android.util.Log`；JVM 单测里
     *   `android.util.Log` 是 not-mocked 桩（一调就抛 `RuntimeException`），
     *   与 `RenderDiagChannel.installProbeForTest` 同一套注入纪律，注册语义才能脱离 Android 跑。
     */
    fun register(
        renderer: WgpuRenderer,
        read: (String) -> ByteArray?,
        log: (Boolean, String) -> Unit = { ok, message ->
            if (ok) Log.i(TAG, message) else Log.e(TAG, message)
        },
    ): WgpuFontReport {
        if (!renderer.isReady) {
            // 未 attach：`registerFont` 走句柄必然拿不到会话。这里显式成一条「时序错了」的读数，
            // 而不是让每一条都报「原生拒收」——后者会把人引去查字体，实际是时序问题。
            val entries = ENTRIES.map {
                WgpuFontEntry(it.family, it.asset, 0, FAILED, "会话未就绪（registerFont 必须在 attach 之后）")
            }
            val report = WgpuFontReport(entries)
            log(false, "随包字体注册被跳过：${report.failure}")
            return report
        }
        val entries = ArrayList<WgpuFontEntry>(ENTRIES.size)
        for (font in ENTRIES) {
            val bytes = runCatching { read(font.asset) }.getOrNull()
            if (bytes == null) {
                entries += WgpuFontEntry(font.family, font.asset, 0, FAILED, "assets 缺失或读取失败")
                continue
            }
            if (bytes.size < MIN_PLAUSIBLE_BYTES) {
                // LFS 指针（~132 B）就落这一格：编译期一声不响，运行期整屏方框，历史上真踩过。
                entries += WgpuFontEntry(
                    font.family, font.asset, bytes.size, FAILED,
                    "字节数 ${bytes.size} 低于 ${MIN_PLAUSIBLE_BYTES}（LFS 指针未 smudge？）",
                )
                continue
            }
            val fontId = renderer.registerFont(font.family, bytes)
            entries += if (fontId >= 0) {
                WgpuFontEntry(font.family, font.asset, bytes.size, fontId, "")
            } else {
                WgpuFontEntry(
                    font.family, font.asset, bytes.size, fontId,
                    "原生拒收（lastError=${renderer.diagnostics.lastError().ifEmpty { "无" }}）",
                )
            }
        }
        val report = WgpuFontReport(entries)
        log(report.ok, if (report.ok) "随包字体已注册（${report.summaryLine()}）" else "随包字体注册不完整：${report.failure}")
        return report
    }

    /** 原生侧「注册失败」的返回码（`WgpuRenderer.registerFont` 的 KDoc：`>= 0` 才是 font_id）。 */
    internal const val FAILED: Int = -1
}

/** 一条随包字体登记：家族名（FrameIR 侧原文）+ APK assets 相对路径。 */
class WgpuBundledFont(val family: String, val asset: String)

/**
 * 一条注册结果。
 *
 * @param bytes 读到的字节数（缺失时为 0）
 * @param fontId 原生返回的 font_id；`-1` = 未注册上
 * @param reason 失败原因（成功时为空串）
 */
class WgpuFontEntry(
    val family: String,
    val asset: String,
    val bytes: Int,
    val fontId: Int,
    val reason: String,
) {
    val ok: Boolean get() = fontId >= 0
}

/**
 * 一次注册的全部结果（日志、诊断读数、单测共用这一份口径，不许各自拼串）。
 *
 * @param entries 与 [WgpuBundledFonts.ENTRIES] 同序
 */
class WgpuFontReport(val entries: List<WgpuFontEntry>) {

    /** 注册成功的条数。 */
    val registered: Int get() = entries.count { it.ok }

    /** 全部注册成功（含「一条都没试」这种空表也算失败，见 [failure]）。 */
    val ok: Boolean get() = entries.isNotEmpty() && entries.all { it.ok }

    /** 失败原因摘要；空串 = 全成功。 */
    val failure: String
        get() = entries.filterNot { it.ok }
            .joinToString("；") { "${it.family}(${it.asset})：${it.reason}" }

    /** 一行读数：`3/3 Saitamaar#id(1181KB) …`（诊断通道与 logcat 共用）。 */
    fun summaryLine(): String = entries.joinToString(
        separator = " ",
        prefix = "$registered/${entries.size} ",
    ) { e ->
        if (e.ok) "${e.family}#${e.fontId}(${e.bytes / 1024}KB)"
        else "${e.family}=FAIL(${e.reason})"
    }
}

/**
 * assets 读取口（可替身：JVM 单测里没有 `AssetManager`）。
 *
 * 缓存一份字节：Surface 重建会再走一次注册（新句柄 = 原生会话里没有字体），
 * 那时不该再读 3.6 MB 磁盘 —— 三款子集常驻约 3.6 MB，相对 700 MB 级游戏包可忽略。
 */
class WgpuAssetFontReader(private val assets: AssetManager) : WgpuFontReader {

    private val cache = HashMap<String, ByteArray?>(WgpuBundledFonts.ENTRIES.size * 2)

    constructor(context: Context) : this(context.assets)

    override fun read(asset: String): ByteArray? = cache.getOrPut(asset) {
        try {
            assets.open(asset).use { it.readBytes() }
        } catch (e: IOException) {
            Log.w(WgpuBundledFonts::class.java.simpleName, "读不到 assets/$asset：${e.message}")
            null
        }
    }
}

/** `assets` 读取口的可替身形态（返回 `null` = 缺失，**不抛**）。 */
fun interface WgpuFontReader {
    fun read(asset: String): ByteArray?
}