package com.eratw.port.android

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 口上包热变更（热启用 / 换版本 / 热摘除）的接线判据：
 * - 单一队列 FIFO、回流不丢、结果通道按包回填；
 * - Add 需两件产物存在，Update / Remove 恒接收；
 * - 页边界消费端在 GameHost（尾段帧守卫 + 生产装配入口 + 声明面闸 + 失败回退）；
 * - 三处入口（市场启用 / 市场更新 / 卸载）都真把请求送进队列。
 */
class ModHotChangeWiringTest {

    @After
    fun cleanup() {
        ModHotChangeRequests.drain().forEach { ModHotChangeRequests.clear(it.packageId) }
    }

    private fun sourceOf(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/com/eratw/port/android/$name"),
            File("../app/src/main/kotlin/com/eratw/port/android/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到 $name（试了 ${candidates.joinToString { it.path }}）")
        return file.readText(Charsets.UTF_8).replace("\r\n", "\n")
    }

    @Test
    fun `队列 FIFO 且回流不丢`() {
        ModHotChangeRequests.submit(ModHotChangeRequests.Request.Remove("kojo-aaaa"))
        ModHotChangeRequests.submit(ModHotChangeRequests.Request.Update("kojo-bbbb"))
        val first = ModHotChangeRequests.drain()
        assertEquals(listOf("kojo-aaaa", "kojo-bbbb"), first.map { it.packageId })
        ModHotChangeRequests.requeue(first.first())
        val second = ModHotChangeRequests.drain()
        assertEquals(listOf("kojo-aaaa"), second.map { it.packageId })
        assertTrue(ModHotChangeRequests.drain().isEmpty())
    }

    @Test
    fun `Add 需两件产物存在而 Update Remove 恒接收`() {
        assertFalse(
            ModHotChangeRequests.submit(
                ModHotChangeRequests.Request.Add(
                    "kojo-missing",
                    File("no-such.manifest"),
                    File("no-such.erbm"),
                ),
            ),
        )
        val manifest = File.createTempFile("kojo", ".manifest").apply { deleteOnExit() }
        val module = File.createTempFile("kojo", ".erbm").apply { deleteOnExit() }
        assertTrue(
            ModHotChangeRequests.submit(
                ModHotChangeRequests.Request.Add("kojo-installed", manifest, module),
            ),
        )
        assertTrue(ModHotChangeRequests.submit(ModHotChangeRequests.Request.Update("kojo-up")))
        assertTrue(ModHotChangeRequests.submit(ModHotChangeRequests.Request.Remove("kojo-rm")))
        ModHotChangeRequests.drain()
    }

    @Test
    fun `结果通道按包回填与清理`() {
        ModHotChangeRequests.publishResult("kojo-bbbb", ModHotOutcome.Applied)
        assertEquals(ModHotOutcome.Applied, ModHotChangeRequests.resultOf("kojo-bbbb"))
        ModHotChangeRequests.clear("kojo-bbbb")
        assertNull(ModHotChangeRequests.resultOf("kojo-bbbb"))
    }

    @Test
    fun `页边界消费与三处变更入口都接线`() {
        val host = sourceOf("GameHost.kt")
        assertTrue("页边界必须消费单一热变更队列", host.contains("drainHotChangeRequests(fresh)"))
        assertTrue("重建必须先过尾段帧守卫", host.contains("hasActiveFramesAtOrAbove(baseCount)"))
        assertTrue("重建必须走生产装配入口且不动盘", host.contains("skipOrphanGc = true"))
        assertTrue("换版本必须过声明面无新增闸", host.contains("declarationFree"))
        assertTrue("链装配必须交后台管线", host.contains("submitHotRebuild"))
        assertTrue("后台结果必须在 VM 线程发布", host.contains("publishCompletedHotRebuild"))
        assertTrue("失败必须回退「下次进入游戏生效」口径", host.contains("ModHotOutcome.Fallback"))
        assertTrue("重建回退必须置重开标记", host.contains("setModRestartPending"))
        assertTrue("结果协议必须是类型化枚举，不是裸字符串", host.contains("ModHotOutcome.Applied"))

        val kojo = sourceOf("KojoManageCard.kt")
        assertTrue("口上卡卸载必须入队热摘除", kojo.contains("ModHotChangeRequests.Request.Remove"))

        val settings = sourceOf("SettingsActivity.kt")
        assertTrue("市场启用必须入队热追加", settings.contains("ModHotChangeRequests.Request.Add"))
        assertTrue("市场更新必须入队热换版本", settings.contains("ModHotChangeRequests.Request.Update"))
        assertTrue("市场卸载联动后必须入队热摘除", settings.contains("ModHotChangeRequests.Request.Remove"))
        assertTrue("只在联动真删掉产物（Cleaned）时才热摘", settings.contains("BridgeSyncOutcome.Cleaned"))
    }
}
