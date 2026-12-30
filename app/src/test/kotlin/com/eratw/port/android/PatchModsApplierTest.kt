package com.eratw.port.android

import com.kotera.port.core.update.Artifact
import com.kotera.port.core.update.ModPatchChannel
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PATCH-AUTO 的 apply 前四道闸（`PatchModsApplier.precheckBytes`，纯函数、无 Android 依赖）。
 *
 * 覆盖点 = 契约 §2-2 的 fail-closed 纪律：sha / 大小 / 成品包形态 / 包内身份任一不过都返回丢弃
 * 原话且**不交回配对**（落盘路径因此不可能被触达）；四道全过才把配对原样交回。
 * 成功路径（三件套落盘 + 记账 + 热换装入队）依赖真实磁盘与热换装队列，留给集成面，不在本闸。
 */
class PatchModsApplierTest {

    private val pkg = "demo.mod"
    private val payload = "hello-patch".toByteArray()
    private val goodSha = MessageDigest.getInstance("SHA-256")
        .digest(payload)
        .joinToString("") { "%02x".format(it) }

    private fun entry(sha: String = goodSha, size: Long = payload.size.toLong()) =
        ModPatchChannel(pkg, 3L, Artifact("demo.erbm", size, sha))

    private fun pair(stem: String) =
        ModFinC3PackagedImport.PackagedPair(stem, ByteArray(0), ByteArray(0))

    @Test
    fun 摘要不符时丢弃且不交配对() {
        val out = PatchModsApplier.precheckBytes(pkg, payload, pair(pkg), entry(sha = "00".repeat(32)))
        assertNotNull(out.rejection)
        assertTrue(out.rejection!!.contains("sha"))
        assertNull("丢弃时绝不把配对交给落盘路径", out.pair)
    }

    @Test
    fun 大小不符时丢弃且不交配对() {
        val out = PatchModsApplier.precheckBytes(pkg, payload, pair(pkg), entry(size = payload.size + 1L))
        assertNotNull(out.rejection)
        assertTrue(out.rejection!!.contains("大小"))
        assertNull(out.pair)
    }

    @Test
    fun 非成品包形态时丢弃() {
        val out = PatchModsApplier.precheckBytes(pkg, payload, null, entry())
        assertNotNull(out.rejection)
        assertTrue(out.rejection!!.contains("成品包形态"))
        assertNull(out.pair)
    }

    @Test
    fun 包内身份与清单不符时丢弃() {
        val out = PatchModsApplier.precheckBytes(pkg, payload, pair("other.mod"), entry())
        assertNotNull(out.rejection)
        assertTrue(out.rejection!!.contains("身份不符"))
        assertNull(out.pair)
    }

    @Test
    fun 四道闸全过时原样交回配对() {
        val good = pair(pkg)
        val out = PatchModsApplier.precheckBytes(pkg, payload, good, entry())
        assertNull(out.rejection)
        assertEquals("全过时必须把配对交给落盘路径", good, out.pair)
    }
}
