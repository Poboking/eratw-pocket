package com.eratw.port.platform.async.assets

import com.kotera.port.core.async.resource.AssetKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [AssetStagingTokens] 纯函数单测（ASYNC-C3 Staging 拆层）。
 *
 * 钉死 SHA-256 token 的稳定性 / 定长 / hex 字符集 / 键间差异，以及 token 白名单与
 * canonical 前缀校验；文件系统提交 / 回滚行为在 [AssetFileStagingTest]。
 */
class AssetStagingTokenTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `同 key 稳定 token 长度 32 且全小写 hex`() {
        val key = AssetKey("mods", "a.png")

        val first = AssetStagingTokens.stableToken(key)
        val second = AssetStagingTokens.stableToken(key)

        assertEquals(first, second)
        assertEquals(32, first.length)
        assertTrue("token 必须是 32 位小写 hex：$first", first.matches(Regex("[0-9a-f]{32}")))
    }

    @Test
    fun `不同 key 产生不同 token`() {
        val a = AssetStagingTokens.stableToken(AssetKey("mods", "a.png"))
        val b = AssetStagingTokens.stableToken(AssetKey("mods", "b.png"))
        val c = AssetStagingTokens.stableToken(AssetKey("patch", "a.png"))

        assertTrue("path 不同 token 应不同", a != b)
        assertTrue("mount 不同 token 应不同", a != c)
    }

    @Test
    fun `非法 token 被拒`() {
        listOf(
            "../x", "a/b", "a\\b", "", " ", ".", "..", "a/../b", "x/y",
        ).forEach { bad ->
            assertFalse("token=$bad 必须判非法", AssetStagingTokens.isValidToken(bad))
        }
    }

    @Test
    fun `合法 token 放行`() {
        listOf("abc123", "a.b-c_d", "0123456789abcdef").forEach { good ->
            assertTrue("token=$good 应合法", AssetStagingTokens.isValidToken(good))
        }
    }

    @Test
    fun `canonical 前缀校验 根内放行 根外拒绝`() {
        val root = temp.newFolder("staging")
        val inside = File(root, "abc123")
        inside.writeText("x")
        assertTrue(AssetStagingTokens.isWithinRoot(root.canonicalPath, inside))

        val outside = File(temp.root, "outside")
        outside.writeText("y")
        assertFalse(AssetStagingTokens.isWithinRoot(root.canonicalPath, outside))
    }
}
