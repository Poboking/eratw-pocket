package com.rusera.port.android.kernel

import java.io.File

/**
 * Rust 内核句柄的字节传输抽象（生产实现转发给 `KernelBootHandle`，单测用内存 fake）。
 * 所有方法都必须在句柄 `open` 所在的同一条 VM 线程调用。
 */
internal interface RustKernelTransport {
    /** 发完整 wire 请求信封，返回 c-abi status + 回复信封字节。 */
    fun call(request: ByteArray): Pair<Int, ByteArray>

    /** 拉取事件批信封，返回 c-abi status + drain 信封字节。 */
    fun drain(): Pair<Int, ByteArray>

    fun lastError(): String?

    /** 跨线程协作中止（默认 no-op 供测试 fake；生产转发原生 `abort`）。 */
    fun abort() {}

    fun close()
}

/** 生产传输：`KernelBootHandle` → [RustKernelTransport] 的纯转发适配（不碰任何内核语义）。 */
internal class KernelBootTransport(private val handle: KernelBootHandle) : RustKernelTransport {
    override fun call(request: ByteArray): Pair<Int, ByteArray> {
        val r = handle.call(request)
        return r.status to r.envelope
    }

    override fun drain(): Pair<Int, ByteArray> {
        val r = handle.drain()
        return r.status to r.envelope
    }

    override fun lastError(): String? = handle.lastError()

    override fun abort() = handle.abort()

    override fun close() = handle.close()
}

/**
 * 一次 wire 请求的**信封层**：发请求、查 c-abi status、查 wire status / reply_tag、顺带捕获 Fault 事件。
 *
 * 单独成类是分层需要：关闭态与 Fault 捕获是「每条请求都一样的样板」，会话类只管把各域命令
 * 编码成请求、把回复解成 `SessionState`/`SessionDisplay`；样板留在会话类会把它的方法数顶到
 * 结构闸外面去。
 */
internal class SessionInvoker(private val transport: RustKernelTransport) {
    @Volatile
    private var closed = false

    @Volatile
    private var lastFaultFromCall: String? = null

    @Volatile
    private var lastFaultV2FromCall: KernelSessionWire.FaultWire? = null

    val isClosed: Boolean get() = closed

    /** 标记关闭（先断后续请求，再由会话类走 `OP_SESSION_ABORT` 与原生 `close`）。 */
    fun markClosed() {
        closed = true
    }

    /** 消费一次随 `call` 回复顺带捎来的 Fault 事件文本（若有；V2 优先，回落旧事件）。 */
    fun consumeLastFault(): String? {
        val f = lastFaultFromCall
        lastFaultFromCall = null
        return f
    }

    /** RA2-A：消费一次随 `call` 回复顺带捎来的结构化 Fault（kind=16；无则 null）。 */
    fun consumeLastFaultV2(): KernelSessionWire.FaultWire? {
        val f = lastFaultV2FromCall
        lastFaultV2FromCall = null
        return f
    }

    fun invoke(request: ByteArray, expectedTag: Int): KernelSessionWire.ReplyEnvelope {
        if (closed) statusFail(CLOSED_STATUS, 0, "RustKernelSession already closed")
        val (status, bytes) = transport.call(request)
        if (status != KernelSessionWire.STATUS_OK) {
            statusFail(status, 0, transport.lastError() ?: "jni call status=$status")
        }
        val env = KernelSessionWire.decodeReplyEnvelope(bytes)
        if (env.status != KernelSessionWire.STATUS_OK) {
            val detail = KernelSessionWire.extractFaultMessage(env)
                ?: transport.lastError()
                ?: "wire status=${env.status}"
            statusFail(env.status, env.replyTag, detail)
        }
        if (env.replyTag != expectedTag) statusFail(env.replyTag, expectedTag, "unexpected reply_tag=${env.replyTag}")
        lastFaultV2FromCall = KernelSessionWire.extractFaultV2(env)
        lastFaultFromCall = KernelSessionWire.extractFaultMessage(env)
        return env
    }

    private fun statusFail(status: Int, replyTag: Int, detail: String): Nothing =
        throw KernelSessionWire.StatusException(status, replyTag, detail)

    internal companion object {
        const val CLOSED_STATUS = -1
    }
}

/**
 * Rust 内核会话薄客户端：负责请求封装、信封状态检查与回复解码。
 * 不持有 Android 对象，不自行起线程；线程调度归 `RustKernelDriver`。
 */
internal class RustKernelSession(private val transport: RustKernelTransport) {
    private val invoker = SessionInvoker(transport)

    /** 消费一次随上条回复捎来的 Fault 事件文本（转发给 [SessionInvoker]）。 */
    fun consumeLastFault(): String? = invoker.consumeLastFault()

    /** RA2-A：消费一次随上条回复捎来的结构化 Fault（kind=16；无则 null）。 */
    fun consumeLastFaultV2(): KernelSessionWire.FaultWire? = invoker.consumeLastFaultV2()

    fun load(erbcFilePath: String, writeRoot: String, clientColumns: Int): KernelSessionWire.SessionState {
        val erbcFile = File(erbcFilePath)
        val dir = erbcFile.parentFile
        val req = KernelSessionWire.encodeSessionLoad(
            KernelSessionWire.SessionLoadSpec(
                erbc = erbcFilePath,
                writeRoot = writeRoot,
                clientColumns = clientColumns,
                meta = File(dir, "program.meta").absolutePath,
                stmtIdx = File(dir, "program.stmt.idx").absolutePath,
            ),
        )
        val env = invoker.invoke(req, KernelSessionWire.REPLY_SESSION_STATE)
        return KernelSessionWire.decodeSessionState(env.reply)
    }

    fun tick(nowMs: Long, maxInstructions: Long = 0L): KernelSessionWire.SessionState {
        val env = invoker.invoke(
            KernelSessionWire.encodeSessionTick(nowMs, maxInstructions),
            KernelSessionWire.REPLY_SESSION_STATE,
        )
        return KernelSessionWire.decodeSessionState(env.reply)
    }

    fun submitText(text: String, nowMs: Long): KernelSessionWire.SessionState {
        val env = invoker.invoke(
            KernelSessionWire.encodeSessionInput(kind = 0, text = text, nowMs = nowMs),
            KernelSessionWire.REPLY_SESSION_STATE,
        )
        return KernelSessionWire.decodeSessionState(env.reply)
    }

    fun setTextBoxText(text: String) {
        invoker.invoke(KernelSessionWire.encodeSessionTextBox(text), KernelSessionWire.REPLY_EMPTY)
    }

    fun setConfig(key: String, value: String) {
        invoker.invoke(KernelSessionWire.encodeSessionConfig(key, value), KernelSessionWire.REPLY_EMPTY)
    }

    fun submitInputValue(
        kind: Int,
        value: Long,
        pointer: KernelSessionWire.InputPointerWire? = null,
    ): KernelSessionWire.SessionState {
        val env = invoker.invoke(
            KernelSessionWire.encodeSessionInputValue(kind, value, pointer),
            KernelSessionWire.REPLY_SESSION_STATE,
        )
        return KernelSessionWire.decodeSessionState(env.reply)
    }

    fun display(): KernelSessionWire.SessionDisplay {
        val req = KernelSessionWire.encodeRequest(KernelSessionWire.OP_SESSION_DISPLAY, ByteArray(0))
        val env = invoker.invoke(req, KernelSessionWire.REPLY_DISPLAY)
        return KernelSessionWire.DisplayDecoder.decode(env.reply)
    }

    /** 拉一次事件批，返回其中首个 Fault 事件文本（无则 null）。 */
    fun drainFault(): String? = drainFaultEvent()?.message

    /**
     * RA2-A：拉一次事件批，返回其中的 Fault（无则 null）。
     *
     * 只发一次 `transport.drain()`：`wire` 为结构化 V2（kind=16，有则给）；`message` 为显示文本
     * （V2 的 message 优先、回落旧 kind=9）。两条都在同一批里取，避免重复 drain 吃掉下一批。
     */
    fun drainFaultEvent(): KernelFaultEvent? {
        if (invoker.isClosed) return null
        val (status, bytes) = transport.drain()
        if (status != KernelSessionWire.STATUS_OK || bytes.isEmpty()) return null
        val env = runCatching { KernelSessionWire.decodeReplyEnvelope(bytes) }.getOrNull() ?: return null
        val wire = KernelSessionWire.extractFaultV2(env)
        val message = KernelSessionWire.extractFaultMessage(env) ?: return wire?.let { KernelFaultEvent(it.message, it) }
        return KernelFaultEvent(message, wire)
    }

    /**
     * 跨线程请求中止正在执行的 tick/call（可从非 owner 线程调用）。生产经 JNI `abort` 直接置位
     * 原生 `Arc<AtomicBool>`；不关闭句柄，也不从非 owner 线程发 `call`。
     */
    fun abort() {
        if (!invoker.isClosed) runCatching { transport.abort() }
    }

    /** 关闭会话：在 owner VM 线程先发 `OP_SESSION_ABORT` 释放运行期状态，再关原生句柄（幂等）。 */
    fun close() {
        if (!invoker.isClosed) {
            val req = KernelSessionWire.encodeRequest(KernelSessionWire.OP_SESSION_ABORT, ByteArray(0))
            runCatching { invoker.invoke(req, KernelSessionWire.REPLY_EMPTY) }
            invoker.markClosed()
            runCatching { transport.close() }
        }
    }
}

/** RA2-A：一次 drain 取到的 Fault（`message` 永远有；`wire` 仅当收到结构化 V2 时非 null）。 */
internal data class KernelFaultEvent(val message: String, val wire: KernelSessionWire.FaultWire?)
