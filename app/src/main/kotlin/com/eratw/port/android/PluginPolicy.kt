package com.eratw.port.android

import com.kotera.port.core.compat.NativePluginData
import com.kotera.port.core.compat.NativePluginDescriptor
import com.kotera.port.core.policy.NativePluginAssembly

/**
 * 清单里 `ai-chat` 的**稳定身份**（不拿展示名/文案键反查：改一句文案不该让插件消失）。
 *
 * 装配分派（[NativePluginWiring]）、面板注册表（[PluginConfigPanels]）、设置页测试连接
 * 共用这一个常量；清单新增插件时在各自分派点加一项即可。
 */
internal const val NATIVE_PLUGIN_AI_CHAT = "ai-chat"

/**
 * app 侧的插件装配**只读视图**（PLUGIN-ASSEMBLY；2026-12-04 解耦重构后不再含禁载面）。
 *
 * 权威面 = `specs/native-plugins.input.yaml` → [NativePluginData]，装配判定由
 * [NativePluginAssembly] 一个纯函数给出。**ERB 禁载与插件启用解耦**：禁载是独立机制
 * （`specs/erb-disable.list` + erbcc `--erb-disable`，缺省零禁载，编译期一次性生效），
 * 运行期 app 不知道也不需要知道禁载。本对象只做三件 app 专属的事：
 * 1. 把 BuildConfig 的构建期启用串解析成集合；
 * 2. 给 `GameHost.wireCorpusNativeMethods` 与 [NativePluginWiring] 一个稳定入口；
 * 3. 把目录 id 转发到 [PluginConfigPanels.displayName] 取三语展示名（文案属 app，不进引擎）。
 *
 * 缺省启用串 = `"ai-chat"`（2026-12-04 主人令：取消缺省路径的 AI 对话补丁整体禁载）。
 * Gradle 配置期读不到清单单源，BuildConfig 的这个缺省是字面量、清单新增插件时须同步；
 * 要不启用任何插件，构建时显式带 `-PeratwNativePlugins=none`。erbcc 编译缺省 = 清单全量
 * （`Main.kt`）。
 */
object PluginPolicyCatalog {

    /** 构建期启用集合（BuildConfig 唯一读数，不在运行期摸偏好表）。 */
    val enabledIds: Set<String> get() = NativePluginAssembly.parseEnabledIds(BuildConfig.eratwNativePlugins)

    /**
     * 当前装配结果（编译期/运行期共读同一函数）。
     *
     * 每次访问都会重算。BuildConfig 在进程内恒定，所以 **Composable 里必须 `remember`**：
     * 直调会跟着每一次重组重算。
     */
    val assembly: NativePluginAssembly.Result
        get() = NativePluginAssembly.resolve(NativePluginData.PLUGINS, enabledIds)

    /** 启用插件列表（设置页按它逐条渲染配置面）。 */
    val active: List<NativePluginDescriptor> get() = assembly.activePlugins

    /**
     * 目录 id → 本档展示名。**未映射直接炸** —— 清单新增条目漏加三语文案键属于验收红
     * （AGENTS.md §6），不让裸 id 上屏冒充文案。
     */
    fun displayName(id: String, copy: PluginPolicyCopy): String =
        PluginConfigPanels.displayName(id, copy.lang)
}
