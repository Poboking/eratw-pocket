package com.eratw.port.android

import android.util.Log
import com.kotera.port.core.compat.NativePluginData
import com.kotera.port.core.compat.NativePluginDescriptor
import com.kotera.port.core.fn.NativeMethod
import com.kotera.port.core.plugin.AiChatNativeMethods
import com.kotera.port.core.policy.NativePluginAssembly

/**
 * NativePlugin 的**运行期装配唯一入口**（PLUGIN-ASSEMBLY）。
 *
 * 261220 换代后本类只做三件事：
 * 1. 按清单分发适配器：[methods] 遍历 [NativePluginAssembly.Result.activePlugins]，
 *    按插件 id 建适配器（加插件只加一个分支与 [ADAPTER_IDS] 一项）；
 * 2. 把三个平台端口（HTTP / Keystore 密钥封装 / 内置配置读取）注入 core 的
 *    [AiChatNativeMethods]，由 core 产出 18 个 `CALLSHARP` 原生方法；
 * 3. 核对清单声明的 `nativeMethods` 是否全部有实现（漏一个就记日志，不静默）。
 *
 * 配置面已回归上游：`模型API` / `模型Key` / `模型名称` 与 TTS 设置都由游戏内
 * `[AI/TTS设置]` 菜单写入 `global.sav`，宿主设置页不再持有任何 AI 配置或密钥，
 * 本类也不再有「配置快照 / 传输选择 / 三语 Toast 诊断」这套移植版私有机制 ——
 * 失败信息经 `LastStatus` / `LastError` / `HttpStatus` / `HttpError` 回到 ERB，
 * 由语料自己的界面呈现给玩家。
 */
object NativePluginWiring {

    private const val TAG = "NativePluginWiring"

    /**
     * 已登记运行期适配器的插件 id（**加插件改这一处 + [adaptersFor] 的分支**）。
     * 清单与这张表必须同集合：清单加了插件却忘了适配器 ⇒ 原生方法运行期缺席位静默空转。
     */
    internal val ADAPTER_IDS: Set<String> = setOf(NATIVE_PLUGIN_AI_CHAT)

    /**
     * 当前启用集合下要注入 `GameHost` 的原生方法表。
     *
     * @param gameRoot 当前游戏根（插件内置配置 `plugins/AiKeyBuiltin.txt` 与 TTS 下载目录
     *   `sound/` 都以它为基准）。
     */
    fun methods(gameRoot: String): Map<String, NativeMethod> {
        val assembly = NativePluginAssembly.resolve(NativePluginData.PLUGINS, PluginPolicyCatalog.enabledIds)
        if (!assembly.ok) {
            Log.w(TAG, "NativePlugin 启用集合含未知 id：${assembly.unknownIds}（已忽略，清单未登记）")
        }
        val out = LinkedHashMap<String, NativeMethod>()
        assembly.activePlugins.forEach { plugin ->
            out.putAll(adaptersFor(plugin, gameRoot))
        }
        return out
    }

    /** 一个插件 → 它的原生方法表（未登记适配器 ⇒ 空表 + 一行日志，不静默）。 */
    private fun adaptersFor(plugin: NativePluginDescriptor, gameRoot: String): Map<String, NativeMethod> =
        when (plugin.id) {
            NATIVE_PLUGIN_AI_CHAT -> aiChatMethods(plugin, gameRoot)
            else -> {
                Log.w(TAG, "插件 ${plugin.id} 已启用但未登记运行期适配器：其原生方法将静默空转")
                emptyMap()
            }
        }

    /**
     * AI 对话适配器：三个端口各建一份，交给 core 的 [AiChatNativeMethods]。
     *
     * 每局装配新建一个实例 ⇒ 插件会话状态（ModelSet 配置、最近状态、HTTP 请求头）
     * 每局一份，不挂静态全局（AGENTS §2 铁律 4）。
     */
    private fun aiChatMethods(plugin: NativePluginDescriptor, gameRoot: String): Map<String, NativeMethod> {
        val methods = AiChatNativeMethods(
            http = AndroidPluginHttpPort(gameRoot),
            vault = AndroidPluginKeyVault(),
            builtin = AndroidBuiltinConfigPort(gameRoot),
        ).methods()
        val missing = plugin.nativeMethods.filterNot { it in methods }
        if (missing.isNotEmpty()) {
            Log.w(TAG, "插件 ${plugin.id} 清单声明的原生方法本版未实现：$missing")
        }
        return methods
    }
}
