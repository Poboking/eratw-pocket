package com.rusera.port.android.kernel

import java.io.ByteArrayOutputStream

/**
 * `rusera-kernel-wire` 会话域命令/回复的纯 Kotlin 编解码器（无 Android 依赖，纯 JVM 可测）。
 *
 * 字节口径（与 crates/rusera-kernel-wire/src 逐字节对齐）：
 * - 小端；Text = u32 UTF-16 code unit 数 + UTF-16LE 字节（Kotlin String.length 即 code unit 数）。
 * - 请求信封 12 字节头：abi_major u16, abi_minor u16, op u32, payload_len u32，随后 payload。
 * - 回复信封 16 字节头：status i32, reply_tag u32, reply_len u32, events_count u32，随后 reply 与事件序列；
 *   单事件 = ev_tag u32 + ev_len u32 + ev bytes。
 */
internal object KernelSessionWire {
    const val ABI_MAJOR = 1
    const val ABI_MINOR = 0

    const val STATUS_OK = 0

    const val OP_SESSION_LOAD = 7
    const val OP_SESSION_TICK = 8
    const val OP_SESSION_INPUT = 9
    const val OP_SESSION_ABORT = 11
    const val OP_SESSION_DISPLAY = 21
    const val OP_SESSION_STATE = 22
    const val OP_SESSION_TEXT_BOX = 23
    const val OP_SESSION_INPUT_VALUE = 24
    const val OP_SESSION_CONFIG = 12
    const val INPUT_FLAG_STOP_MES_SKIP = 4

    const val INPUT_VALUE_PRIMITIVE = 0
    const val INPUT_VALUE_MAPPED_COLOR = 1
    /** WinForms `MouseButtons.Left`；CBG 点击缺省按钮位，写 `RESULT:1`。 */
    const val INPUT_MOUSE_BUTTON_LEFT_BITS = 0x100000L
    /** WinForms `MouseButtons.Right`；wire marker2 显式携带。 */
    const val INPUT_MOUSE_BUTTON_RIGHT_BITS = 0x200000L

    const val REPLY_EMPTY = 0
    const val REPLY_SESSION_STATE = 5
    const val REPLY_DISPLAY = 7

    const val EVENT_TAG_SESSION = 2
    const val SEV_FAULT = 9
    const val SEV_ABORTED = 8

    /** RA2-A：结构化 Fault 事件 kind（过渡期与 [SEV_FAULT] 双写；与 Rust `SEV_FAULT_V2` 同值）。 */
    const val SEV_FAULT_V2 = 16

    /** `FaultWire.code` 错误类别（唯一分支依据）；与 Rust `FAULT_CODE_*` 同值。 */
    const val FAULT_CODE_OTHER = 0
    const val FAULT_CODE_DIV_ZERO = 1
    const val FAULT_CODE_MOD_ZERO = 2
    const val FAULT_CODE_ARRAY_INDEX = 3
    const val FAULT_CODE_UNDEF_FUNC = 4
    const val FAULT_CODE_TYPE_MISMATCH = 5
    const val FAULT_CODE_STACK_OVERFLOW = 6
    const val FAULT_CODE_STEP_LIMIT = 7
    const val FAULT_CODE_ASSERT = 8
    const val FAULT_CODE_IO = 9
    const val FAULT_CODE_OOM = 10
    const val FAULT_CODE_SCRIPT_ERROR = 11

    const val STATE_TITLE = 0
    const val STATE_RUNNING = 2
    const val STATE_WAIT_INPUT = 3
    const val STATE_FINISHED = 4
    const val STATE_FAULT = 5

    const val WAIT_NONE = 0
    const val WAIT_INPUT = 1
    const val WAIT_TIME = 2
    const val WAIT_OPENING_MENU = 3

    private const val INPUT_POINTER_MARKER_COORDS = 1
    private const val INPUT_POINTER_MARKER_COORDS_AND_BUTTONS = 2

    const val INPUT_KIND_NONE = 0
    const val INPUT_KIND_ANY_KEY = 1
    const val INPUT_KIND_INT = 2
    const val INPUT_KIND_STR = 3
    const val INPUT_KIND_KEY = 4

    const val DEFAULT_COLUMNS = 199

    private const val BYTE_MASK = 0xFF
    private const val SHIFT_8 = 8
    private const val SHIFT_16 = 16
    private const val SHIFT_24 = 24
    private const val U32_MASK = 0xFFFFFFFFL
    private const val LONG_SHIFT_32 = 32
    private const val UTF16_BYTES = 2
    private const val EVENT_MIN_BYTES = 8
    private const val BUTTON_VALUE_INT = 0
    private const val LINE_F_LINE_END = 1
    private const val LINE_F_LOGICAL = 2
    private const val LINE_F_TEMPORARY = 4
    private const val LINE_F_NO_BREAK = 8

    class WireFormatException(message: String) : RustKernelException(message)

    class StatusException(val status: Int, val replyTag: Int, val detail: String) :
        RustKernelException("kernel wire status=$status replyTag=$replyTag: $detail")

    class Writer {
        private val out = ByteArrayOutputStream()

        fun u8(v: Int): Writer {
            out.write(v and BYTE_MASK)
            return this
        }

        fun u16(v: Int): Writer {
            out.write(v and BYTE_MASK)
            out.write((v ushr SHIFT_8) and BYTE_MASK)
            return this
        }

        fun i32(v: Int): Writer {
            u8(v)
            u8(v ushr SHIFT_8)
            u8(v ushr SHIFT_16)
            u8(v ushr SHIFT_24)
            return this
        }

        fun i64(v: Long): Writer {
            i32(v.toInt())
            i32((v ushr LONG_SHIFT_32).toInt())
            return this
        }

        fun bytes(b: ByteArray): Writer {
            out.write(b, 0, b.size)
            return this
        }

        fun text(s: String): Writer {
            i32(s.length)
            bytes(s.toByteArray(Charsets.UTF_16LE))
            return this
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }

    class Reader(private val buf: ByteArray) {
        var pos: Int = 0
            private set

        val remaining: Int get() = buf.size - pos

        fun u8(): Int {
            require(remaining >= 1) { "truncated u8 at $pos" }
            return buf[pos++].toInt() and BYTE_MASK
        }

        fun u16(): Int {
            val b0 = u8()
            val b1 = u8()
            return b0 or (b1 shl SHIFT_8)
        }

        fun i32(): Int {
            val b0 = u8()
            val b1 = u8()
            val b2 = u8()
            val b3 = u8()
            return b0 or (b1 shl SHIFT_8) or (b2 shl SHIFT_16) or (b3 shl SHIFT_24)
        }

        fun i64(): Long {
            val lo = i32().toLong() and U32_MASK
            val hi = i32().toLong() and U32_MASK
            return lo or (hi shl LONG_SHIFT_32)
        }

        fun text(): String {
            val units = i32()
            require(units >= 0 && units.toLong() * UTF16_BYTES <= remaining) {
                "bad text units=$units remaining=$remaining"
            }
            if (units == 0) return ""
            // 直接按 UTF-16LE 拷贝 code unit 构造 String：避开 CharsetDecoder/ICU 的逐串
            // 解码开销（display 回复里每行/每段/每个按钮都会走这里，实测占显示刷新大头）。
            val chars = CharArray(units)
            var p = pos
            var i = 0
            while (i < units) {
                chars[i] = (((buf[p].toInt() and BYTE_MASK) or
                    ((buf[p + 1].toInt() and BYTE_MASK) shl SHIFT_8))).toChar()
                p += UTF16_BYTES
                i++
            }
            pos = p
            return String(chars)
        }

        /** 带标签的长度取片：长度非法按 wire 格式失败（供事件段复用同一判式）。 */
        fun sliceChecked(len: Int, label: String): ByteArray {
            if (len < 0 || len > remaining) throw WireFormatException("bad $label=$len")
            return slice(len)
        }

        fun slice(len: Int): ByteArray {
            require(len >= 0 && len <= remaining) { "bad slice len=$len remaining=$remaining" }
            val out = buf.copyOfRange(pos, pos + len)
            pos += len
            return out
        }

        fun finish() {
            if (remaining != 0) throw WireFormatException("trailing bytes: $remaining")
        }

        /** 列表长度预检：防损坏长度头触发超大预分配（单元素至少 1 字节，故 count <= remaining）。 */
        fun checkedCount(label: String): Int {
            val count = i32()
            require(count >= 0 && count <= remaining) { "bad $label=$count remaining=$remaining" }
            return count
        }
    }

    data class WireEvent(val tag: Int, val payload: ByteArray)

    data class ReplyEnvelope(
        val status: Int,
        val replyTag: Int,
        val reply: ByteArray,
        val events: List<WireEvent>,
    )

    data class SessionLoadSpec(
        val erbc: String,
        val writeRoot: String = "",
        val clientColumns: Int = DEFAULT_COLUMNS,
        val maxInstructions: Long = 0L,
        val flags: Int = 0,
        val configOverrides: List<Pair<String, String>> = emptyList(),
        val entry: String = "",
        val meta: String = "",
        val stmtIdx: String = "",
    )

    fun encodeRequest(op: Int, payload: ByteArray): ByteArray =
        Writer()
            .u16(ABI_MAJOR)
            .u16(ABI_MINOR)
            .i32(op)
            .i32(payload.size)
            .bytes(payload)
            .toByteArray()

    fun decodeReplyEnvelope(buf: ByteArray): ReplyEnvelope {
        if (buf.isEmpty()) throw WireFormatException("empty reply envelope")
        val r = Reader(buf)
        val status = r.i32()
        val replyTag = r.i32()
        val replyLen = r.i32()
        val eventCount = r.i32()
        if (replyLen < 0 || replyLen > r.remaining) throw WireFormatException("bad reply_len=$replyLen")
        val reply = r.slice(replyLen)
        val events = ArrayList<WireEvent>(eventCount.coerceIn(0, r.remaining / EVENT_MIN_BYTES))
        repeat(eventCount.coerceAtLeast(0)) {
            val tag = r.i32()
            val evLen = r.i32()
            events.add(WireEvent(tag, r.sliceChecked(evLen, "ev_len")))
        }
        r.finish()
        return ReplyEnvelope(status, replyTag, reply, events)
    }

    fun encodeSessionLoad(spec: SessionLoadSpec): ByteArray {
        val w = Writer()
            .text(spec.erbc)
            .text(spec.meta)
            .text(spec.stmtIdx)
            .text(spec.entry)
            .i64(spec.maxInstructions)
            .i32(spec.flags)
        if (spec.writeRoot.isNotEmpty() || spec.clientColumns != 0 || spec.configOverrides.isNotEmpty()) {
            w.text(spec.writeRoot)
                .i32(spec.clientColumns)
                .i32(spec.configOverrides.size)
            for ((k, v) in spec.configOverrides) {
                w.text(k).text(v)
            }
        }
        return encodeRequest(OP_SESSION_LOAD, w.toByteArray())
    }

    fun encodeSessionTick(nowMs: Long, maxInstructions: Long = 0L): ByteArray =
        encodeRequest(
            OP_SESSION_TICK,
            Writer().i64(maxInstructions).i64(nowMs).toByteArray(),
        )

    fun encodeSessionInput(kind: Int, text: String, intValue: Long = 0L, nowMs: Long): ByteArray =
        encodeRequest(
            OP_SESSION_INPUT,
            Writer().u8(kind).text(text).i64(intValue).i64(nowMs).toByteArray(),
        )

    data class SessionState(
        val state: Int,
        val waitKind: Int,
        val yieldKind: Int,
        val executed: Long,
        val consoleSeq: Long,
        val finishedValue: Long,
        val hasValue: Int,
        val budgetExhausted: Int,
        val waitGen: Long,
    )

    fun decodeSessionState(payload: ByteArray): SessionState {
        val r = Reader(payload)
        val out = SessionState(
            state = r.u8(),
            waitKind = r.u8(),
            yieldKind = r.u8(),
            executed = r.i64(),
            consoleSeq = r.i64(),
            finishedValue = r.i64(),
            hasValue = r.u8(),
            budgetExhausted = r.u8(),
            waitGen = r.i64(),
        )
        r.finish()
        return out
    }

    fun encodeSessionTextBox(text: String): ByteArray =
        encodeRequest(OP_SESSION_TEXT_BOX, Writer().text(text).toByteArray())

    /**
     * CBG 指针现场；字段次序/宽度与 Rust `InputPointerWire` 一致。
     * 高度为非负客户区像素，按 i32 位型写四字节（Rust 解为 u32）。
     */
    data class InputPointerWire(
        val clientX: Int,
        val clientYFromTop: Int,
        val clientHeightPx: Int,
        val mouseButtonBits: Long = INPUT_MOUSE_BUTTON_LEFT_BITS,
    )

    /**
     * `OP_SESSION_INPUT_VALUE`：旧调用不传 [pointer] → 9B `kind:u8 + value:i64`。
     *
     * 传 pointer 且为缺省左键 `0x100000L` → marker1 + x:i32 + yTop:i32 + height:i32，
     * 总载荷 22B（与旧扩展解码器兼容）；非左键（如右键 `0x200000L`）→ marker2 + 同坐标
     * + mouseButtonBits:i64，载荷 30B。全小端，与 Rust `cmd.rs::SessionInputValue` 逐字节对齐。
     */
    fun encodeSessionInputValue(
        kind: Int,
        value: Long,
        pointer: InputPointerWire? = null,
    ): ByteArray {
        val w = Writer().u8(kind).i64(value)
        if (pointer != null) {
            val left = pointer.mouseButtonBits == INPUT_MOUSE_BUTTON_LEFT_BITS
            w.u8(if (left) INPUT_POINTER_MARKER_COORDS else INPUT_POINTER_MARKER_COORDS_AND_BUTTONS)
                .i32(pointer.clientX)
                .i32(pointer.clientYFromTop)
                .i32(pointer.clientHeightPx)
            if (!left) w.i64(pointer.mouseButtonBits)
        }
        return encodeRequest(OP_SESSION_INPUT_VALUE, w.toByteArray())
    }

    fun encodeSessionConfig(key: String, value: String): ByteArray =
        encodeRequest(OP_SESSION_CONFIG, Writer().text(key).text(value).toByteArray())

    data class DisplaySegment(
        val text: String,
        val foreColor: Int,
        val styleMask: Int,
        val fontName: String,
        val kind: Int,
        val htmlOption: Boolean,
    )

    data class DisplayButton(
        val startCol: Int,
        val endCol: Int,
        val value: Any,
        val label: String,
        val generation: Long,
        val groupId: Int,
        val colorRgb: Int?,
        val textStart: Int = -1,
        val textEnd: Int = -1,
    )

    data class DisplayImage(
        val src: String,
        val flags: Int,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val alt: String,
    )

    data class DisplayLineDto(
        val isLineEnd: Boolean,
        val isLogicalLine: Boolean,
        val isTemporary: Boolean,
        val noBreak: Boolean,
        val alignment: Int,
        val backColor: Int?,
        val serial: Long,
        val segments: List<DisplaySegment>,
        val buttons: List<DisplayButton>,
        val images: List<DisplayImage>,
    )

    data class DisplayOption(
        val label: String,
        val value: Any,
        val generation: Long,
        val groupId: Int,
        val colorRgb: Int?,
    )

    data class SessionDisplay(
        val state: Int,
        val waitKind: Int,
        val hasValue: Int,
        val styleFlags: Int,
        val alignment: Int,
        val foreColor: Int,
        val backColor: Int,
        val clientWidth: Int,
        val waitUntilMs: Long,
        val executed: Long,
        val finishedValue: Long,
        val deletedLines: Long,
        val generation: Long,
        val fontName: String,
        val lines: List<DisplayLineDto>,
        val options: List<DisplayOption>,
        val inputKind: Int = INPUT_KIND_NONE,
        val inputFlags: Int = 0,
        val inputTimeoutMs: Long = 0L,
        val inputDef: Long = 0L,
        val textBox: String = "",
    )

    /** 显示帧解码器（`SessionDisplay` 的唯一解码入口；作为成员对象直呼，省一层包装函数）。 */
    internal object DisplayDecoder {
        fun decode(payload: ByteArray): SessionDisplay {
            val r = Reader(payload)
            val state = r.u8()
            val waitKind = r.u8()
            val hasValue = r.u8()
            val styleFlags = r.u8()
            val alignment = r.u8()
            val foreColor = r.i32()
            val backColor = r.i32()
            val clientWidth = r.i32()
            val waitUntilMs = r.i64()
            val executed = r.i64()
            val finishedValue = r.i64()
            val deletedLines = r.i64()
            val generation = r.i64()
            val fontName = r.text()

            val lineCount = r.checkedCount("lineCount")
            val lines = ArrayList<DisplayLineDto>(lineCount)
            repeat(lineCount) { lines.add(line(r)) }

            val optCount = r.checkedCount("optCount")
            val opts = ArrayList<DisplayOption>(optCount)
            repeat(optCount) { opts.add(option(r)) }
            val inputKind = r.u8()
            val inputFlags = r.u8()
            val inputTimeoutMs = r.i64()
            val inputDef = r.i64()
            val textBox = r.text()
            r.finish()
            return SessionDisplay(
                state, waitKind, hasValue, styleFlags, alignment, foreColor, backColor, clientWidth,
                waitUntilMs, executed, finishedValue, deletedLines, generation, fontName, lines, opts,
                inputKind, inputFlags, inputTimeoutMs, inputDef, textBox,
            )
        }

        private fun line(r: Reader): DisplayLineDto {
            val flags = r.u16()
            val align = r.u8()
            val lineBack = r.i32()
            val serial = r.i64()

            val segCount = r.checkedCount("segCount")
            val segs = ArrayList<DisplaySegment>(segCount)
            repeat(segCount) {
                segs.add(
                    DisplaySegment(
                        text = r.text(),
                        foreColor = r.i32(),
                        styleMask = r.i32(),
                        fontName = r.text(),
                        kind = r.u8(),
                        htmlOption = r.u8() != 0,
                    ),
                )
            }

            val btnCount = r.checkedCount("btnCount")
            val btns = ArrayList<DisplayButton>(btnCount)
            repeat(btnCount) { btns.add(button(r)) }

            val imgCount = r.checkedCount("imgCount")
            val imgs = ArrayList<DisplayImage>(imgCount)
            repeat(imgCount) {
                imgs.add(
                    DisplayImage(
                        src = r.text(),
                        flags = r.u8(),
                        x = r.i32(),
                        y = r.i32(),
                        w = r.i32(),
                        h = r.i32(),
                        alt = r.text(),
                    ),
                )
            }
            return DisplayLineDto(
                isLineEnd = flags and LINE_F_LINE_END != 0,
                isLogicalLine = flags and LINE_F_LOGICAL != 0,
                isTemporary = flags and LINE_F_TEMPORARY != 0,
                noBreak = flags and LINE_F_NO_BREAK != 0,
                alignment = align,
                backColor = if (lineBack < 0) null else lineBack,
                serial = serial,
                segments = segs,
                buttons = btns,
                images = imgs,
            )
        }

        private fun button(r: Reader): DisplayButton {
            val sc = r.i32()
            val ec = r.i32()
            val vk = r.u8()
            val iv = r.i64()
            val sv = r.text()
            val label = r.text()
            val gen = r.i64()
            val gid = r.i32()
            val crgb = r.i32()
            val textStart = r.i32()
            val textEnd = r.i32()
            val value: Any = if (vk == BUTTON_VALUE_INT) iv else sv
            val color = if (crgb < 0) null else crgb
            return DisplayButton(sc, ec, value, label, gen, gid, color, textStart, textEnd)
        }

        private fun option(r: Reader): DisplayOption {
            val label = r.text()
            val vk = r.u8()
            val iv = r.i64()
            val sv = r.text()
            val gen = r.i64()
            val gid = r.i32()
            val crgb = r.i32()
            val value: Any = if (vk == BUTTON_VALUE_INT) iv else sv
            val color = if (crgb < 0) null else crgb
            return DisplayOption(label, value, gen, gid, color)
        }
    }

    /** RA2-A 结构化错误（与 Rust `FaultWire` 逐字段对应；`code` 是唯一分支依据，`message` 只给人看）。 */
    data class FaultWire(
        val code: Int,
        val langKey: Int,
        val langArgs: List<String>,
        val message: String,
        val funcName: String,
        val line: Int,
        val displayLine: Int,
        val pc: Int,
        val scriptFile: String,
        val operandA: Long?,
        val operandB: Long?,
        val exprText: String,
    )

    /** 从事件批取最新的结构化 Fault（ev_tag=2, kind=16）；无则 null（调用方回落旧 [extractFaultMessage]）。 */
    fun extractFaultV2(envelope: ReplyEnvelope): FaultWire? {
        var last: FaultWire? = null
        for (ev in envelope.events) {
            if (ev.tag == EVENT_TAG_SESSION && ev.payload.isNotEmpty()) {
                val f = runCatching {
                    val r = Reader(ev.payload)
                    if (r.u8() == SEV_FAULT_V2) decodeFaultWire(r) else null
                }.getOrNull()
                if (f != null) last = f
            }
        }
        return last
    }

    private fun decodeFaultWire(r: Reader): FaultWire {
        val code = r.u16()
        val langKey = r.i32()
        val argCount = r.i32()
        require(argCount >= 0 && argCount <= r.remaining) { "bad FaultWire lang_args=$argCount" }
        val args = ArrayList<String>(argCount)
        repeat(argCount) { args.add(r.text()) }
        val message = r.text()
        val funcName = r.text()
        val line = r.i32()
        val displayLine = r.i32()
        val pc = r.i32()
        val scriptFile = r.text()
        fun opt(): Long? = when (val present = r.u8()) {
            0 -> null
            1 -> r.i64()
            else -> throw WireFormatException("bad FaultWire operand_present=$present")
        }
        val operandA = opt()
        val operandB = opt()
        val exprText = r.text()
        r.finish()
        return FaultWire(code, langKey, args, message, funcName, line, displayLine, pc, scriptFile, operandA, operandB, exprText)
    }

    /** 从 drain / call 随包事件中提取最新的会话 Fault 文本：优先结构化 V2（kind=16），读不到回落旧 kind=9。 */
    fun extractFaultMessage(envelope: ReplyEnvelope): String? {
        extractFaultV2(envelope)?.let { return it.message }
        var last: String? = null
        for (ev in envelope.events) {
            if (ev.tag == EVENT_TAG_SESSION && ev.payload.isNotEmpty()) {
                val msg = runCatching {
                    val r = Reader(ev.payload)
                    if (r.u8() == SEV_FAULT) r.text() else null
                }.getOrNull()
                if (msg != null) last = msg
            }
        }
        return last
    }
}
