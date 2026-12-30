package com.eratw.port.android

import com.kotera.port.core.compat.NativePluginData
import com.kotera.port.core.policy.NativePluginAssembly
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NativePlugin 装配层（PLUGIN-ASSEMBLY）的 app 接线钉。
 *
 * 2026-12-04 解耦重构后的钉面（禁载已是编译期独立机制 specs/erb-disable.list，
 * 运行期不再有缺席位/禁载卡，相关旧哨兵随之删除）：
 * 1. 清单内容 ↔ 4.981 语料：id 与可达 CALLSHARP 名（`ERB/DLC/AI对话补丁/对话调用.erb:35-36`；
 *    `:54` 的 9 参变体被 SKIPSTART 包住不编译，ErbLoader.cs:163-166）对齐；
 * 2. [GameHost.wireCorpusNativeMethods] 按装配结果登记适配器，且在装载趟裁决
 *    （prefillSharpLinks）**之前**——三段严格序不动；
 * 3. 设置页插件卡的 id→三语文案键全档齐备（漏映射 = [PluginConfigPanels.displayName]
 *    直接炸，本钉先在 JVM 面抓住）；
 * 4. app 的 [PluginPolicyCatalog] 只是清单 + 装配结果的只读视图，不许再造第二份目录。
 *
 * 源码哨兵手法与 [GameHostSharpWireTest] 同族（app 单测面无 Robolectric，实例化不了
 * GameHost/Compose，代码形状骗不了 grep）。
 */
class PluginPolicyCatalogTest {

    private fun sourceOf(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/com/eratw/port/android/$name"),
            File("../app/src/main/kotlin/com/eratw/port/android/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到 $name（试了 ${candidates.joinToString { it.path }}）")
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun `清单与 261220 插件 18 个原生方法对齐`() {
        assertEquals("清单 id", listOf("ai-chat"), NativePluginData.PLUGINS.map { it.id })
        assertEquals(
            "AI 对话补丁 261220 适配的 18 个原生方法（core 的 AiChatNativeMethods 全量）",
            listOf(
                "ModelSet", "Chat", "LastStatus", "LastError",
                "RegexGet", "Replace", "JsonEncode", "JsonGet", "JsonCount",
                "HttpHeader", "HttpGet", "HttpStatus", "HttpError", "HttpPostDownload",
                "AiKeySeal", "AiKeyUnprotect", "AiKeySelfTest", "AiDefaultConfig",
            ),
            NativePluginData.PLUGINS.flatMap { it.nativeMethods },
        )
    }

    @Test
    fun `app 视图只是装配结果的只读投影`() {
        assertEquals(
            "app 视图必须直接取装配结果（erbcc 编译期与运行期共一份判定）",
            NativePluginAssembly.resolve(NativePluginData.PLUGINS, PluginPolicyCatalog.enabledIds).activePlugins,
            PluginPolicyCatalog.active,
        )
        // 缺省启用串 = "ai-chat"（主人令：取消缺省路径的整体禁载）⇒ 缺省档至少启用一个插件。
        assertTrue(
            "BuildConfig 缺省启用串必须是 ai-chat 或显式空（构建期 -PeratwNativePlugins 控制档位）",
            PluginPolicyCatalog.enabledIds.contains("ai-chat") || PluginPolicyCatalog.enabledIds.isEmpty(),
        )
    }

    @Test
    fun `GameHost 装配段先于装载趟裁决 且按装配结果登记`() {
        val src = sourceOf("GameHost.kt")
        val wireAt = src.indexOf("wireCorpusNativeMethods(fresh)")
        val prefillAt = src.indexOf("prefillSharpLinks(fresh.store.aux")
        assertTrue("装配段必须有 wireCorpusNativeMethods(fresh)（三段序第一段）", wireAt >= 0)
        assertTrue("装配段必须有 prefillSharpLinks(fresh.store.aux …)（三段序第二段）", prefillAt >= 0)
        assertTrue(
            "适配器登记必须在装载趟裁决之前定型（wire 调用点先于 prefillSharpLinks 扫描）",
            wireAt < prefillAt,
        )
        // 函数声明在文件前部、调用点在装配段（文件尾部），源码 index 顺序不代表执行序：
        // 这里改为切出 wireCorpusNativeMethods 的函数体单独验「消费装配结果 + 登记适配器」。
        val declAt = src.indexOf("private fun wireCorpusNativeMethods(")
        assertTrue("GameHost 必须声明 wireCorpusNativeMethods", declAt >= 0)
        val nextKDoc = src.indexOf("\n    /**", declAt)
        val body = src.substring(declAt, if (nextKDoc > declAt) nextKDoc else src.length)
        assertTrue(
            "装配位必须消费纯函数结果（NativePluginAssembly.resolve）",
            body.contains("NativePluginAssembly.resolve(NativePluginData.PLUGINS, enabledIds)"),
        )
        assertTrue(
            "启用插件必须按适配器表登记（nativePluginMethods[name] → registry.register(name, adapter)）",
            body.contains("nativePluginMethods[name]") && body.contains("registry.register(name, adapter)"),
        )
        // 解耦判据：装配段不得再出现缺席位（策略名单哨兵已删）。
        assertTrue(
            "装配段不得再打缺席位（markPolicyAbsent 已随禁载解耦删除）",
            !body.contains("markPolicyAbsent"),
        )
        // 宿主首方方法（HYBRID-OPEN-W4B B4）仍显式登记。
        assertTrue(
            "ANDROID_UI 宿主方法登记不得消失",
            body.contains("\"ANDROID_UI\""),
        )
    }

    @Test
    fun `设置页插件卡遍历启用插件 且三语展示名全档齐备`() {
        val src = sourceOf("SettingsActivity.kt")
        // 2026-12-03 复查：卡片多了两个形参（AI 卡的跨回收状态 + 屏级作用域），按前缀判。
        // 2026-12-04：调用改成多行命名实参（WORKSHOP-UI 重构），逐字前缀匹配会误判 ——
        // 改为允许换行的正则，仍要求「以 text = text 命名实参传入」，不放过 KDoc 里的旧签名示例。
        assertTrue(
            "Mod 档必须有插件卡（PluginPolicyCard）",
            Regex("""PluginPolicyCard\(\s*text\s*=\s*text""").containsMatchIn(src),
        )
        assertTrue(
            "卡片必须遍历启用插件（assembly.activePlugins 逐条渲染）",
            src.contains("assembly.activePlugins.forEach"),
        )
        assertTrue(
            "卡片必须按设置页语言取域文案表（PluginPolicyCopy.of(text.lang)）",
            src.contains("PluginPolicyCopy.of(text.lang)"),
        )
        // 解耦判据：设置页不再渲染禁载列表（运行期不知道禁载）。
        assertTrue(
            "设置页不得再遍历禁载表（disabledEntries 已删）",
            !src.contains("disabledEntries"),
        )
        for (lang in SettingsLanguage.entries) {
            val copy = PluginPolicyCopy.of(lang)
            NativePluginData.PLUGINS.forEach { plugin ->
                val name = PluginConfigPanels.displayName(plugin.id, lang)
                assertTrue("$lang 档 ${plugin.id} 展示名为空", name.isNotBlank())
                assertTrue("$lang 档 ${plugin.id} 展示名不得回退裸 id", name != plugin.id)
            }
            assertTrue("$lang 档卡片标题为空", copy.title.isNotBlank())
            assertTrue("$lang 档卡片说明为空", copy.intro.isNotBlank())
        }
    }
}
