package com.eratw.port.platform.async.assets

import com.kotera.port.core.async.resource.AssetKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [InMemoryAssetStaging] 的事务语义（2026-12-06 审计 A-1 的落地实现）。
 *
 * 这条链的回归面是「位图产物不得被序列化器判死」：生产装配把手写暂存换成内存暂存后，
 * AssetTable 的第 3 步不再抛 `IllegalArgumentException`。本测试钉的是**语义等价**那一半 ——
 * 令牌换代、一次性提交、只作废当前令牌，三条与 [AssetFileStaging] 逐条对齐，
 * 换实现不换契约。
 */
class InMemoryAssetStagingTest {

    private val key = AssetKey("game", "resources/img/立ち絵/さくや.png")

    @Test
    fun `写入后可提交一次 重复提交失败`() {
        val staging = InMemoryAssetStaging()
        val token = staging.write(key, Any())
        assertTrue("首次提交应成功", staging.commit(key, token))
        assertFalse(
            "同一令牌只能提交一次（对齐磁盘实现的 rename 一次性）",
            staging.commit(key, token),
        )
        assertEquals(0, staging.liveTokenCount())
    }

    @Test
    fun `同键重写换代 迟到的旧令牌提交一律失败`() {
        val staging = InMemoryAssetStaging()
        val old = staging.write(key, "v1")
        val fresh = staging.write(key, "v2")
        assertFalse("旧令牌不得覆盖新产物", staging.commit(key, old))
        assertTrue("新令牌应可提交", staging.commit(key, fresh))
    }

    @Test
    fun `丢弃只作废当前令牌 不影响换代后的新产物`() {
        val staging = InMemoryAssetStaging()
        val old = staging.write(key, "v1")
        val fresh = staging.write(key, "v2")
        staging.discard(key, old)
        assertTrue("丢旧令牌不能把新令牌一起丢掉", staging.commit(key, fresh))
        staging.discard(key, "mem-does-not-exist")
        assertEquals(0, staging.liveTokenCount())
    }
}
