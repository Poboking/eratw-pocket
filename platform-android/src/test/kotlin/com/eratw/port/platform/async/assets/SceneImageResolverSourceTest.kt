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
import com.kotera.port.core.vars.VariableStore
import com.eratw.port.platform.image.GameImageFiles
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * ASYNC-P2 收口复核问题 1 桌面 JVM 验收：裸资源名经 [ResourceNameResolver]
 * （真 [GameImageFiles] 同源索引）→ GAME 键 → 真 [AndroidAssetSource.forGameRoot]
 * 文件根读到真字节；resolver 解不到的名字返回 null 且 provider 不触发 load。
 *
 * 不碰像素：decoder 产物为 String，只记录收到的字节；assetReader 传 null（走文件根）。
 */
class SceneImageResolverSourceTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class TestContext(override val generation: Long) : VmApplyContext {
        override val console = NoopConsoleSink
        override val store = VariableStore()
    }

    private class MemStaging : AssetStaging {
        override fun write(key: AssetKey, value: Any): String = "tok"
        override fun commit(key: AssetKey, stagingToken: String): Boolean = true
        override fun discard(key: AssetKey, stagingToken: String) = Unit
    }

    private class RecordingMount : AssetMountPort {
        val mounted = mutableListOf<AssetKey>()
        override fun mount(key: AssetKey, value: Any?, generation: Long): Boolean {
            mounted += key
            return true
        }

        override fun unmount(key: AssetKey, generation: Long, expected: Any?): Boolean = true
    }

    private fun AssetState.isTerminal(): Boolean =
        this == AssetState.READY || this == AssetState.FAILED || this == AssetState.CANCELLED

    private fun drain(table: AssetTable, key: AssetKey, mailbox: VmMailbox) {
        val handle = table.get(key)!!
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!handle.state.isTerminal() && System.nanoTime() < deadline) {
            mailbox.drain(10L, TestContext(1L))
            Thread.sleep(5)
        }
        mailbox.drain(10L, TestContext(1L))
    }

    @Test
    fun `裸名经 resolver 到 GAME 键 真从文件源读到字节 解不到不触发 load`() {
        val gameRoot = temp.newFolder("game")
        val imgDir = File(gameRoot, "resources/xx").apply { mkdirs() }
        val payload = byteArrayOf(0x89.toByte(), 0x50.toByte(), 0x4E.toByte(), 0x47.toByte(), 1, 2, 3)
        File(imgDir, "顔絵_a.png").writeBytes(payload)
        // 直接在 gameRoot 根放一张带扩展名的图，验证 GAME 单根也覆盖「根下直查」形态。
        File(gameRoot, "title.webp").writeBytes(byteArrayOf(9, 8, 7))

        val jobs = JobSystem(computeThreads = 2)
        val clock = VirtualClock()
        val scope = EngineScope.overJobSystem(jobs, clock = clock, graceMs = 200L)
        val mailbox = VmMailbox()
        val source = AndroidAssetSource.forGameRoot(null, gameRoot)
        val mount = RecordingMount()
        val table = AssetTable(scope, mailbox, source, MemStaging(), mount)
        val imageFiles = GameImageFiles(gameRoot)
        val decodedBytes = mutableListOf<ByteArray>()
        val decoder = AssetDecoder<String> { bytes ->
            decodedBytes += bytes
            "png"
        }
        var generation = 1L
        val keyMapper = GameRootResourceKeyMapper(imageFiles, gameRoot)
        val provider = AssetTableImageProvider(
            table = table,
            decoder = decoder,
            generation = { generation },
            keyMapper = keyMapper,
        )

        try {
            scope.beginSession(1L)

            // ① 裸名（无扩展名）经 GameImageFiles 索引 stem 命中 → GAME 键 → source 真读字节。
            provider.request("顔絵_a")
            val key = AssetKey(AssetSourceMounts.GAME, "resources/xx/顔絵_a.png")
            drain(table, key, mailbox)
            assertEquals(AssetState.READY, table.get(key)!!.state)
            assertArrayEquals("decoder 必须收到 source 读出的真实文件字节", payload, decodedBytes.single())
            assertTrue("READY 后必须经 mount 端口挂载", mount.mounted.contains(key))
            // 直接对 source 用同一 GAME 键读，双重证明键映射到了真文件。
            assertArrayEquals(payload, source.read(key))
            assertEquals("png", provider.bitmap("顔絵_a"))

            // 根目录带扩展名直查形态也走 GAME 根（locate 的 gameRoot/<key> 兜底）。
            provider.request("title.webp")
            val rootKey = AssetKey(AssetSourceMounts.GAME, "title.webp")
            drain(table, rootKey, mailbox)
            assertEquals(AssetState.READY, table.get(rootKey)!!.state)

            // ② resolver 解不到的裸名：bitmap 返回 null，且不触发 load（decoder / request 计数不增）。
            val decodedBefore = decodedBytes.size
            val requestsBefore = provider.requestCount()
            val miss = provider.bitmap("不存在的裸名_zzz_xyz")
            assertNull("resolver miss 时 provider 必须返回 null（不新造缺图语义）", miss)
            assertEquals("resolver miss 不得触发解码", decodedBefore, decodedBytes.size)
            assertEquals("resolver miss 不得触发 request/load", requestsBefore, provider.requestCount())
        } finally {
            scope.close()
            jobs.shutdown(200L)
        }
    }
}
