package com.eratw.port.android

import com.kotera.port.core.code.CodeBuilder
import com.kotera.port.core.code.Opcode
import com.kotera.port.core.code.Program
import com.kotera.port.core.loader.BootMetadata
import com.kotera.port.core.proc.FuncMeta
import com.kotera.port.core.proc.GameSession
import com.kotera.port.core.proc.SessionIdentity
import com.kotera.port.core.proc.SessionRuntime
import com.kotera.port.core.proc.SessionUi
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * LPL 重构（GameSession 48 参 → 三 holder）的护面用例。
 *
 * 锁定三条装配不变量，全部走生产构造缝（不自造引擎/存档实现）：
 * 1. 空依赖 / 非法输入在构造期按原序快速失败：抛原类型 [IllegalArgumentException]，
 *    消息关键片段逐字不变；
 * 2. 重复装配不静默双开：同一组 holder 输入装两次得到两个相互独立的会话，
 *    各自持有的 store / inputSink 不是同一份被双开的资源；
 * 3. 失败回滚不吞异常：装配中途抛错时，原始异常类型 + 消息原样冒泡，
 *    不产生可逃逸的半装配会话引用。
 *
 * 口径与 [ModRandomSaveRoundTripE2ETest] 的最小真会话夹具一致。
 */
class GameSessionHolderGuardTest {

    private val baseMetas = listOf(
        FuncMeta(index = 0, key = "ENTRY"),
        FuncMeta(index = 1, key = "X"),
    )

    private fun baseProgram(): Program {
        val b = CodeBuilder()
        val entry = b.declareFunction("ENTRY", b.here(), arity = 0, slotCount = 2)
        b.emit(Opcode._CALL, 1, 0, 0, 0)
        b.emit(Opcode._RET, 0, 0, 0, 1)
        b.declareFunction("X", b.here(), arity = 0, slotCount = 1)
        b.emit(Opcode._PRINT_LITERAL, b.string("BASE-X"), 1, 0, 2)
        b.emit(Opcode._SET_INT, 0, b.constant(111L), 0, 3)
        b.emit(Opcode._RET, 0, 0, 0, 4)
        return b.build(entry)
    }

    private fun assemble(root: Path, metas: List<FuncMeta>): GameSession = GameSession(
        sessionIdentity = SessionIdentity(
            gameRoot = root,
            program = baseProgram(),
            metadata = BootMetadata(functions = metas),
        ),
        sessionRuntime = SessionRuntime(),
        sessionUi = SessionUi(),
    )

    private fun tempGameRoot(): Path = Files.createTempDirectory("session-guard")

    /** 空依赖：侧车函数元数据为空 → 构造期抛 IllegalArgumentException，首失败点消息不变。 */
    @Test
    fun `empty function metadata fails fast at construction`() {
        val root = tempGameRoot()
        var thrown: IllegalArgumentException? = null
        try {
            assemble(root, metas = emptyList())
        } catch (e: IllegalArgumentException) {
            thrown = e
        }
        assertEquals("侧车缺少函数元数据（functions 段为空）", thrown?.message?.substringBefore("："))
    }

    /** 非法配对：侧车函数下标越过 program.functions → 构造期抛 IllegalArgumentException，配对消息不变。 */
    @Test
    fun `unpaired sidecar fails fast at construction`() {
        val root = tempGameRoot()
        var thrown: IllegalArgumentException? = null
        val outOfRange = listOf(FuncMeta(index = 99, key = "X"))
        try {
            assemble(root, metas = outOfRange)
        } catch (e: IllegalArgumentException) {
            thrown = e
        }
        assertEquals("侧车与 Program 不配对", thrown?.message?.substringBefore("："))
    }

    /** 重复装配：两次装配得到独立会话，store / inputSink 各自独立，不共享一份被双开资源。 */
    @Test
    fun `repeated assembly yields independent sessions without double-open`() {
        val root = tempGameRoot()
        val first = assemble(root, baseMetas)
        val second = assemble(root, baseMetas)
        assertNotSame(first, second)
        assertNotSame(first.store, second.store)
        assertNotSame(first.inputSink, second.inputSink)
    }

    /** 失败回滚：装配中途抛错时原始异常原样冒泡，不留下可逃逸的半装配会话。 */
    @Test
    fun `assembly failure propagates verbatim without half-built session`() {
        val root = tempGameRoot()
        var escaped: GameSession? = null
        var thrown: Throwable? = null
        try {
            escaped = assemble(root, metas = emptyList())
        } catch (e: Throwable) {
            thrown = e
        }
        assertEquals(IllegalArgumentException::class.java, thrown?.javaClass)
        assertNull("失败装配不得交出可逃逸会话", escaped)
    }
}
