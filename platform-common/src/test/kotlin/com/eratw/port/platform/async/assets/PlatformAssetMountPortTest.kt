package com.eratw.port.platform.async.assets

import com.kotera.port.core.async.resource.AssetKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PlatformAssetMountPort] 纯 JVM 单测（ASYNC-C2 MountPort 端口）。
 *
 * 钉死：未注册 target 显式 false + 诊断（不假装成功）；代际不符直接 false 且不转发；
 * 代际相符才转发 mount/unmount；target 返回 false 时端口回 false。
 */
class PlatformAssetMountPortTest {

    private val key = AssetKey("assets", "a.png")
    private val diagnostics = mutableListOf<String>()
    private var currentGen = 1L

    private class FakeTarget : AssetMountTarget {
        val mounted = mutableListOf<Pair<AssetKey, Long>>()
        val unmounted = mutableListOf<Pair<AssetKey, Long>>()
        var mountResult: Boolean = true

        override fun mount(key: AssetKey, value: Any?, generation: Long): Boolean {
            mounted += key to generation
            return mountResult
        }

        override fun unmount(key: AssetKey, generation: Long, expected: Any?) {
            unmounted += key to generation
        }
    }

    private fun port(target: AssetMountTarget? = null): PlatformAssetMountPort {
        val p = PlatformAssetMountPort(
            currentGeneration = { currentGen },
            diagnosticSink = { diagnostics += it },
        )
        target?.let { p.register(it) }
        return p
    }

    @Test
    fun `未注册 target 时 mount 返回 false 并写诊断 不假装成功`() {
        val p = port()
        assertFalse(p.mount(key, "bitmap", 1L))
        assertTrue(diagnostics.any { it.contains("未注册 AssetMountTarget") })
    }

    @Test
    fun `代际不符直接 false 且不转发 target`() {
        val target = FakeTarget()
        val p = port(target)
        currentGen = 2L

        assertFalse(p.mount(key, "bitmap", 1L))
        assertTrue("旧代际不得转发给 target", target.mounted.isEmpty())
        assertTrue(diagnostics.any { it.contains("代际不符") })

        // unmount 代际不符同样不转发。
        assertFalse(p.unmount(key, 1L, null))
        assertTrue(target.unmounted.isEmpty())
    }

    @Test
    fun `代际相符时转发 mount 与 unmount`() {
        val target = FakeTarget()
        val p = port(target)
        currentGen = 1L

        assertTrue(p.mount(key, "bitmap", 1L))
        assertEquals(listOf(key to 1L), target.mounted)

        assertTrue(p.unmount(key, 1L, null))
        assertEquals(listOf(key to 1L), target.unmounted)
    }

    @Test
    fun `target 返回 false 时端口回 false`() {
        val target = FakeTarget().apply { mountResult = false }
        val p = port(target)
        currentGen = 1L

        assertFalse(p.mount(key, "bitmap", 1L))
        assertEquals(1, target.mounted.size)
    }

    @Test
    fun `target 抛异常折成 false 不静默成功 且写诊断`() {
        val throwing = object : AssetMountTarget {
            override fun mount(key: AssetKey, value: Any?, generation: Long): Boolean =
                throw IllegalStateException("TARGET_BOOM")

            override fun unmount(key: AssetKey, generation: Long, expected: Any?) = Unit
        }
        val p = port(throwing)
        currentGen = 1L

        assertFalse(p.mount(key, "bitmap", 1L))
        assertTrue("target 异常必须被端口捕获并记诊断",
            diagnostics.any { it.contains("AssetMountTarget.mount 异常") })
    }

    @Test
    fun `注销后不再转发`() {
        val target = FakeTarget()
        val p = port(target)
        p.unregister()
        currentGen = 1L

        assertFalse(p.mount(key, "bitmap", 1L))
        assertTrue(target.mounted.isEmpty())
    }
}
