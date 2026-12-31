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
        val plain = PlainText(dto)
        val spans = locateButtonSpans(plain.fullText, dto.buttons)
        val out = MappedSegments(ArrayList(), ArrayList())
        var col = 0
        var pos = 0
        for (span in spans) {
            val s = span[0]
            val e = span[1]
            if (s >= pos) {
                col += plain.appendRange(pos, s, fontWidth, out.segments)
                val (seg, btn) = buildButtonSegment(plain, s, dto.buttons[span[2]], col, fontWidth)
                out.segments.add(seg)
                out.buttons.add(btn)
                col += fontWidth.cells(seg.text, seg.fontName).coerceAtLeast(1)
                pos = e
            }
        }
        plain.appendRange(pos, plain.fullText.length, fontWidth, out.segments)
        return out
    }

    private fun buildButtonSegment(
        plain: PlainText,
        charStart: Int,
        b: KernelSessionWire.DisplayButton,
        col: Int,
        fontWidth: FontDisplayWidth,
    ): Pair<Sink.Segment, Sink.Button> {
        val styleSeg = plain.styleAt(charStart)
        val seg = Sink.Segment(
            text = b.label,
            foreColor = b.colorRgb ?: styleSeg.foreColor,
            styleMask = styleSeg.styleMask,
            fontName = styleSeg.fontName,
            kind = Sink.Kind.BUTTON,
            htmlOption = false,
        )
        val width = fontWidth.cells(b.label, styleSeg.fontName).coerceAtLeast(1)
        val btn = Sink.Button(
            startCol = col,
            endCol = col + width,
            value = b.value,
            origin = if (b.groupId < 0) OptionOrigin.EXPLICIT else OptionOrigin.HTML,
            label = b.label,
            generation = b.generation,
            groupId = b.groupId,
            colorRgb = b.colorRgb,
        )
        return seg to btn
    }

    private fun locateButtonSpans(
        fullText: String,
        buttons: List<KernelSessionWire.DisplayButton>,
    ): List<IntArray> {
        val spans = ArrayList<IntArray>() // [charStart, charEndExclusive, buttonIndex]
        var cursor = 0
        for ((index, b) in buttons.withIndex()) {
            val exactStart = b.textStart
            val exactEnd = b.textEnd
            val found: Int
            val end: Int
            if (exactStart >= 0 && exactEnd > exactStart && exactEnd <= fullText.length) {
                found = exactStart
                end = exactEnd
            } else {
                found = if (b.label.isEmpty()) -1 else fullText.indexOf(b.label, cursor)
                end = if (found < 0) -1 else found + b.label.length
            }
            val overlaps = end >= 0 && spans.any { found < it[1] && end > it[0] }
            if (end >= 0 && !overlaps) {
                spans.add(intArrayOf(found, end, index))
                cursor = maxOf(cursor, end)
            }
        }
        spans.sortBy { it[0] }
        return spans
    }

    /** 行可见纯文本与每 UTF-16 单元对应的原段索引（供区间切分与按钮样式取样）。 */
    private class PlainText(dto: KernelSessionWire.DisplayLineDto) {
        private val sourceSegments = dto.segments
        private val segIdxAt = ArrayList<Int>()
        val fullText: String

        init {
            val sb = StringBuilder()
            dto.segments.forEachIndexed { idx, seg ->
                sb.append(seg.text)
                repeat(seg.text.length) { segIdxAt.add(idx) }
            }
            fullText = sb.toString()
        }

        fun styleAt(charIndex: Int): KernelSessionWire.DisplaySegment = sourceSegments[segIdxAt[charIndex]]

        fun appendRange(
            start: Int,
            endExclusive: Int,
            fontWidth: FontDisplayWidth,
            out: ArrayList<Sink.Segment>,
        ): Int {
            var col = 0
            var i = start
            while (i < endExclusive) {
                val segIdx = segIdxAt[i]
                var j = i + 1
                while (j < endExclusive && segIdxAt[j] == segIdx) j++
                val text = fullText.substring(i, j)
                if (text.isNotEmpty()) {
                    val seg = sourceSegments[segIdx]
                    val rawKind = KIND_MAP.getOrElse(seg.kind) { Sink.Kind.TEXT }
                    out.add(
                        Sink.Segment(
                            text = text,
                            foreColor = seg.foreColor,
                            styleMask = seg.styleMask,
                            fontName = seg.fontName,
                            kind = if (rawKind == Sink.Kind.BUTTON) Sink.Kind.TEXT else rawKind,
                            htmlOption = seg.htmlOption,
                        ),
                    )
                    col += fontWidth.cells(text, seg.fontName)
                }
                i = j
            }
            return col
        }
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
