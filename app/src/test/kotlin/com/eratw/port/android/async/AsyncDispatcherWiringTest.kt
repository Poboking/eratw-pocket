package com.eratw.port.android.async

import com.kotera.port.core.async.CoreAsyncDispatcher
import com.kotera.port.core.async.EngineAsyncRuntime
import com.kotera.port.core.async.EngineScope
import com.kotera.port.core.async.VirtualClock
import com.kotera.port.core.host.NoopConsoleSink
import com.kotera.port.core.host.RuntimeAux
import com.kotera.port.core.host.async.GameAsyncWiring
import com.kotera.port.core.host.async.VmApplyContext
import com.kotera.port.core.host.async.asyncDispatcher
import com.kotera.port.core.vars.VariableStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ASYNC-C 第二轮：app 侧装配验收。
 *
 * 钉死 A 路 [GameAsyncWiring] + B 路 [CoreAsyncDispatcher]/[EngineScope] 的宿主接线契约：
 * 1. install 之后，语句层读取路径 `asyncDispatcher(aux)` 必须读到装入的真实 dispatcher
 *    （GenerationBoundDispatcher 包装器），而不是 Noop；
 * 2. 代际同源：install 后门门面代际归零，bump 得到的 gen 必须同时同步给
 *    app 镜像（GameHost 侧 AtomicLong，本测用门面读数代表）与 [EngineScope.beginSession]，
 *    包装器 currentGeneration 恒读门面计数器，三处同数，杜绝双计数器；
 * 3. uninstall 后语句层回落 Noop、门面代际归零（换会话/关停幂等）。
 *
 * 纯 JVM：不实例化 Android 绑定的 GameHost；CoreAsyncDispatcher 只构造不 dispatch，
 * 故不启动协程，仅 EngineScope 桥接 runtime 的 JobSystem，tearDown 显式收口。
 */
class AsyncDispatcherWiringTest {

    private val runtime = EngineAsyncRuntime(clock = VirtualClock())
    private val scope = EngineScope.overJobSystem(runtime.jobs)

    @After
    fun tearDown() {
        runCatching { GameAsyncWiring.uninstall() }
        runCatching { scope.cancelGracefully("test-teardown") }
        runCatching { scope.close() }
        runtime.close()
    }

    private class TestContext(override val generation: Long) : VmApplyContext {
        override val console = NoopConsoleSink
        override val store = VariableStore()
    }

    private fun newDispatcher(): CoreAsyncDispatcher = CoreAsyncDispatcher(
        scope = scope,
        mailbox = runtime.mailbox,
        applyContextProvider = { TestContext(0L) },
    )

    @Test
    fun `install 后语句层经 aux 读到真实 dispatcher 且代际三件套同源`() {
        val aux = RuntimeAux()
        GameAsyncWiring.install(aux, newDispatcher())
        try {
            val read = asyncDispatcher(aux)
            assertFalse("语句层读到的必须是装入的包装器，不能是 Noop", read is com.kotera.port.core.host.async.NoopAsyncDispatcher)
            assertEquals("install 后门门面代际重置为 0", 0L, GameAsyncWiring.currentGeneration())

            val gen = GameAsyncWiring.bumpGeneration("test-attachSession")
            assertEquals(1L, gen)
            assertEquals("EngineScope.beginSession 必须用同一个 gen", gen, scope.beginSession(gen))
            assertEquals("包装器 currentGeneration 必须随门面计数器", gen, read.currentGeneration())
            assertEquals("EngineScope 代际必须与门面同数", gen, scope.currentGeneration)
            assertTrue("scope 闸门认可当前代际", scope.isCurrentGeneration(gen))
        } finally {
            GameAsyncWiring.uninstall()
        }
    }

    @Test
    fun `uninstall 后语句层回落 Noop 且门面代际归零`() {
        val aux = RuntimeAux()
        GameAsyncWiring.install(aux, newDispatcher())
        GameAsyncWiring.uninstall()

        assertTrue(
            "卸载后语句层必须回落 NoopAsyncDispatcher",
            asyncDispatcher(aux) is com.kotera.port.core.host.async.NoopAsyncDispatcher,
        )
        assertEquals("卸载后门门面代际归零", 0L, GameAsyncWiring.currentGeneration())
    }
}
