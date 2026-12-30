package com.eratw.port.platform.async.assets

import com.kotera.port.core.async.EngineScope
import com.kotera.port.core.async.JobSystem
import com.kotera.port.core.async.VirtualClock
import com.kotera.port.core.async.VmMailbox
import com.kotera.port.core.async.resource.AssetDecoder
import com.kotera.port.core.async.resource.AssetKey
import com.kotera.port.core.async.resource.AssetMountPort
import com.kotera.port.core.async.resource.AssetState
import com.kotera.port.core.async.resource.AssetStaging
import com.kotera.port.core.async.resource.AssetTable
import com.kotera.port.core.host.NoopConsoleSink
import com.kotera.port.core.host.async.VmApplyContext
import com.kotera.port.core.host.async.VmCommand
import com.kotera.port.core.vars.VariableStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private fun AssetState.isTerminal(): Boolean =
    this == AssetState.READY || this == AssetState.FAILED || this == AssetState.CANCELLED

/**
 * ASYNC-P2 场景取图管线桌面 JVM 验收（不碰像素、不依赖真机）。
 *
 * 用真实 [AssetTable] + 真实 [VmMailbox] + 假 Source/Decoder/Staging/Mount，
 * 驱动生产缝 [AssetTableImageProvider]（泛型产物 B=String，纯 JVM 不碰像素；生产 B=Bitmap），
 * 钉死五件事：单飞、缓存命中、代际丢弃（含 VmMailbox droppedStale）、trimTo 卸载、失败可重试。
 * 旁路守卫（provider 注入后 SpriteBitmapSource.legacyDecodeCount==0）在
 * `SpriteBitmapSourceProviderGuardTest` 单独钉。
 */
class SceneImagePipelineTest {

    private class TestContext(override val generation: Long) : VmApplyContext {
        override val console = NoopConsoleSink
        override val store = VariableStore()
    }

    private class FakeSource : com.kotera.port.core.async.resource.AssetSource {
        val reads = AtomicInteger(0)
        override fun read(key: AssetKey): ByteArray {
            reads.incrementAndGet()
            return ByteArray(0)
        }
    }

    private class FakeStaging : AssetStaging {
        val written = mutableMapOf<String, String>()
        val discarded = mutableListOf<String>()
        var commitResult: Boolean = true

        override fun write(key: AssetKey, value: Any): String {
            val token = "tmp-${key.keyId}-${written.size}"
            written[key.keyId] = token
            return token
        }

        override fun commit(key: AssetKey, stagingToken: String): Boolean = commitResult

        override fun discard(key: AssetKey, stagingToken: String) {
            discarded += "${key.keyId}:$stagingToken"
        }
    }

    private class FakeMount : AssetMountPort {
        val mounted = mutableMapOf<String, Any?>()
        val unmounted = mutableListOf<String>()

        override fun mount(key: AssetKey, value: Any?, generation: Long): Boolean {
            mounted[key.keyId] = value
            return true
        }

        override fun unmount(key: AssetKey, generation: Long, expected: Any?): Boolean {
            unmounted += key.keyId
            mounted.remove(key.keyId)
            return true
        }
    }

    private class Harness {
        val jobs = JobSystem(computeThreads = 2)
        val clock = VirtualClock()
        val scope = EngineScope.overJobSystem(jobs, clock = clock, graceMs = 200L)
        val mailbox = VmMailbox()
        val source = FakeSource()
        val staging = FakeStaging()
        val mount = FakeMount()
        val table = AssetTable(scope, mailbox, source, staging, mount)
        var currentGen: Long = 1L

        fun begin(generation: Long = 1L) {
            currentGen = generation
            scope.beginSession(generation)
        }

        fun provider(decoder: AssetDecoder<String>): AssetTableImageProvider<String> =
            AssetTableImageProvider(
                table = table,
                decoder = decoder,
                generation = { currentGen },
                keyMapper = ResourceKeyMapper { resource -> AssetKey("resources", resource) },
            )

        fun drainUntil(
            handle: com.kotera.port.core.async.resource.AssetHandle<*>,
            generation: Long = 1L,
            timeoutMs: Long = 5_000L,
        ) {
            val ctx = TestContext(generation)
            val deadline = System.nanoTime() + timeoutMs * 1_000_000L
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
    fun `同键并发 acquire N 次 decoder 只被调一次`() {
        val h = Harness()
        try {
            h.begin(1L)
            val entered = CountDownLatch(1)
            val gate = CountDownLatch(1)
            val calls = AtomicInteger(0)
            val decoder = AssetDecoder<String> {
                calls.incrementAndGet()
                entered.countDown()
                gate.await(2, TimeUnit.SECONDS)
                "v"
            }
            val provider = h.provider(decoder)
            val n = 8
            val threads = (1..n).map { Thread { provider.request("single.png") } }
            threads.forEach { it.start() }
            assertTrue("解码应已启动", entered.await(2, TimeUnit.SECONDS))
            gate.countDown()
            threads.forEach { it.join(2_000) }

            val key = AssetKey("resources", "single.png")
            val handle = h.table.get(key)!!
            h.drainUntil(handle)
            assertEquals("单飞：并发 N 次 acquire 只解码一次", 1, calls.get())
            assertEquals(AssetState.READY, handle.state)
            assertEquals("只挂载一次", 1, h.mount.mounted.size)
        } finally {
            h.shutdown()
        }
    }

    @Test
    fun `缓存命中 第二次请求不再解码 且拿到同一挂载产物`() {
        val h = Harness()
        try {
            h.begin(1L)
            val calls = AtomicInteger(0)
            val decoder = AssetDecoder<String> { calls.incrementAndGet(); "same" }
            val provider = h.provider(decoder)
            val key = AssetKey("resources", "cached.png")

            provider.request("cached.png")
            h.drainUntil(h.table.get(key)!!)
            assertEquals(1, calls.get())
            val firstMounted = h.mount.mounted[key.keyId]
            assertSame("same", firstMounted)

            // 第二次 acquire（READY 复用）：不重新解码。
            provider.request("cached.png")
            h.drainUntil(h.table.get(key)!!)
            assertEquals("READY 命中不得再次解码", 1, calls.get())
            assertSame("挂载产物必须是同一实例", firstMounted, h.mount.mounted[key.keyId])
            assertSame("same", h.table.get(key)!!.peek())

            // bitmap() 查询命中 READY 句柄的同一产物（泛型 B=String；生产 B=Bitmap 时返回位图），
            // 且不触发额外解码（peek 命中即返回，不调 request）。
            assertSame("缓存命中的 bitmap 查询必须返回同一挂载产物", "same", provider.bitmap("cached.png"))
            assertEquals(1, calls.get())
        } finally {
            h.shutdown()
        }
    }

    @Test
    fun `切代后旧代结果不挂载 新代同键正常 旧 envelope 被邮箱计 dropped`() {
        val h = Harness()
        try {
            h.begin(1L)
            val entered = CountDownLatch(1)
            val gate = CountDownLatch(1)
            val oldDecoder = AssetDecoder<String> {
                entered.countDown()
                gate.await(2, TimeUnit.SECONDS)
                "old"
            }
            val oldProvider = h.provider(oldDecoder)
            val key = AssetKey("resources", "gen.png")
            oldProvider.request("gen.png")
            assertTrue(entered.await(2, TimeUnit.SECONDS))

            // 切到 gen=2：scope 取消旧代在途协程。
            h.begin(2L)
            gate.countDown()
            waitUntil {
                val s = h.table.get(key)?.state
                s == AssetState.CANCELLED || s == AssetState.FAILED
            }
            // 旧代 mount 命令即使已入邮箱，也由 VmMailbox 代际闸丢弃，mount target 不被调。
            h.mailbox.drain(10L, TestContext(2L))
            assertTrue("旧代结果不得挂载", h.mount.mounted.isEmpty())
            val droppedAfterOld = h.mailbox.droppedStale()

            // 显式投一条旧代 envelope：gen=2 邮箱必须计 droppedStale 且不应用。
            val posted = h.mailbox.post(VmCommand { }, 1L)
            assertTrue(posted)
            val applied = h.mailbox.drain(10L, TestContext(2L))
            assertEquals(0, applied)
            assertEquals(
                "旧代 envelope 必须被 VmMailbox 计为 dropped",
                droppedAfterOld + 1L,
                h.mailbox.droppedStale(),
            )

            // 新代同键正常装载并挂载。
            val newDecoder = AssetDecoder<String> { "new" }
            val newProvider = h.provider(newDecoder)
            newProvider.request("gen.png")
            val newHandle = h.table.get(key)!!
            h.drainUntil(newHandle, generation = 2L)
            assertEquals(AssetState.READY, newHandle.state)
            assertEquals("new", h.mount.mounted[key.keyId])
        } finally {
            h.shutdown()
        }
    }

    @Test
    fun `trimTo 淘汰 READY 句柄走 unmount 且引用计数归零`() {
        val h = Harness()
        try {
            h.begin(1L)
            val provider = h.provider(AssetDecoder<String> { "v" })
            val key = AssetKey("resources", "trim.png")

            provider.request("trim.png")
            val handle = h.table.get(key)!!
            h.drainUntil(handle)
            assertEquals(AssetState.READY, handle.state)
            assertEquals("provider 不长期持有句柄，request 返回后引用应归还", 0, handle.count)
            assertEquals(1, h.mount.mounted.size)

            val evicted = h.table.trimTo(0L)
            assertEquals(1, evicted)
            assertNull("trimTo 后表内槽位移除", h.table.get(key))
            assertNull("淘汰后产物引用清空", handle.peek())

            h.mailbox.drain(10L, TestContext(1L))
            assertTrue("READY 淘汰必须经 VmCommand 走 unmount", h.mount.unmounted.contains(key.keyId))
            assertTrue(h.mount.mounted.isEmpty())
        } finally {
            h.shutdown()
        }
    }

    @Test
    fun `绘制期轮询对 FAILED 键退避 而显式 request 仍立刻重试`() {
        val h = Harness()
        try {
            h.begin(1L)
            val calls = AtomicInteger(0)
            val decoder = AssetDecoder<String> {
                val n = calls.incrementAndGet()
                if (n == 1) error("boom")
                "ok"
            }
            val provider = h.provider(decoder)
            val key = AssetKey("resources", "storm.png")

            provider.request("storm.png")
            h.drainUntil(h.table.get(key)!!)
            assertEquals(AssetState.FAILED, h.table.get(key)!!.state)
            assertEquals(1, calls.get())

            // 绘制期每帧轮询：退避窗口内不得再发起装载（旧口径 = 每帧一次整图解码）。
            repeat(5) { assertNull(provider.bitmap("storm.png")) }
            assertEquals("FAILED 键在退避窗口内不得被每帧重请", 1, calls.get())
            assertTrue("退避不得改变句柄状态", h.table.get(key)!!.state == AssetState.FAILED)

            // 显式 request：按需重试语义不受退避约束（失败可重试的既有契约）。
            provider.request("storm.png")
            h.drainUntil(h.table.get(key)!!)
            assertEquals(AssetState.READY, h.table.get(key)!!.state)
            assertEquals(2, calls.get())
        } finally {
            h.shutdown()
        }
    }

    @Test
    fun `解码失败句柄 FAILED 可见 再 acquire 只再解一次 不永不再试`() {
        val h = Harness()
        try {
            h.begin(1L)
            val calls = AtomicInteger(0)
            val decoder = AssetDecoder<String> {
                val n = calls.incrementAndGet()
                if (n == 1) error("boom")
                "ok"
            }
            val provider = h.provider(decoder)
            val key = AssetKey("resources", "retry.png")

            provider.request("retry.png")
            val first = h.table.get(key)!!
            h.drainUntil(first)
            assertEquals(AssetState.FAILED, first.state)
            assertNotNull(first.error, "FAILED 诊断原因必须可见")
            assertEquals(1, calls.get())

            // 再 acquire：FAILED 槽位被移除重发，只再解一次（不是每次查询都重解）。
            provider.request("retry.png")
            val second = h.table.get(key)!!
            h.drainUntil(second)
            assertEquals(AssetState.READY, second.state)
            assertEquals(2, calls.get())

            // READY 后第三次请求命中缓存，不再解码。
            provider.request("retry.png")
            h.drainUntil(h.table.get(key)!!)
            assertEquals(2, calls.get())
        } finally {
            h.shutdown()
        }
    }
}
