package com.eratw.port.platform.async.assets

import com.kotera.port.core.async.EngineScope
import com.kotera.port.core.async.JobSystem
import com.kotera.port.core.async.VirtualClock
import com.kotera.port.core.async.VmMailbox
import com.kotera.port.core.async.resource.AssetDecoder
import com.kotera.port.core.async.resource.AssetKey
import com.kotera.port.core.async.resource.AssetState
import com.kotera.port.core.async.resource.AssetStaging
import com.kotera.port.core.async.resource.AssetTable
import com.kotera.port.core.host.NoopConsoleSink
import com.kotera.port.core.host.async.VmApplyContext
import com.kotera.port.core.vars.VariableStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * ASYNC-P2 收口复核问题 2 桌面 JVM 验收：provider 触发 load → 表 READY + mount 成功后，
 * 挂载回调经 key→resource 反向表把**原 resource 串**投给 ready listener（生产最终复用
 * SpriteBitmapSource 的主线程 decodeReadyListener）；旧代挂载被 [PlatformAssetMountPort]
 * 代际闸拒绝时 target.mount 不被调用，listener 不得回调。
 *
 * 不碰像素：产物 B=String，挂载目标是假 [AssetMountTarget]（模拟 BitmapSceneMountTarget
 * 在 mount 成功后调 provider.handleMounted 的那一跳）。
 */
class SceneImageReadyNotificationTest {

    private class TestContext(override val generation: Long) : VmApplyContext {
        override val console = NoopConsoleSink
        override val store = VariableStore()
    }

    private class FakeSource : com.kotera.port.core.async.resource.AssetSource {
        override fun read(key: AssetKey): ByteArray = ByteArray(0)
    }

    private class FakeStaging : AssetStaging {
        override fun write(key: AssetKey, value: Any): String = "tok"
        override fun commit(key: AssetKey, stagingToken: String): Boolean = true
        override fun discard(key: AssetKey, stagingToken: String) = Unit
    }

    private class Harness {
        val jobs = JobSystem(computeThreads = 2)
        val clock = VirtualClock()
        val scope = EngineScope.overJobSystem(jobs, clock = clock, graceMs = 200L)
        val mailbox = VmMailbox()
        val source = FakeSource()
        val staging = FakeStaging()
        var currentGen: Long = 1L

        var provider: AssetTableImageProvider<String>? = null

        /** 模拟 app 侧 BitmapSceneMountTarget：mount 成功后经 onMounted 回调 provider.handleMounted。 */
        class RecordingTarget : AssetMountTarget {
            val mounted = mutableListOf<AssetKey>()
            var onMounted: ((AssetKey) -> Unit)? = null

            override fun mount(key: AssetKey, value: Any?, generation: Long): Boolean {
                mounted += key
                onMounted?.invoke(key)
                return true
            }

            override fun unmount(key: AssetKey, generation: Long, expected: Any?) = Unit
        }

        val target = RecordingTarget()

        val port = PlatformAssetMountPort({ currentGen })
        val table = AssetTable(scope, mailbox, source, staging, port)

        init {
            port.register(target)
        }

        fun begin(generation: Long = 1L) {
            currentGen = generation
            scope.beginSession(generation)
        }

        fun provider(decoder: AssetDecoder<String>): AssetTableImageProvider<String> {
            val created = AssetTableImageProvider(
                table = table,
                decoder = decoder,
                generation = { currentGen },
                keyMapper = ResourceKeyMapper { resource -> AssetKey("resources", resource) },
            )
            provider = created
            target.onMounted = { key -> created.handleMounted(key) }
            return created
        }

        fun drainUntil(handle: com.kotera.port.core.async.resource.AssetHandle<*>, generation: Long = 1L) {
            val ctx = TestContext(generation)
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!handle.state.isTerminal() && System.nanoTime() < deadline) {
                mailbox.drain(10L, ctx)
                Thread.sleep(5)
            }
            mailbox.drain(10L, ctx)
        }

        fun shutdown() {
            scope.close()
            jobs.shutdown(200L)
        }
    }

    private fun waitUntil(timeoutMs: Long = 5_000L, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(5)
        }
        error("waitUntil 超时（${timeoutMs}ms）")
    }

    @Test
    fun `挂载成功后 ready listener 回调一次 且参数就是原 resource 串`() {
        val h = Harness()
        try {
            h.begin(1L)
            val ready = mutableListOf<String>()
            val provider = h.provider(AssetDecoder<String> { "bitmap" })
            provider.setReadyListener { ready += it }

            provider.request("顔絵_ready.png")
            val key = AssetKey("resources", "顔絵_ready.png")
            h.drainUntil(h.table.get(key)!!)

            assertEquals(AssetState.READY, h.table.get(key)!!.state)
            assertEquals("挂载成功必须恰好回调一次", listOf("顔絵_ready.png"), ready)
        } finally {
            h.shutdown()
        }
    }

    @Test
    fun `旧代挂载被代际闸丢弃时不回调 新代同键挂载正常回调`() {
        val h = Harness()
        try {
            h.begin(1L)
            val ready = mutableListOf<String>()
            val entered = CountDownLatch(1)
            val gate = CountDownLatch(1)
            val oldDecoder = AssetDecoder<String> {
                entered.countDown()
                gate.await(2, TimeUnit.SECONDS)
                "old"
            }
            val oldProvider = h.provider(oldDecoder)
            oldProvider.setReadyListener { ready += it }
            val key = AssetKey("resources", "gen_ready.png")
            oldProvider.request("gen_ready.png")
            assertTrue(entered.await(2, TimeUnit.SECONDS))

            // 切 gen=2：旧代在途协程被 scope 取消，旧 mount 命令即便入邮箱也被代际闸丢弃。
            h.begin(2L)
            gate.countDown()
            waitUntil { h.table.get(key)?.state?.isTerminal() == true }
            h.mailbox.drain(10L, TestContext(2L))
            assertTrue("旧代结果不得挂载到 target", h.target.mounted.isEmpty())
            assertTrue("旧代挂载被丢弃时 ready listener 不得回调", ready.isEmpty())

            // 新代同键正常装载并挂载，回调原 resource 串。
            val newProvider = h.provider(AssetDecoder<String> { "new" })
            newProvider.setReadyListener { ready += it }
            newProvider.request("gen_ready.png")
            h.drainUntil(h.table.get(key)!!, generation = 2L)

            assertEquals(AssetState.READY, h.table.get(key)!!.state)
            assertEquals(listOf("gen_ready.png"), ready)
        } finally {
            h.shutdown()
        }
    }
}

/** 终态判定（文件级私有扩展，供嵌套 Harness 与外层测试方法共用）。 */
private fun AssetState.isTerminal(): Boolean =
    this == AssetState.READY || this == AssetState.FAILED || this == AssetState.CANCELLED
