package com.eratw.port.android.async

import com.kotera.port.core.async.CoreAsyncDispatcher
import com.kotera.port.core.async.EngineAsyncRuntime
import com.kotera.port.core.async.EngineScope
import com.kotera.port.core.async.VirtualClock
import com.kotera.port.core.async.VmMailbox
import com.kotera.port.core.host.NoopConsoleSink
import com.kotera.port.core.host.RuntimeAux
import com.kotera.port.core.host.async.GameAsyncWiring
import com.kotera.port.core.host.async.VmApplyContext
import com.kotera.port.core.host.async.VmCommand
import com.kotera.port.core.host.async.asyncDispatcher
import com.kotera.port.core.vars.VariableStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

/**
 * ASYNC-A2 切场景代际接线验收（app 侧，纯 JVM）。
 *
 * GameHost 是 Android 绑定类，纯 JVM 单测不实例化它（与 [AsyncDispatcherWiringTest] 同口径）；
 * 这里按 `GameHost.bumpAsyncGeneration("sceneChanged")` 的**公开序列**逐字复刻：
 * 门面 [GameAsyncWiring.bumpGeneration] → app 镜像 `asyncGeneration.set(gen)` →
 * `EngineScope.beginSession(gen)`，再经 [VmMailbox] 验证邮箱代际闸门。
 *
 * 钉死：
 * 1. bump 后门面 / app 镜像 / EngineScope / 语句层包装器四者同数，邮箱只应用当前代命令；
 * 2. 旧代邮箱命令被丢弃（droppedStale 累加），新代命令正常应用；
 * 3. 旧代 `EngineScope.launch` 被代际闸门拒绝（返回 null），新代可派发；
 * 4. [SceneAssetReleasers] 收到 (oldGen,newGen)；未装配（null）时调用不抛（GameHost 只打诊断）。
 */
class SceneGenerationTest {

    private val runtime = EngineAsyncRuntime(clock = VirtualClock())
    private val scope = EngineScope.overJobSystem(runtime.jobs)
    // 真代码：runtime.mailbox 是 core-async 的真实 VmMailbox（代际比较在 VmMailbox.kt:39），
    // 不是测试替身；T5 直接在它上面 post/drain。
    private val mailbox: VmMailbox = runtime.mailbox

    /** 镜像 GameHost.asyncGeneration（单一计数器，只允许 .set；本测用局部 AtomicLong 代表）。 */
    private val appMirrorGeneration = AtomicLong(0L)

    @After
    fun tearDown() {
        SceneAssetReleasers.current = null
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
        mailbox = mailbox,
        applyContextProvider = { TestContext(scope.currentGeneration) },
    )

    /** 复刻 GameHost.bumpAsyncGeneration("sceneChanged") 的代际同源序列，返回新代。 */
    private fun bumpScene(): Long {
        val gen = GameAsyncWiring.bumpGeneration("sceneChanged")
        appMirrorGeneration.set(gen)
        scope.beginSession(gen)
        return gen
    }

    /**
     * 逐字镜像 GameHost.notifySceneChanged() 的公开出口序列（GameHost 为 Android 绑定类，
     * 纯 JVM 单测不实例化它）：先读 oldGen → bump("sceneChanged") → 读 newGen →
     * bump 后回调 SceneAssetReleasers；null 时 GameHost 仅 Log.w 诊断、不抛。
     */
    private fun notifySceneChangedMirror(): Long {
        val oldGen = appMirrorGeneration.get()
        val newGen = bumpScene()
        val releaser = SceneAssetReleasers.current
        if (releaser != null) {
            releaser.onGenerationChanged(oldGen, newGen)
        }
        return newGen
    }

    @Test
    fun `切场景 bump 后 门面 app镜像 scope 包装器 邮箱代际一致 旧代丢弃新代应用`() {
        val aux = RuntimeAux()
        GameAsyncWiring.install(aux, newDispatcher())
        try {
            val oldGen = GameAsyncWiring.currentGeneration()
            assertEquals(0L, oldGen)

            val gen = bumpScene()
            assertEquals(1L, gen)
            assertEquals("门面代际必须递增到新代", gen, GameAsyncWiring.currentGeneration())
            assertEquals("app 镜像 asyncGeneration 必须 .set 到同一新代（禁止第二计数器）", gen, appMirrorGeneration.get())
            assertEquals("EngineScope 代际必须与门面同数", gen, scope.currentGeneration)
            assertEquals("语句层包装器 currentGeneration 必须随门面", gen, asyncDispatcher(aux).currentGeneration())
            assertTrue("scope 闸门认可当前代际", scope.isCurrentGeneration(gen))

            // 新代命令：邮箱 drain 必须应用。
            var newApplied = false
            assertTrue(mailbox.post(VmCommand { newApplied = true }, gen))
            val appliedNew = mailbox.drain(100L, TestContext(gen))
            assertEquals(1, appliedNew)
            assertTrue("新代命令必须正常应用", newApplied)
            assertEquals(0L, mailbox.droppedStale())

            // 旧代命令：邮箱代际比较必须丢弃（VmMailbox 丢弃点，GameHost 不重复实现）。
            var oldApplied = false
            assertTrue(mailbox.post(VmCommand { oldApplied = true }, oldGen))
            val appliedOld = mailbox.drain(100L, TestContext(gen))
            assertEquals("旧代命令被跳过，不计入应用条数", 0, appliedOld)
            assertEquals(1L, mailbox.droppedStale())
            assertFalse("旧代命令不得应用", oldApplied)
        } finally {
            GameAsyncWiring.uninstall()
        }
    }

    @Test
    fun `旧代 scope launch 被闸门拒绝 新代可派发`() {
        val gen = bumpScene()
        assertNull("旧代际 launch 必须返回 null（EngineScope 代际闸门）", scope.launch(gen - 1) { })
        val job = scope.launch(gen) { }
        assertTrue("当前代际 launch 必须返回非空 Job", job != null)
    }

    @Test
    fun `SceneAssetReleasers 收到 old new 且未装配时不抛`() {
        val recorded = mutableListOf<Pair<Long, Long>>()
        val releaser = object : SceneAssetReleaser {
            override fun onGenerationChanged(oldGeneration: Long, newGeneration: Long) {
                recorded.add(oldGeneration to newGeneration)
            }
        }
        SceneAssetReleasers.current = releaser

        val oldGen = GameAsyncWiring.currentGeneration()
        val newGen = bumpScene()
        // 镜像 GameHost.notifySceneChanged 在 bump 之后的收口回调。
        SceneAssetReleasers.current?.onGenerationChanged(oldGen, newGen)
        assertEquals(listOf(oldGen to newGen), recorded)

        // 未装配（null）路径：GameHost 仅打一行诊断，不得抛异常。
        SceneAssetReleasers.current = null
        runCatching { SceneAssetReleasers.current?.onGenerationChanged(oldGen, newGen) }
            .onFailure { throw AssertionError("SceneAssetReleasers 为 null 时不得抛", it) }
    }

    @Test
    fun `notifySceneChanged 公开出口 单调递增并回调 releaser null 不抛`() {
        val aux = RuntimeAux()
        GameAsyncWiring.install(aux, newDispatcher())
        val recorded = mutableListOf<Pair<Long, Long>>()
        SceneAssetReleasers.current = object : SceneAssetReleaser {
            override fun onGenerationChanged(oldGeneration: Long, newGeneration: Long) {
                recorded.add(oldGeneration to newGeneration)
            }
        }
        try {
            assertEquals(0L, GameAsyncWiring.currentGeneration())

            val gen1 = notifySceneChangedMirror()
            assertEquals(1L, gen1)
            assertEquals("首次切场景 old=0 new=1", listOf(0L to 1L), recorded)

            val gen2 = notifySceneChangedMirror()
            assertEquals(2L, gen2)
            assertEquals("再次显式调用单调递增 1→2（旧结果安全丢弃，不回退）", listOf(0L to 1L, 1L to 2L), recorded)

            // 未装配（null）：公开出口不得抛（GameHost 仅打一行诊断）。
            SceneAssetReleasers.current = null
            val gen3 = notifySceneChangedMirror()
            assertEquals(3L, gen3)
        } finally {
            SceneAssetReleasers.current = null
            GameAsyncWiring.uninstall()
        }
    }

    /**
     * T5（ASYNC-B2）：真 [VmMailbox] 旧代丢弃链路。
     *
     * 序列 = 代际 1 投一条 envelope → 走一次「core 语句边界钩子 → GameHost.notifySceneChanged
     * 代际跃迁」序列得到代际 2 → 代际 2 drain：旧代 envelope 被 [VmMailbox] 代际比较丢弃，
     * 新代 envelope 正常应用。
     *
     * 镜像 vs 真代码（GameHost 是 Android 绑定类，纯 JVM 单测不实例化）：
     * - **真代码**：[VmMailbox]（`runtime.mailbox`）、[VmCommand]、[VmApplyContext]/[TestContext]、
     *   [GameAsyncWiring] 门面、[EngineScope]、[CoreAsyncDispatcher]，以及邮箱的 post/drain/
     *   droppedStale 全部生产实现；
     * - **镜像**：[appMirrorGeneration]（镜像 GameHost.asyncGeneration 单一计数器）、
     *   [bumpScene] / [notifySceneChangedMirror]（逐字复刻 GameHost.bumpAsyncGeneration /
     *   notifySceneChanged 的公开出口序列）。生产里「钩子 → notifySceneChanged」的钩子本体在
     *   core-vm `ConsoleBeginHost.onSceneChangedHook`（由 SceneSignalBridge 经
     *   ProcessRuntime.requestSceneChange 触发），app 侧 GameHost 钩子回调本镜像序列；本测不跑 VM，
     *   故直接调用镜像出口，邮箱代际闸门仍是真的。
     */
    @Test
    fun `T5 钩子触发切场景代际跃迁后 旧代 envelope 丢弃 新代 envelope 正常应用`() {
        val aux = RuntimeAux()
        GameAsyncWiring.install(aux, newDispatcher())
        try {
            // ① 先到代际 1（镜像 GameHost 首次 notifySceneChanged 的 bump 序列）。
            val gen1 = notifySceneChangedMirror()
            assertEquals(1L, gen1)

            // ② 代际 1 投一条 envelope（真 VmMailbox.post，FIFO 入队）。
            var staleApplied = false
            assertTrue(mailbox.post(VmCommand { staleApplied = true }, gen1))

            // ③ 「钩子 → notifySceneChanged 序列」：生产中 core 语句边界钩子回调 GameHost，
            //    GameHost.notifySceneChanged() 再 bump 到代际 2；这里以 notifySceneChangedMirror()
            //    镜像该序列（bump 门面 + app 镜像 + EngineScope + releaser）。
            val gen2 = notifySceneChangedMirror()
            assertEquals(2L, gen2)

            // ④ 代际 2 drain：gen1 envelope 命中 VmMailbox.kt:39 的代际比较（envelope.generation
            //    != ctx.generation）被丢弃，不计应用条数、不执行命令体。
            val appliedStale = mailbox.drain(100L, TestContext(gen2))
            assertEquals("旧代 envelope 必须被跳过，不计入应用条数", 0, appliedStale)
            assertEquals(1L, mailbox.droppedStale())
            assertFalse("旧代 envelope 命令体不得执行", staleApplied)

            // ⑤ 新代 envelope 正常应用：同代际 drain 命中即执行，丢弃计数不被改变。
            var freshApplied = false
            assertTrue(mailbox.post(VmCommand { freshApplied = true }, gen2))
            val appliedFresh = mailbox.drain(100L, TestContext(gen2))
            assertEquals(1, appliedFresh)
            assertTrue("新代 envelope 必须正常应用", freshApplied)
            assertEquals("旧代丢弃计数保持 1，新代应用不增丢弃", 1L, mailbox.droppedStale())
        } finally {
            GameAsyncWiring.uninstall()
        }
    }
}
