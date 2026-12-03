package com.eratw.port.android

import com.eratw.port.core.compat.NativePluginData
import com.eratw.port.core.policy.DisabledErbPatchCatalog
import com.eratw.port.core.policy.ErbPatchPolicy
import com.eratw.port.core.policy.NativePluginAssembly
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * NativePlugin 装配层（PLUGIN-ASSEMBLY，2026-12）的 app 接线钉。
 *
 * 权威面已下沉到清单 [NativePluginData] + 纯函数 [NativePluginAssembly]；本钉守住四条消费链：
 * 1. 清单内容 ↔ 4.981 语料：id、可达 CALLSHARP 名（`ERB/DLC/AI对话补丁/对话调用.erb:35-36`；
 *    `:54` 的 9 参变体被 SKIPSTART 包住不编译，ErbLoader.cs:163-166）与**整体禁载路径前缀**
 *    三者对齐，且通用判定对脚本命中、对 ERH / 目录外不误伤；
 * 2. [GameHost.wireCorpusNativeMethods] 消费装配结果的缺席位、再按适配器表登记启用插件，
 *    且在装载趟裁决（prefillSharpLinks）**之前**——三段严格序不动；
 * 3. 设置页 Mod 档「补丁兼容性」卡遍历禁用表、id→三语文案键全档齐备（漏映射 =
 *    [PluginPolicyCatalog.displayName] 直接炸，本钉先在 JVM 面抓住）；
 * 4. app 的 [PluginPolicyCatalog] 只是清单 + 装配结果的只读视图，不许再造第二份目录。
 *
 * 编译期「禁载清零 + 常量覆盖」的**行为**判据在 erbcc 的 `ErbPatchExclusionTest` /
 * `ConstOverrideTest`（真编译两遍对拍），不在 app 面用源码 grep 冒充。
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

    /** Entry 是普通 class（identity equals），按字段对拍而不是对象相等。 */
    private fun assertEntryShape(
        label: String,
        expected: List<ErbPatchPolicy.Entry>,
        actual: List<ErbPatchPolicy.Entry>,
    ) {
        assertEquals("$label id", expected.map { it.id }, actual.map { it.id })
        assertEquals("$label 路径", expected.map { it.erbPathPrefixes }, actual.map { it.erbPathPrefixes })
        assertEquals("$label 缺席名", expected.map { it.nativeMethodNames }, actual.map { it.nativeMethodNames })
    }

    @Test
    fun `清单与 4_981 语料可达 CALLSHARP 名对齐`() {
        assertEquals("清单 id", listOf("ai-chat"), NativePluginData.PLUGINS.map { it.id })
        assertEquals(
            "AI对话补丁可达名 = 对话调用.erb:35-36 两处（:54 变体不编译）",
            setOf("ModelSet", "Chat"),
            NativePluginData.PLUGINS.flatMap { it.nativeMethods }.toSet(),
        )
        assertEquals(
            "路径规则 = 4.981 AI对话补丁目录（相对 ERB 根，目录边界用 '/' 收尾）",
            listOf(listOf("DLC/AI对话补丁/")),
            NativePluginData.PLUGINS.map { it.erbPathPrefixes },
        )
        val default = NativePluginAssembly.resolve(NativePluginData.PLUGINS, emptySet())
        assertTrue(
            "引擎侧通用判定必须命中禁用表里的补丁脚本（整体禁载的作用面）",
            ErbPatchPolicy.isExcluded("DLC/AI对话补丁/对话调用.erb", default.disabledEntries),
        )
        assertFalse(
            "ERH 变量头必须保留（主语料 5 处静态引用，删了全量编译判红）",
            ErbPatchPolicy.isExcluded("DLC/AI对话补丁/AI返回参数.ERH", default.disabledEntries),
        )
        assertFalse(
            "目录边界不得误伤同名前缀的其它目录",
            ErbPatchPolicy.isExcluded("DLC/AI对话补丁2/别的.ERB", default.disabledEntries),
        )
        assertFalse(
            "目录外脚本不得被误禁",
            ErbPatchPolicy.isExcluded("SHOP関連/OPTION_COM_FILTER.ERB", default.disabledEntries),
        )
    }

    @Test
    fun `app 视图只是装配结果的只读投影 且缺省档与旧目录同值`() {
        assertEntryShape(
            "app 视图必须直接取装配结果（erbcc 编译期与运行期共一份判定）",
            NativePluginAssembly.resolve(NativePluginData.PLUGINS, PluginPolicyCatalog.enabledIds).disabledEntries,
            PluginPolicyCatalog.all,
        )
        assertEntryShape(
            "缺省禁用档与旧目录同值",
            DisabledErbPatchCatalog.all,
            NativePluginAssembly.resolve(NativePluginData.PLUGINS, emptySet()).disabledEntries,
        )
        assertEquals(
            "运行期缺席位名单由装配纯函数给出",
            listOf("ModelSet", "Chat"),
            NativePluginAssembly.resolve(NativePluginData.PLUGINS, emptySet()).absentMethods,
        )
    }

    @Test
    fun `GameHost 消费全目录打缺席位 且先于装载趟裁决`() {
        val src = sourceOf("GameHost.kt")
        val wireAt = src.indexOf("wireCorpusNativeMethods(fresh)")
        val prefillAt = src.indexOf("prefillSharpLinks(fresh.store.aux")
        assertTrue("装配段必须有 wireCorpusNativeMethods(fresh)（三段序第一段）", wireAt >= 0)
        assertTrue("装配段必须有 prefillSharpLinks(fresh.store.aux …)（三段序第二段）", prefillAt >= 0)
        assertTrue(
            "缺席位必须在装载趟裁决之前定型（wire 调用点先于 prefillSharpLinks 扫描）",
            wireAt < prefillAt,
        )
        // 函数声明在文件前部、调用点在装配段（文件尾部），源码 index 顺序不代表执行序：
        // 这里改为切出 wireCorpusNativeMethods 的函数体单独验「消费全目录 + 打缺席位」。
        val declAt = src.indexOf("private fun wireCorpusNativeMethods(")
        assertTrue("GameHost 必须声明 wireCorpusNativeMethods", declAt >= 0)
        val nextKDoc = src.indexOf("\n    /**", declAt)
        val body = src.substring(declAt, if (nextKDoc > declAt) nextKDoc else src.length)
        assertTrue(
            "装配位必须消费纯函数结果（NativePluginAssembly.resolve）",
            body.contains("NativePluginAssembly.resolve(NativePluginData.PLUGINS, enabledIds)"),
        )
        assertTrue(
            "装配位必须把禁用插件的名字打进策略缺席位（registry.markPolicyAbsent）",
            body.contains("registry.markPolicyAbsent(absent)"),
        )
        assertTrue(
            "启用插件必须按适配器表登记（nativePluginMethods[name] → registry.register(name, adapter)）",
            body.contains("nativePluginMethods[name]") && body.contains("registry.register(name, adapter)"),
        )
        // 登记簿闸（2026-11-30 收窄）：原断言「体里不许出现 registry.register(」是 proxy ——
        // 它把「为 .NET 目录名回炉造桩」（必须禁）与「登记一个全新的宿主首方原生方法」
        // （W4B B4 的 ANDROID_UI，正当）混为一谈。现改为显式清单闸：
        val registered = registeredNativeMethodNames(body)
        val absent = NativePluginAssembly.resolve(NativePluginData.PLUGINS, emptySet()).absentMethods.toSet()
        assertRegisterNamesAllowed(registered, absent)
        val absentAt = body.indexOf("registry.markPolicyAbsent(absent)")
        val firstRegisterAt = body.indexOf("registry.register(")
        assertTrue(
            "缺席位必须先于任何登记定型（markPolicyAbsent 下标 < 第一个 registry.register）",
            absentAt >= 0 && firstRegisterAt >= 0 && absentAt < firstRegisterAt,
        )
    }

    @Test
    fun `登记簿闸对目录内名字判红 不是空转`() {
        val absent = setOf("SHARP_PLUGIN_FOO")
        assertThrows(AssertionError::class.java) {
            assertRegisterNamesAllowed(setOf("SHARP_PLUGIN_FOO"), absent)
        }
        assertThrows(AssertionError::class.java) {
            assertRegisterNamesAllowed(setOf("ANDROID_UI", "SHARP_PLUGIN_FOO"), absent)
        }
    }

    @Test
    fun `清单相等时交集闸仍判红 不是死代码`() {
        // 注册集合与清单精确相等 ⇒ 第一条「清单精确等于」断言放行，红只能来自
        // 「注册名 ∩ absent 为空」。真场景 = 将来某个 .NET 插件名恰好也叫 ANDROID_UI：
        // 清单独断言会放过它，只有交集闸能拦。没有这一例，交集断言就是未证伪的代码。
        assertThrows(AssertionError::class.java) {
            assertRegisterNamesAllowed(setOf("ANDROID_UI"), setOf("ANDROID_UI"))
        }
    }

    @Test
    fun `设置页卡片遍历全目录 且三语展示名全档齐备`() {
        val src = sourceOf("SettingsActivity.kt")
        // 2026-12-03 复查：卡片多了两个形参（AI 卡的跨回收状态 + 屏级作用域），按前缀判。
        assertTrue("Mod 档必须有补丁兼容性卡（PluginPolicyCard）", src.contains("PluginPolicyCard(text = text,"))
        // 遍历全目录仍是判据，只跟分档实现对齐：卡片先取一次装配结果，再分别渲染禁载表与
        // 启用插件的配置面（配置面本体在 PluginConfigPanels 注册表，骨架不认识具体插件）。
        assertTrue(
            "卡片必须遍历全目录（assembly.disabledEntries / assembly.activePlugins 逐条渲染）",
            src.contains("assembly.disabledEntries.forEach") &&
                src.contains("assembly.activePlugins.forEach"),
        )
        assertTrue(
            "卡片必须按设置页语言取域文案表（PluginPolicyCopy.of(text.lang)）",
            src.contains("PluginPolicyCopy.of(text.lang)"),
        )
        for (lang in SettingsLanguage.entries) {
            val copy = PluginPolicyCopy.of(lang)
            PluginPolicyCatalog.all.forEach { plugin ->
                val name = PluginPolicyCatalog.displayName(plugin.id, copy)
                assertTrue("$lang 档 ${plugin.id} 展示名为空", name.isNotBlank())
                assertTrue("$lang 档 ${plugin.id} 展示名不得回退裸 id", name != plugin.id)
            }
            assertTrue("$lang 档禁用状态文案为空", copy.disabled.isNotBlank())
            assertTrue("$lang 档卡片标题为空", copy.title.isNotBlank())
            assertTrue("$lang 档卡片说明为空", copy.intro.isNotBlank())
            assertTrue("$lang 档启用档说明为空（禁载表为空时顶替 intro）", copy.introActive.isNotBlank())
        }
    }
}

/**
 * 宿主首方原生方法登记簿的**显式清单闸**：装配位允许登记的白名单只有这一个集合。
 *
 * 为什么是「精确等于」而不是「不含目录名」：后者挡不住为目录外 .NET 名回炉造桩，
 * 也挡不住随手塞进来的第三个方法；显式清单要求任何新登记都改一次本表（评审可见）。
 *
 * @param registered 装配位实际登记的方法名（[registeredNativeMethodNames] 扫出）
 * @param absent 装配结果给出的缺席位名单（[NativePluginAssembly.Result.absentMethods]）
 */
internal fun assertRegisterNamesAllowed(registered: Set<String>, absent: Set<String>) {
    assertEquals(
        "宿主首方原生方法登记簿：任何未来首次方方法都要显式加进 setOf(...)；" +
            ".NET 目录名出现在这里即红",
        setOf("ANDROID_UI"),
        registered,
    )
    assertEquals(
        "缺席位与登记簿必须交集为空（目录内 .NET 插件名绝不许被注册）",
        emptySet<String>(),
        registered.intersect(absent),
    )
}

/**
 * 扫出装配位函数体里所有 `registry.register(` 的第一个字符串字面量参数。
 *
 * 只认字面量：`registry.register(name, ...)` 这种动态名字扫不出来，会以「清单缺项」判红
 * （宁可让门闸误报，也不让动态注册绕过清单）。
 *
 * @param body [com.eratw.port.android.GameHost.wireCorpusNativeMethods] 的函数体切片
 */
internal fun registeredNativeMethodNames(body: String): Set<String> {
    val names = LinkedHashSet<String>()
    var from = 0
    while (from < body.length) {
        val at = body.indexOf("registry.register(", from)
        if (at < 0) break
        var cursor = at + "registry.register(".length
        while (cursor < body.length && body[cursor].isWhitespace()) cursor++
        if (cursor < body.length && body[cursor] == '"') {
            val end = body.indexOf('"', cursor + 1)
            if (end > cursor) names += body.substring(cursor + 1, end)
        }
        from = at + 1
    }
    return names
}
