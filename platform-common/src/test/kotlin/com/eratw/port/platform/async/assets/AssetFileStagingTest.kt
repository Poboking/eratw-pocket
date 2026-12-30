package com.eratw.port.platform.async.assets

import com.kotera.port.core.async.resource.AssetKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [AssetFileStaging] 纯 JVM 单测（ASYNC-C2 Staging 端口）。
 *
 * 钉死：write→commit 正式文件存在且暂存消失；write→discard 暂存消失且正式文件未创建；
 * commit 失败（正式目标为目录，复用 AtomicFile 守卫）正式指针不变；同 key 重复写覆盖；
 * 恶意 key 路径被哈希成暂存目录内文件名（不穿越）。
 */
class AssetFileStagingTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var staging: File
    private lateinit var store: File
    private lateinit var stagingPort: AssetFileStaging

    private fun setUp() {
        staging = temp.newFolder("staging")
        store = temp.newFolder("store")
        stagingPort = AssetFileStaging(staging, store)
    }

    private fun formalFile(key: AssetKey): File =
        File(store, AssetFileStaging.stableToken(key) + AssetFileStaging.STORE_SUFFIX)

    @Test
    fun `write 后 commit 正式文件存在且暂存消失`() {
        setUp()
        val key = AssetKey("mods", "a.png")
        val payload = "hello-staging".toByteArray()

        val token = stagingPort.write(key, payload)
        assertTrue("write 后暂存文件应存在", File(staging, token).isFile)

        assertTrue(stagingPort.commit(key, token))

        val formal = formalFile(key)
        assertTrue("commit 后正式文件应存在", formal.isFile)
        assertArrayEquals(payload, formal.readBytes())
        assertFalse("commit 成功后暂存文件应删除", File(staging, token).exists())
    }

    @Test
    fun `write 后 discard 暂存消失且正式文件未创建`() {
        setUp()
        val key = AssetKey("mods", "b.png")
        val token = stagingPort.write(key, byteArrayOf(1, 2))
        assertTrue(File(staging, token).isFile)

        stagingPort.discard(key, token)

        assertFalse("discard 后暂存文件应删除", File(staging, token).exists())
        assertFalse("discard 不得创建正式文件", formalFile(key).exists())
    }

    @Test
    fun `commit 失败时正式指针不变 暂存保留`() {
        setUp()
        val key = AssetKey("mods", "dir-target")
        val token = stagingPort.write(key, byteArrayOf(9, 9, 9))
        val formal = formalFile(key)
        // 把正式目标做成已存在目录：AtomicFile 守卫会在动正式文件前抛错。
        assertTrue(formal.mkdir())

        val ok = stagingPort.commit(key, token)

        assertFalse("目标为目录时 commit 必须返回 false", ok)
        assertTrue("正式指针（目录）必须原样保留", formal.isDirectory)
        assertTrue("commit 失败不得删暂存，交由 AssetTable 调 discard", File(staging, token).isFile)
    }

    @Test
    fun `同一 key 的两笔装载各得独立暂存 互不覆盖也不互相删除`() {
        setUp()
        val key = AssetKey("mods", "repeat")
        val first = stagingPort.write(key, "one".toByteArray())
        val second = stagingPort.write(key, "two-longer".toByteArray())
        assertNotEquals("同 key 的两笔装载必须拿不同 token（否则迟到 discard 会删掉别人的暂存）", first, second)
        assertTrue("第一笔的暂存写完后应仍在", File(staging, first).isFile)
        assertTrue("第二笔的暂存应独立存在", File(staging, second).isFile)

        // 两笔各自 commit 自己的那份：旧实现共用同一个文件，先 commit 的那笔会拿到后来的字节。
        assertTrue(stagingPort.commit(key, first))
        assertArrayEquals("第一笔必须提交自己的字节", "one".toByteArray(), formalFile(key).readBytes())
        assertTrue("第一笔 commit 不得动第二笔的暂存", File(staging, second).isFile)

        assertTrue(stagingPort.commit(key, second))
        assertArrayEquals("第二笔提交自己的字节", "two-longer".toByteArray(), formalFile(key).readBytes())
        assertFalse("两笔暂存都应在 commit 后删除", File(staging, first).exists() || File(staging, second).exists())
    }

    @Test
    fun `旧尝试的迟到 discard 删不掉新尝试的暂存`() {
        setUp()
        val key = AssetKey("mods", "relaunch")
        val stale = stagingPort.write(key, "old-attempt".toByteArray())
        val fresh = stagingPort.write(key, "new-attempt".toByteArray())

        stagingPort.discard(key, stale) // 旧协程取消时迟到的收回

        assertTrue("新尝试的暂存必须还在", File(staging, fresh).isFile)
        assertTrue("新尝试仍能正常 commit", stagingPort.commit(key, fresh))
        assertArrayEquals("new-attempt".toByteArray(), formalFile(key).readBytes())
    }

    @Test
    fun `恶意 key 路径被哈希 暂存文件不逃出暂存根`() {
        setUp()
        val evil = AssetKey("mods", "../../../etc/passwd")
        val token = stagingPort.write(evil, byteArrayOf(1))

        val staged = File(staging, token)
        assertTrue("暂存文件应落在 stagingRoot 内（token 为 hex）", staged.isFile)
        assertFalse("不得在 temp 根下创建 etc 目录", File(temp.root, "etc").exists())
        assertFalse("token 不得含路径分隔符", token.contains('/') || token.contains('\\'))
    }

    @Test
    fun `discard 非法 token 不抛异常`() {
        setUp()
        stagingPort.discard(AssetKey("mods", "x"), "../escape")
        stagingPort.discard(AssetKey("mods", "x"), "")
        stagingPort.discard(AssetKey("mods", "x"), "no/such/file")
        // 无异常即通过。
    }

    @Test
    fun `commit 非法 token 返回 false 且不创建正式文件`() {
        setUp()
        val key = AssetKey("mods", "illegal-token")
        listOf("../x", "a/b", "", "a\\b", "..").forEach { bad ->
            assertFalse("非法 token=$bad 的 commit 必须返回 false", stagingPort.commit(key, bad))
        }
        assertFalse("非法 token 不得在正式区产生文件", formalFile(key).exists())
    }

    @Test
    fun `commit 不存在的暂存文件返回 false 且不创建正式文件`() {
        setUp()
        val key = AssetKey("mods", "missing-staging")

        assertFalse(stagingPort.commit(key, "deadbeefdeadbeef"))

        assertFalse(formalFile(key).exists())
    }
}
