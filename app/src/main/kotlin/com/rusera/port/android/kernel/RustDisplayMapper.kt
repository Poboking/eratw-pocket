package com.rusera.port.android.kernel

import com.kotera.port.core.host.Alignment
import com.kotera.port.core.host.FontDisplayWidth
import com.kotera.port.core.host.InputRequest
import com.kotera.port.core.host.OptionOrigin
import com.kotera.port.core.host.LineBufferConsoleSink as Sink

/**
 * 把 Rust `SessionDisplayReply` 行模型映射为 [Sink.DisplayLine]。
 *
 * 关键不变量：`ConsoleAdapter.runsOf` 只对 `Kind.BUTTON` 段按 `line.buttons` 列区间切分并写入可点 `buttonValue`。
 * Rust 侧 `PRINTBUTTON` 落 `SegmentKind::Button` 段，而 `HTML_PRINT <button>` 的可见文本在 `Text` 段、
 * 按钮信息在 `buttons`（`start_col` 仅为局部近似）——因此这里统一按按钮 `label` 在行可见文本中顺序定位
 * 出字符区间，重建成「一枚按钮一段 `BUTTON` + 同序一条 `Button`」的结构，保证：
 * 1. 非按钮正文不含任何原始 HTML 标签（Rust 侧已投影为可见文本）；
 * 2. 所有按钮（含字符串值如 `"01"`）在画布上可点击，且右栏选项快照由 `buttons` 同源派生；
 * 3. `line.images` 合成 `Kind.HTML` 的 `<img>` 段，交给现成 `HtmlRunFlatten` + `SpriteBitmapSource` 绘制。
 */
internal object RustDisplayMapper {
    private const val ALIGN_CENTER_WIRE = 1
    private const val ALIGN_RIGHT_WIRE = 2
    private const val IMG_PX_WIDTH = 1
    private const val IMG_PX_HEIGHT = 2
    private const val IMG_PX_YPOS = 4
    private const val DEFAULT_FORE_RGB = 0xC0C0C0
    private const val INPUT_FLAG_MACRO = 1
    private const val INPUT_FLAG_HAS_DEF = 2

    private const val KIND_HTML_WIRE = 3
    private val KIND_MAP = arrayOf(Sink.Kind.TEXT, Sink.Kind.BUTTON, Sink.Kind.PLAIN, Sink.Kind.HTML, Sink.Kind.ERROR)

    private class MappedSegments(
        val segments: ArrayList<Sink.Segment>,
        val buttons: ArrayList<Sink.Button>,
    )

    fun toDisplayLines(frame: KernelSessionWire.SessionDisplay, fontWidth: FontDisplayWidth): List<Sink.DisplayLine> =
        frame.lines.map { line -> toDisplayLine(line, fontWidth) }

    fun toDisplayLine(dto: KernelSessionWire.DisplayLineDto, fontWidth: FontDisplayWidth): Sink.DisplayLine {
        // HTML_PRINT 直行：Rust 侧已把原始 HTML 记成 Kind.HTML 段（保留 shape space /
        // div xpos / p align / img 等布局）；直接交给 HtmlRunFlatten 展平，不再按可见文本
        // 重建按钮段（否则列偏移/对齐/图片 inline 位置都会丢）。
        if (dto.segments.any { it.kind == KIND_HTML_WIRE }) {
            return toRawHtmlLine(dto)
        }
        val mapped = mapSegments(dto, fontWidth)
        if (dto.images.isNotEmpty()) {
            mapped.segments.add(buildImageSegment(dto))
        }
        return Sink.DisplayLine(
            isLineEnd = dto.isLineEnd,
            segments = mapped.segments,
            buttons = mapped.buttons,
            isLogicalLine = dto.isLogicalLine,
            isTemporary = dto.isTemporary,
            alignment = mapAlignment(dto.alignment),
            backColor = dto.backColor,
            noBreak = dto.noBreak,
            serial = dto.serial,
        )
    }

    private fun toRawHtmlLine(dto: KernelSessionWire.DisplayLineDto): Sink.DisplayLine {
        val segments = ArrayList<Sink.Segment>(dto.segments.size)
        for (seg in dto.segments) {
            if (seg.text.isEmpty()) continue
            segments.add(
                Sink.Segment(
                    text = seg.text,
                    foreColor = seg.foreColor,
                    styleMask = seg.styleMask,
                    fontName = seg.fontName,
                    kind = KIND_MAP.getOrElse(seg.kind) { Sink.Kind.TEXT },
                    htmlOption = seg.htmlOption,
                ),
            )
        }
        val buttons = dto.buttons.map { b ->
            Sink.Button(
                startCol = b.startCol.coerceAtLeast(0),
                endCol = if (b.endCol > b.startCol) b.endCol else b.startCol + 1,
                value = b.value,
                origin = if (b.groupId < 0) OptionOrigin.EXPLICIT else OptionOrigin.HTML,
                label = b.label,
                generation = b.generation,
                groupId = b.groupId,
                colorRgb = b.colorRgb,
            )
        }
        return Sink.DisplayLine(
            isLineEnd = dto.isLineEnd,
            segments = segments,
            buttons = buttons,
            isLogicalLine = dto.isLogicalLine,
            isTemporary = dto.isTemporary,
            alignment = mapAlignment(dto.alignment),
            backColor = dto.backColor,
            noBreak = dto.noBreak,
            serial = dto.serial,
        )
    }

    private fun StringBuilder.appendDimension(attr: String, value: Int, px: Boolean) {
        val unit = if (px) "px'" else "'"
        append(" ").append(attr).append("='").append(value).append(unit)
    }

    private fun mapAlignment(wireAlign: Int): Alignment = when (wireAlign) {
        ALIGN_CENTER_WIRE -> Alignment.CENTER
        ALIGN_RIGHT_WIRE -> Alignment.RIGHT
        else -> Alignment.LEFT
    }

    private fun buildImageSegment(dto: KernelSessionWire.DisplayLineDto): Sink.Segment {
        val html = buildString {
            when (dto.alignment) {
                ALIGN_CENTER_WIRE -> append("<p align='center'>")
                ALIGN_RIGHT_WIRE -> append("<p align='right'>")
                else -> Unit
            }
            for (img in dto.images) {
                append("<img src='").append(escapeHtmlAttr(img.src)).append('\'')
                appendDimension("width", img.w, img.flags and IMG_PX_WIDTH != 0)
                appendDimension("height", img.h, img.flags and IMG_PX_HEIGHT != 0)
                if (img.y != 0) appendDimension("ypos", img.y, img.flags and IMG_PX_YPOS != 0)
                append('>')
            }
        }
        val fore = dto.segments.firstOrNull()?.foreColor ?: DEFAULT_FORE_RGB
        return Sink.Segment(foreColor = fore, styleMask = 0, fontName = "", text = html, kind = Sink.Kind.HTML)
    }

    private fun mapSegments(dto: KernelSessionWire.DisplayLineDto, fontWidth: FontDisplayWidth): MappedSegments {
        val segs = dto.segments
        val n = segs.size
        val buttons = dto.buttons
        // 无按钮快路径：不拼整行文本、不建逐字符索引、不测宽（列号只服务按钮）。
        // 动画/地图每帧绝大多数行无按钮，这是每帧分配与 CPU 的最大来源。
        if (buttons.isEmpty()) {
            val out = ArrayList<Sink.Segment>(n)
            for (i in 0 until n) {
                val seg = segs[i]
                if (seg.text.isEmpty()) continue
                val rawKind = KIND_MAP.getOrElse(seg.kind) { Sink.Kind.TEXT }
                out.add(
                    Sink.Segment(
                        text = seg.text,
                        foreColor = seg.foreColor,
                        styleMask = seg.styleMask,
                        fontName = seg.fontName,
                        kind = if (rawKind == Sink.Kind.BUTTON) Sink.Kind.TEXT else rawKind,
                        htmlOption = seg.htmlOption,
                    ),
                )
            }
            return MappedSegments(out, ArrayList(0))
        }

        // 有按钮：用段偏移表定位，避免逐 UTF-16 单元装箱索引与整段 substring。
        val offsets = IntArray(n + 1)
        var total = 0
        for (i in 0 until n) {
            offsets[i] = total
            total += segs[i].text.length
        }
        offsets[n] = total

        val spanStart = IntArray(buttons.size)
        val spanEnd = IntArray(buttons.size)
        val spanBtn = IntArray(buttons.size)
        var spanCount = 0
        var cursor = 0
        var fullText: String? = null
        for ((index, b) in buttons.withIndex()) {
            val exactStart = b.textStart
            val exactEnd = b.textEnd
            var found: Int
            var end: Int
            if (exactStart >= 0 && exactEnd > exactStart && exactEnd <= total) {
                found = exactStart
                end = exactEnd
            } else {
                val ft = fullText ?: buildFullText(segs, total).also { fullText = it }
                found = if (b.label.isEmpty()) -1 else ft.indexOf(b.label, cursor)
                end = if (found < 0) -1 else found + b.label.length
            }
            if (end >= 0) {
                var overlaps = false
                for (k in 0 until spanCount) {
                    if (found < spanEnd[k] && end > spanStart[k]) {
                        overlaps = true
                        break
                    }
                }
                if (!overlaps) {
                    spanStart[spanCount] = found
                    spanEnd[spanCount] = end
                    spanBtn[spanCount] = index
                    spanCount++
                    cursor = maxOf(cursor, end)
                }
            }
        }
        // 按起点稳定排序（按钮条数很少，插入排序足够且零分配）。
        for (i in 1 until spanCount) {
            val s = spanStart[i]
            val e = spanEnd[i]
            val b = spanBtn[i]
            var j = i - 1
            while (j >= 0 && spanStart[j] > s) {
                spanStart[j + 1] = spanStart[j]
                spanEnd[j + 1] = spanEnd[j]
                spanBtn[j + 1] = spanBtn[j]
                j--
            }
            spanStart[j + 1] = s
            spanEnd[j + 1] = e
            spanBtn[j + 1] = b
        }

        val outSegments = ArrayList<Sink.Segment>(n + spanCount)
        val outButtons = ArrayList<Sink.Button>(spanCount)
        var col = 0
        var pos = 0
        for (s in 0 until spanCount) {
            val start = spanStart[s]
            val end = spanEnd[s]
            if (start >= pos) {
                col += appendRange(segs, offsets, pos, start, fontWidth, outSegments)
                val b = buttons[spanBtn[s]]
                val styleSeg = segAt(segs, offsets, start)
                val seg = Sink.Segment(
                    text = b.label,
                    foreColor = b.colorRgb ?: styleSeg.foreColor,
                    styleMask = styleSeg.styleMask,
                    fontName = styleSeg.fontName,
                    kind = Sink.Kind.BUTTON,
                    htmlOption = false,
                )
                val width = fontWidth.cells(b.label, styleSeg.fontName).coerceAtLeast(1)
                outSegments.add(seg)
                outButtons.add(
                    Sink.Button(
                        startCol = col,
                        endCol = col + width,
                        value = b.value,
                        origin = if (b.groupId < 0) OptionOrigin.EXPLICIT else OptionOrigin.HTML,
                        label = b.label,
                        generation = b.generation,
                        groupId = b.groupId,
                        colorRgb = b.colorRgb,
                    ),
                )
                col += width
                pos = end
            }
        }
        appendRange(segs, offsets, pos, total, fontWidth, outSegments)
        return MappedSegments(outSegments, outButtons)
    }

    private fun buildFullText(segs: List<KernelSessionWire.DisplaySegment>, total: Int): String {
        val sb = StringBuilder(total)
        for (seg in segs) sb.append(seg.text)
        return sb.toString()
    }

    private fun segAt(
        segs: List<KernelSessionWire.DisplaySegment>,
        offsets: IntArray,
        charIndex: Int,
    ): KernelSessionWire.DisplaySegment {
        var lo = 0
        var hi = segs.size - 1
        var best = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (offsets[mid] <= charIndex) {
                best = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        while (best < segs.size - 1 && offsets[best + 1] <= charIndex) best++
        return segs[best]
    }

    private fun appendRange(
        segs: List<KernelSessionWire.DisplaySegment>,
        offsets: IntArray,
        start: Int,
        endExclusive: Int,
        fontWidth: FontDisplayWidth,
        out: ArrayList<Sink.Segment>,
    ): Int {
        if (start >= endExclusive) return 0
        val n = segs.size
        var i = segAtIndex(segs.size, offsets, start)
        var col = 0
        while (i < n && offsets[i] < endExclusive) {
            val segStart = offsets[i]
            val segEnd = offsets[i + 1]
            if (segEnd > start && segStart < endExclusive) {
                val s = maxOf(start, segStart)
                val e = minOf(endExclusive, segEnd)
                if (e > s) {
                    val src = segs[i]
                    val text = if (s == segStart && e == segEnd) {
                        src.text
                    } else {
                        src.text.substring(s - segStart, e - segStart)
                    }
                    if (text.isNotEmpty()) {
                        val rawKind = KIND_MAP.getOrElse(src.kind) { Sink.Kind.TEXT }
                        out.add(
                            Sink.Segment(
                                text = text,
                                foreColor = src.foreColor,
                                styleMask = src.styleMask,
                                fontName = src.fontName,
                                kind = if (rawKind == Sink.Kind.BUTTON) Sink.Kind.TEXT else rawKind,
                                htmlOption = src.htmlOption,
                            ),
                        )
                        col += fontWidth.cells(text, src.fontName)
                    }
                }
            }
            i++
        }
        return col
    }

    private fun segAtIndex(n: Int, offsets: IntArray, charIndex: Int): Int {
        var lo = 0
        var hi = n - 1
        var best = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (offsets[mid] <= charIndex) {
                best = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        while (best < n - 1 && offsets[best + 1] <= charIndex) best++
        return best
    }

    /**
     * 由 Rust 显示帧的输入形态构造 [InputRequest]（供壳层原生 `InputBarState.of` 判键盘/可跳过/可提交）。
     * 非交互等待（运行中、限时 Void 等待等）返回 null；[InputRequest] 的 timeLimit 单位 ms，-1 = 不限时。
     */
    fun inputRequestOf(frame: KernelSessionWire.SessionDisplay): InputRequest? {
        val hasDef = frame.inputFlags and INPUT_FLAG_HAS_DEF != 0
        val macro = frame.inputFlags and INPUT_FLAG_MACRO != 0
        val timeLimit = if (frame.inputTimeoutMs > 0L) frame.inputTimeoutMs else -1L
        return when (frame.inputKind) {
            KernelSessionWire.INPUT_KIND_ANY_KEY -> InputRequest(
                type = InputRequest.InputType.INT,
                form = InputRequest.RequestForm.ENTER_KEY,
                timeLimit = timeLimit,
                macroEnabled = macro,
            )
            KernelSessionWire.INPUT_KIND_INT -> InputRequest(
                type = InputRequest.InputType.INT,
                hasDef = hasDef,
                defInt = frame.inputDef,
                timeLimit = timeLimit,
                macroEnabled = macro,
            )
            KernelSessionWire.INPUT_KIND_STR -> InputRequest(
                type = InputRequest.InputType.STR,
                hasDef = hasDef,
                timeLimit = timeLimit,
                macroEnabled = macro,
            )
            else -> null
        }
    }

    private fun escapeHtmlAttr(s: String): String = s.replace("&", "&amp;").replace("'", "&#39;")
}
