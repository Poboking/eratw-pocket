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
    fun `盘面指纹去重：同一份盘面只重建一次`() {
        val pkg = "kojo-hot-fp"
        ModHotChangeRequests.markApplied(pkg, "fp1")
        // 观察者与写盘方各自入队同一份盘面：已生效读数直接拒收。
        assertFalse(ModHotChangeRequests.submit(ModHotChangeRequests.Request.Update(pkg, "fp1")))
        // 盘面真变了才收。
        assertTrue(ModHotChangeRequests.submit(ModHotChangeRequests.Request.Update(pkg, "fp2")))
        assertEquals(listOf(pkg), ModHotChangeRequests.drain().map { it.packageId })
        // 动作触发（不带指纹）不受去重影响：设置页换版本永远能入队。
        assertTrue(ModHotChangeRequests.submit(ModHotChangeRequests.Request.Update(pkg)))
        ModHotChangeRequests.drain()
    }

    @Test
    fun `drain 丢弃已被另一条路追平的盘面请求`() {
        val pkg = "kojo-hot-fp-drain"
        assertTrue(ModHotChangeRequests.submit(ModHotChangeRequests.Request.Update(pkg, "fp-a")))
        // 入队后、本拍之前，市场链用同一份盘面生效了：消费端再对一次读数。
        ModHotChangeRequests.markApplied(pkg, "fp-a")
        assertTrue(ModHotChangeRequests.drain().isEmpty())
        // 其它包不受牵连。
        assertTrue(ModHotChangeRequests.submit(ModHotChangeRequests.Request.Update("kojo-hot-fp-other", "x")))
        assertEquals(
            listOf("kojo-hot-fp-other"),
            ModHotChangeRequests.drain().map { it.packageId },
        )
    }

    @Test
    fun `卸载生效后忘掉读数，同名包能再热生效`() {
        val pkg = "kojo-hot-fp-reinstall"
        ModHotChangeRequests.markApplied(pkg, "same")
        assertEquals("same", ModHotChangeRequests.appliedFingerprint(pkg))
        assertFalse(ModHotChangeRequests.submit(ModHotChangeRequests.Request.Update(pkg, "same")))
        // 卸载生效：读数作废（cp -a 保住 mtime 也要能热生效）。
        ModHotChangeRequests.forgetApplied(pkg)
        assertNull(ModHotChangeRequests.appliedFingerprint(pkg))
        assertTrue(ModHotChangeRequests.submit(ModHotChangeRequests.Request.Update(pkg, "same")))
        ModHotChangeRequests.drain()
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
        assertTrue(
            "只在联动真删掉产物（Cleaned）时才热摘（经 marketUninstallEffect 归一）",
            settings.contains("marketUninstallEffect(rec.kind, hotPackageId, syncOutcome)"),
        )
    }

    @Test
    fun `盘面热更新（MODHOT-1）接线与边界`() {
        val host = sourceOf("GameHost.kt")
        assertTrue("装载前必须起观察者", host.contains("startModDirWatch(gameRoot)"))
        assertTrue("观察者只对已装载的包入队", host.contains("loadedModPackages = fresh.modLinkOrderIds.toSet()"))
        assertTrue("生效后必须记账盘面指纹", host.contains("recordApplied(request, capturedFingerprint)"))
        assertTrue("重建记账必须用提交前量到的指纹", host.contains("pending.fingerprints[it.packageId]"))
        assertTrue("卸载生效必须忘掉读数", host.contains("forgetApplied(request.packageId)"))
        assertTrue("追加生效后必须刷新装载面", host.contains("loadedModPackages + request.packageId"))
        assertTrue("清场必须收观察者", host.contains("modDirWatch?.close()"))
        assertTrue("release 开关走标记文件族", host.contains("MOD_WATCH_MARKER"))

        val watch = sourceOf("ModDirWatch.kt")
        assertTrue("只入队换版本请求，不自己重建", watch.contains("Request.Update("))
        assertTrue("请求必须带盘面指纹", watch.contains("fingerprint = ModDiskFingerprint.of("))
        assertTrue("半成品不入队", watch.contains("ModDiskFingerprint.isComplete("))
        assertTrue("装配层不碰会话视图", !watch.contains("rebuildModViews"))
        assertTrue("装配层不直连后台管线", !watch.contains("hotChangePipeline"))
    }
}
