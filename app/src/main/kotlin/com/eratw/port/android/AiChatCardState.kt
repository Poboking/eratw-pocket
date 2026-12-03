package com.eratw.port.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 密钥保存结果的两态（见 [AiChatCardState.keyNotice]：存状态、渲染时再取文案）。 */
internal enum class AiChatKeyNotice { SAVED, CLEARED }

/**
 * AI 对话卡的可变状态：密钥草稿 / 保存提示 / 测试进度 / 上一次结果。
 *
 * 由 [PluginPanelHost] 在**屏级**持有（`PluginPanelHost.state("ai-chat")`），不放卡内
 * `remember`：本屏是懒加载网格，卡滚出视口会被回收，卡内 state 会丢 —— 密钥草稿丢了要重敲；
 * 「填完直接点测试」也读不到它（2026-12-03 玩家实测「填好 key 点测试没反应」的根因之一）。
 *
 * 只存内存、不落盘：真正的密钥在 [AiChatSecrets]（Keystore 加密），这里只是**未提交的草稿**。
 */
internal class AiChatCardState {
    /** 密码框里的草稿密钥（空串 = 用已存的那把）。 */
    var keyDraft by mutableStateOf("")

    /** 上一次保存密钥是否失败（失败才提示，避免常驻红字）。 */
    var keyWriteFailed by mutableStateOf(false)

    /**
     * 保存 / 清除成功后的提示。**存枚举不存文案**：这条提示是常驻的，切语言后
     * 若还留着上一门语言的字符串，整卡只有这一行「不合群」。
     */
    var keyNotice by mutableStateOf<AiChatKeyNotice?>(null)

    /** 「测试连接」进行中：按钮禁用，文案切「正在测试…」。 */
    var testing by mutableStateOf(false)

    /** 上一次测试结果（卡内留一行可回看，Toast 只是补充通道）。 */
    var outcome by mutableStateOf<AiChatTestOutcome?>(null)

    /**
     * 已存密钥在 Keystore 里读不出来（系统升级 / 恢复备份 / 清理凭据后密钥失效）。
     *
     * 不放进卡内 `remember`：卡滚出视口回收后重进组合会重探，提示本该如此；但同一次停留里
     * 玩家滚动时提示不能忽有忽无，所以跟着本状态走。保存或测试成功后清掉。
     */
    var keyUnreadable by mutableStateOf(false)

    /**
     * Keystore 里有**可读**密钥（常驻「已存一把密钥」指示的判据）。
     *
     * 「输入面永不回显」铁律让空框成为稳态 —— 不给这条指示，玩家每次回到设置页都会把
     * 空框误读成「没存过」或「被清掉了」（2026-12-03 玩家实测反馈的另一半根因）。
     * 保存（非空草稿）与测试落盘置 true，清除置 false。
     */
    var keyStored by mutableStateOf(false)
}

/** 测试连接的结果（成功/失败 + 一行文案）。 */
internal data class AiChatTestOutcome(val ok: Boolean, val message: String)
