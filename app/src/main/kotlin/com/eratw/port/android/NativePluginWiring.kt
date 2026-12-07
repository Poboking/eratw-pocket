package com.eratw.port.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.eratw.port.core.compat.NativePluginData
import com.eratw.port.core.compat.NativePluginDescriptor
import com.eratw.port.core.fn.NativeMethod
import com.eratw.port.core.plugin.AiChatDiagnostic
import com.eratw.port.core.plugin.AiChatPluginMethods
import com.eratw.port.core.plugin.ChatExecutors
import com.eratw.port.core.plugin.ChatTransport
import com.eratw.port.core.plugin.TimeoutGuardedTransport
import com.eratw.port.core.policy.NativePluginAssembly

/** 清单里 AI 对话的传输实现 id。 */
internal const val TRANSPORT_OPENAI_CHAT = "openai-chat-completions"

/** 一次传输装配的超时档（生产 / 设置页测试只差这两个数，装配逻辑同一份）。 */
data class ChatTimeoutProfile(
    val readTimeoutMs: Int,
    val totalTimeoutMs: Long,
) {
    companion object {
        /** 游戏内：连接 8 s / 读 30 s / 总 60 s（DNS 与握手留余量）。 */
        val PRODUCTION = ChatTimeoutProfile(readTimeoutMs = 30_000, totalTimeoutMs = 60_000L)

        /** 设置页「测试连接」：玩家在屏前等着，读 15 s / 总 20 s。 */
        val CONNECTION_TEST = ChatTimeoutProfile(readTimeoutMs = 15_000, totalTimeoutMs = 20_000L)
    }
}

/**
 * NativePlugin 的**运行期装配唯一入口**（PLUGIN-ASSEMBLY）。
 *
 * ## 它收敛了什么
 *
 * 重构前有三份互相独立的接线：`MainActivity` 里 private 的 `aiChatPluginMethods()`、
 * 设置页里「测试连接」自己 new 的一整套传输、以及清单里声明却没人读的 `transportId`。
 * 三者的参数各自演化 —— 测试用 20 s 硬超时、生产用 60 s，玩家「设置页测通、进游戏超时」。
 *
 * 现在只有这里做三件事：
 * 1. **按清单分发适配器**：[methods] 遍历 [NativePluginAssembly.Result.activePlugins]，
 *    按 [NativePluginDescriptor.id] 查分派表；加插件不改编排逻辑（只加一个分支
 *    与 [ADAPTER_IDS] 一项）。
 * 2. **按 [NativePluginDescriptor.transportId] 建传输**：[transportOf] 是清单该字段的
 *    **唯一消费点** —— 它不再是「生成了但没人看」的死字段。
 * 3. **统一诊断出口**：[emitDiagnostic] 把 core 的 [AiChatDiagnostic] 翻译成
 *    「技术日志 + 三语 Toast」双通道，core 因此不需要知道任何玩家文案。
 *
 * ## 线程纪律
 *
 * [methods] 只能在 **UI 线程**调用一次（读 Keystore 的配置快照）；适配器闭包由 VM 线程
 * 消费，只读 [AiChatRuntimeConfig] 的内存快照。传输层用 [chatExecutor]（守护线程、低优先级、
 * 不排队），被超时放弃的线程随空闲回收，不拖住游戏循环。
 */
object NativePluginWiring {

    private const val TAG = "NativePluginWiring"

    /**
     * 已登记运行期适配器的插件 id（**加插件改这一处 + [adaptersFor] 的分支**）。
     *
     * 清单与这张表必须同集合：清单加了插件却忘了适配器 ⇒ 原生方法运行期缺席位静默空转，
     * 玩家看不到任何报错。`NativePluginWiringTest` 用「清单 id 集合 == 本集合」把这条钉死。
     */
    internal val ADAPTER_IDS: Set<String> = setOf(NATIVE_PLUGIN_AI_CHAT)

    /**
     * 承载阻塞网络调用的守护池。app 层持有生命周期（进程退出即随 daemon 线程收走），
     * core 的 [TimeoutGuardedTransport] 只接收注入、自己不建池（AGENTS §2 铁律 4）。
     */
    private val chatExecutor by lazy { ChatExecutors.daemonPool("eratw-chat-io") }

    /**
     * 当前启用集合下要注入 [GameHost] 的原生方法表。
     *
     * 构建期未启用任何插件 ⇒ 空表，宿主照旧打缺席位静默空转（出厂零变化）。
     *
     * @param lang 当前设置语言：错误 Toast 走三语表，后台线程不自判 Locale。
     */
    fun methods(context: Context, lang: SettingsLanguage): Map<String, NativeMethod> {
        val assembly = NativePluginAssembly.resolve(NativePluginData.PLUGINS, PluginPolicyCatalog.enabledIds)
        if (!assembly.ok) {
            Log.w(TAG, "NativePlugin 启用集合含未知 id：${assembly.unknownIds}（已忽略，清单未登记）")
        }
        val out = LinkedHashMap<String, NativeMethod>()
        assembly.activePlugins.forEach { plugin ->
            out.putAll(adaptersFor(plugin, context, lang))
        }
        return out
    }

    /**
     * 清单 `transportId` → 传输实现（**唯一消费点**）。
     *
     * 生产与设置页测试只差超时档；等待反馈不在这里做 —— 游戏内由 core 的
     * `BlockingNativeMethod` 在 `CALLSHARP` 调用窗内点亮控制台自己的忙碌横带
     * （`少女祈祷中`），设置页测试按钮自己就是「正在测试…」。
     *
     * @return null = 清单声明了本版没有实现的 transportId（调用方应记日志并降级为缺席位）。
     */
    fun transportOf(
        transportId: String,
        profile: ChatTimeoutProfile = ChatTimeoutProfile.PRODUCTION,
    ): ChatTransport? {
        val base: ChatTransport = when (transportId) {
            TRANSPORT_OPENAI_CHAT -> HttpsChatTransport(readTimeoutMs = profile.readTimeoutMs)
            else -> return null
        }
        return TimeoutGuardedTransport(base, profile.totalTimeoutMs, chatExecutor)
    }

    /** 清单里某插件的 `transportId`（设置页「测试连接」与开局装配共用同一来源）。 */
    fun transportIdOf(pluginId: String): String? =
        NativePluginData.PLUGINS.firstOrNull { it.id == pluginId }?.transportId

    /** 一个插件 → 它的原生方法表（未登记适配器 ⇒ 空表 + 一行日志，不静默）。 */
    private fun adaptersFor(
        plugin: NativePluginDescriptor,
        context: Context,
        lang: SettingsLanguage,
    ): Map<String, NativeMethod> = when (plugin.id) {
        NATIVE_PLUGIN_AI_CHAT -> aiChatMethods(plugin, context, lang)
        else -> {
            Log.w(TAG, "插件 ${plugin.id} 已启用但未登记运行期适配器：其原生方法将静默空转")
            emptyMap()
        }
    }

    /**
     * AI 对话适配器：UI 线程这一拍读好配置快照，传输按清单的 transportId 装配。
     *
     * 玩家面没有独立开关（2026-12-02 傻瓜化）：配置填好就用，想临时停用用游戏内
     * `[AI对话:关闭]`。未配置时适配器给一条指路诊断，不发请求。
     */
    private fun aiChatMethods(
        plugin: NativePluginDescriptor,
        context: Context,
        lang: SettingsLanguage,
    ): Map<String, NativeMethod> {
        AiChatRuntimeConfig.publish(AiChatPrefs.config(context))
        val transport = transportOf(plugin.transportId, ChatTimeoutProfile.PRODUCTION)
        if (transport == null) {
            Log.w(TAG, "插件 ${plugin.id} 的 transportId=${plugin.transportId} 本版未实现")
            return emptyMap()
        }
        return AiChatPluginMethods.methods(
            configProvider = AiChatRuntimeConfig::current,
            transport = transport,
            errorSink = { diagnostic -> emitDiagnostic(context, lang, diagnostic) },
        )
    }

    /**
     * core 诊断 → 「技术日志 + 三语 Toast」双通道。
     *
     * 日志只打 [AiChatDiagnostic.diagnostic]（错误码 + HTTP 状态 + 异常类名，**不含凭据**）；
     * 上屏文案由 [AiChatCopy.errorText] 按错误码翻译，英文/日文玩家不会再看到中文。
     */
    private fun emitDiagnostic(context: Context, lang: SettingsLanguage, diagnostic: AiChatDiagnostic) {
        Log.w(TAG, diagnostic.diagnostic)
        val message = AiChatCopy.of(lang).errorText(diagnostic.failure, diagnostic.httpStatus)
        val appContext = context.applicationContext ?: context
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
        }
    }
}
