package com.eratw.port.android

import com.eratw.port.core.plugin.AiChatConfig

/**
 * AI 对话的**运行期配置快照**（线程边界单点：UI 线程写、VM 线程只读）。
 *
 * 为什么需要这一层：适配器（[com.eratw.port.core.plugin.AiChatPluginMethods]）跑在 VM 线程，
 * 而真实配置的来源是 SharedPreferences + Android Keystore —— 后者**只能在 UI 线程读**
 * （见 [AiChatSecrets] 的线程纪律）。所以两边不直接相连：
 *
 * - UI 线程（开局装配、设置页保存）解密后调 [publish] 写入本快照；
 * - VM 线程（`ModelSet` / `Chat`）只经 [current] 读 `@Volatile` 内存值，零 IO。
 *
 * 这样玩家在设置页改完 endpoint / 密钥 / 模型后**不必重开一局**：下一次行动结束时语料
 * 照例先 `ModelSet` 再 `Chat`，适配器每拍向 provider 取值，自然吃到新配置。
 *
 * 只存内存、不落盘（落盘由 [AiChatPrefs] / [AiChatSecrets] 负责）；进程重启后由开局装配
 * 重新 publish 一次，所以这里不需要持久化，也不会有陈旧值跨进程残留。
 */
object AiChatRuntimeConfig {

    /** 当前生效配置。`@Volatile`：UI 线程写完，VM 线程下一次读必须看见。 */
    @Volatile
    private var snapshot: AiChatConfig = AiChatConfig.EMPTY

    /** UI 线程发布一份新配置（开局装配 / 设置页保存后调用）。 */
    fun publish(config: AiChatConfig) {
        snapshot = config
    }

    /** VM 线程只读取值；未发布过时是 [AiChatConfig.EMPTY]（适配器据此给「未配置」提示）。 */
    fun current(): AiChatConfig = snapshot
}
