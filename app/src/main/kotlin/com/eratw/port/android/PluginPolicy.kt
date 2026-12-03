package com.eratw.port.android

import com.eratw.port.core.compat.NativePluginData
import com.eratw.port.core.compat.NativePluginDescriptor
import com.eratw.port.core.policy.NativePluginAssembly

/**
 * 清单里 `ai-chat` 的**稳定身份**（不拿展示名/文案键反查：改一句文案不该让插件消失）。
 *
 * 装配分派（[NativePluginWiring]）、面板注册表（[PluginConfigPanels]）、设置页测试连接
 * 共用这一个常量；清单新增插件时在各自分派点加一项即可。
 */
internal const val NATIVE_PLUGIN_AI_CHAT = "ai-chat"

/**
 * app 侧的插件策略**只读视图**（PLUGIN-ASSEMBLY）。
 *
 * 权威面已从 `DisabledErbPatchCatalog` 下沉到 `specs/native-plugins.input.yaml` →
 * [NativePluginData]，装配判定由 [NativePluginAssembly] 一个纯函数给出。`erbcc`（编译期
 * 禁载 + 常量覆盖）与 app（运行期缺席位 + 适配器注册 + 设置页列出）共用同一份结果，
 * 本对象只做三件 app 专属的事：
 * 1. 把 BuildConfig 的构建期启用串解析成集合；
 * 2. 给 `GameHost.wireCorpusNativeMethods` 与 [NativePluginWiring] 一个稳定入口；
 * 3. 把目录 id 转发到 [PluginConfigPanels.displayName] 取三语展示名（文案属 app，不进引擎）。
 *
 * 缺省启用串为空 ⇒ 装配出的禁用表与旧 `DisabledErbPatchCatalog.all` 等价，出厂行为零变化；
 * 要启用插件必须同时在 erbcc 编译期与 app 构建期带 `-PeratwNativePlugins=<id>`。
 */
object PluginPolicyCatalog {

    /** 构建期启用集合（BuildConfig 唯一读数，不在运行期摸偏好表）。 */
    val enabledIds: Set<String> get() = NativePluginAssembly.parseEnabledIds(BuildConfig.eratwNativePlugins)

    /**
     * 当前装配结果（编译期/运行期共读同一函数）。
     *
     * 每次访问都会重算（[NativePluginAssembly.resolve] 新建 6 个集合）。BuildConfig 在进程内
     * 恒定，所以 **Composable 里必须 `remember`**：直调会跟着每一次重组重算。
     */
    val assembly: NativePluginAssembly.Result
        get() = NativePluginAssembly.resolve(NativePluginData.PLUGINS, enabledIds)

    /** 禁载目录（顺序即设置页列出序；缺省与旧 catalog 同值）。 */
    val all: List<com.eratw.port.core.policy.ErbPatchPolicy.Entry> get() = assembly.disabledEntries

    /** 启用插件列表（设置页按它逐条渲染配置面）。 */
    val active: List<NativePluginDescriptor> get() = assembly.activePlugins

    /**
     * 目录 id → 本档展示名。**未映射直接炸** —— 清单新增条目漏加三语文案键属于验收红
     * （AGENTS.md §6），不让裸 id 上屏冒充文案。
     */
    fun displayName(id: String, copy: PluginPolicyCopy): String =
        PluginConfigPanels.displayName(id, copy.lang)
}
