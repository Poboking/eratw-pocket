package com.eratw.port.android

import com.kotera.port.core.compat.NativePluginData
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NativePlugin 运行期装配（[NativePluginWiring]）的行为闸。
 *
 * 重构前的同名测试读 `MainActivity.kt` 的源码字符串，钉的是「某个 private 函数里出现了
 * 哪些字面量」—— 那种断言在重构时必碎，也证明接线没有可测接缝。现在装配收敛到
 * [NativePluginWiring]，本测试直接判它的**行为**：
 *
 * 1. 清单里每个插件都必须登记运行期适配器（漏了 ⇒ 原生方法缺席位静默空转，玩家零报错）；
 * 2. 清单声明的 18 个原生方法齐备（261220 适配只经三平台端口接入 core）；
 * 3. 插件展示名三语齐备、未映射 id 直接炸（AGENTS §6）；
 * 4. 未登记插件经装配表转发时保持显式日志（由源码/装配契约约束，不静默）。
 *
 * 壳层只留两条**架构**断言：`MainActivity` 只转发一行，不许再长出 AI 专属装配代码
 * （AGENTS §2 铁律 11）；设置页骨架不认识任何插件名。
 */
class NativePluginWiringTest {

    private fun sourceOf(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/com/eratw/port/android/$name"),
            File("../app/src/main/kotlin/com/eratw/port/android/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到 $name（试了 ${candidates.joinToString { it.path }}）")
        // 工作树可能是 CRLF（Windows autocrlf 检出）：统一成 LF 再做索引与子串断言，
        // 否则 `\n}\n` 这类带换行的标记在 CRLF 检出上永远匹配不到，indexOf 返回 -1
        // 直接把 substring 打越界（2026-12-03 实测）。
        return file.readText(Charsets.UTF_8).replace("\r\n", "\n")
    }

    @Test
    fun `清单每个插件都登记了运行期适配器`() {
        assertEquals(
            "清单新增插件却忘了登记适配器 ⇒ 原生方法运行期缺席位静默空转，玩家看不到任何报错；" +
                "同时改 NativePluginData 与 NativePluginWiring.ADAPTER_IDS",
            NativePluginData.PLUGINS.map { it.id }.toSet(),
            NativePluginWiring.ADAPTER_IDS,
        )
    }

    @Test
    fun `清单声明的 18 个原生方法齐备`() {
        assertEquals(
            "AI 对话补丁 261220 原生方法必须全量声明（18 个）",
            18,
            NativePluginData.PLUGINS.flatMap { it.nativeMethods }.toSet().size,
        )
    }

    @Test
    fun `未登记适配器在装配表中不静默降级`() {
        val src = sourceOf("NativePluginWiring.kt")
        assertTrue("适配器表必须维护 ADAPTER_IDS 集合", src.contains("ADAPTER_IDS"))
        assertTrue("未登记适配器必须显式告警", src.contains("未登记运行期适配器"))
        assertTrue("装配入口只吃 gameRoot（配置已回归游戏内菜单）", src.contains("fun methods(gameRoot: String)"))
    }

    @Test
    fun `插件展示名三语齐备且不复述裸 id`() {
        for (lang in SettingsLanguage.entries) {
            val name = PluginConfigPanels.displayName(NATIVE_PLUGIN_AI_CHAT, lang)
            assertTrue("$lang 档展示名为空", name.isNotBlank())
            assertTrue("$lang 档展示名不得回退裸 id", name != NATIVE_PLUGIN_AI_CHAT)
        }
    }

    @Test
    fun `未映射插件 id 直接炸 不让裸 id 上屏`() {
        for (lang in SettingsLanguage.entries) {
            assertThrows(IllegalStateException::class.java) {
                PluginConfigPanels.displayName("no-such-plugin", lang)
            }
        }
    }

    @Test
    fun `壳层只转发 不再长出插件专属装配代码`() {
        val src = sourceOf("MainActivity.kt")
        val at = src.indexOf("private fun nativePluginMethods(")
        assertTrue("MainActivity 必须有 nativePluginMethods 转发点", at >= 0)
        val body = src.substring(at, src.indexOf("private fun startGameOrDemo", at))
        assertTrue("壳层必须委托 NativePluginWiring.methods", body.contains("NativePluginWiring.methods("))
        // 这些是重构前长在 MainActivity 里的 AI 专属装配物：再出现就是把耦合塞回壳层。
        for (leak in listOf("AiChatPrefs", "HttpsChatTransport(", "TimeoutGuardedTransport(", "Toast.makeText")) {
            assertFalse("壳层不许再持有 $leak（装配收敛在 NativePluginWiring）", body.contains(leak))
        }
    }

    @Test
    fun `设置页骨架不含任何插件名`() {
        val src = sourceOf("SettingsActivity.kt")
        val at = src.indexOf("private fun PluginPolicyCard(")
        assertTrue("必须有通用插件卡", at >= 0)
        val body = src.substring(at, src.indexOf("\n}\n", at))
        assertTrue("配置面必须由注册表分派", body.contains("PluginConfigPanels.Panel("))
        for (leak in listOf("AiChat", "ai-chat", "AiChatCardState")) {
            assertFalse("设置页骨架不许出现 $leak（应走 PluginConfigPanels 注册表）", body.contains(leak))
        }
    }
}
