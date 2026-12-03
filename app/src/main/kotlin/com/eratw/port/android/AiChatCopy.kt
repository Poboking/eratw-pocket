package com.eratw.port.android

import com.eratw.port.core.plugin.AiChatFailure

/**
 * AI 对话插件（`ai-chat`）的玩家面三语表。
 *
 * ## 为什么单独一张表，而不是并进 [PluginPolicyCopy]
 *
 * 插件策略域只该有「有哪些插件、禁载了哪些」这类**通用**文案；某个插件自己的配置面
 * （字段标签、测试连接、错误码）按插件分段，加第二个插件时不往同一张表堆键。
 * 两张表都不进 [SettingsStrings]（它的私有构造器顶到 JVMS 255 参数上限）。
 *
 * ## 三条硬规矩
 *
 * 1. **取语言只有一条路**：[of] 只吃 [SettingsLanguage]，壳层从 `SettingsStrings.lang`
 *    取好一次往里传；本表不碰 SharedPreferences、不判系统 Locale。
 * 2. **玩家面不内联字面量**：UI 只消费本表的键；错误文案**只由 [errorText] 从 core 的
 *    [AiChatFailure] 错误码翻译**，core 不再产任何玩家文案（英文/日文玩家不会再看到中文）。
 * 3. **三语同加**：漏一档 `of` 的 when 与三档实例对不上，编译或形状闸必红。
 *
 * @property lang 这一组对应的设置页语言
 */
data class AiChatCopy(
    val lang: SettingsLanguage,

    /** 插件展示名（设置页禁载列表与配置卡标题共用）。 */
    val name: String,
    /** 配置卡标题。 */
    val configTitle: String,
    /** 配置卡说明：本地保存、HTTPS 直连、密钥加密、改完立即生效。 */
    val configIntro: String,
    /** 服务商预设的段标题。 */
    val presetLabel: String,
    /** 预设里「自定义」那一档的名字（品牌名不翻译，只有这档走文案）。 */
    val presetCustom: String,
    /** API 21/22 不支持安全存储时的提示（不提供输入框）。 */
    val needsAndroid6: String,
    /** endpoint 字段标签。 */
    val fieldEndpoint: String,
    /** endpoint 输入框下方的格式提示（最常见的错是只填 base、漏了 /v1/chat/completions）。 */
    val endpointHint: String,
    /** API key 字段标签（密码输入）。 */
    val fieldApiKey: String,
    /** model 字段标签。 */
    val fieldModel: String,
    /** API key 写入失败时的提示。 */
    val keyWriteFailed: String,
    /** 已存密钥读不出来（Keystore 失效）：提示重新粘贴，别让玩家以为自己没填过。 */
    val keyUnreadable: String,
    /** API key 保存按钮（留空 = 清除已存密钥）。 */
    val saveKey: String,
    /** API key 已保存提示（不回显密钥本身）。 */
    val keySaved: String,
    /** API key 已清除提示。 */
    val keyCleared: String,
    /** 已存一把可读密钥的常驻提示：输入面永不回显，空框 ≠ 没存过。 */
    val keyStoredHint: String,
    /** 自定义提示词输入段的标签（移植版扩展项：追加到语料 prompt 末尾）。 */
    val promptLabel: String,
    /** 自定义提示词输入段下方的说明：追加而非替换、留空即不生效。 */
    val promptHint: String,
    /** 「测试连接」按钮。 */
    val testButton: String,
    /** 测试前发现配置不完整时的提示（不发请求）。 */
    val needConfig: String,
    /** 测试进行中的按钮文案。 */
    val testing: String,
    /** 测试成功的结果行。 */
    val testOk: String,
    /** 测试失败的结果行前缀（后面拼错误码文案）。 */
    val testFailedPrefix: String,
    /** 游戏内操作指引：怎么把 AI 对话真正用起来（行动列表里的按钮）。 */
    val inGameHint: String,
    /** 慢请求提示（等待超过 1.2 s 上屏）：把「整屏像卡死」翻译成「在等 AI」。 */
    val slowHint: String,

    // ---- 错误码文案（core 的 AiChatFailure → 玩家面） ----

    /** 宿主没填完整配置：直接指到设置页路径，别让玩家猜。 */
    val errNotConfigured: String,
    /** 语料/引擎接线问题（参数不足、缺出参槽）。 */
    val errBadArgument: String,
    /** prompt 为空：本次没有发送请求。 */
    val errEmptyPrompt: String,
    /** 配置本身是哨兵字面值 / 覆盖没生效。 */
    val errInvalidConfig: String,
    /** 硬总超时（含域名解析）。 */
    val errTimeout: String,
    /** 被取消（不是失败）。 */
    val errCancelled: String,
    /** 并发请求过多（池拒绝）。 */
    val errBusy: String,
    /** 传输层 IO 失败。 */
    val errNetwork: String,
    /** HTTP 401 / 403。 */
    val errUnauthorized: String,
    /** HTTP 404。 */
    val errNotFound: String,
    /** HTTP 429。 */
    val errRateLimited: String,
    /** HTTP 5xx。 */
    val errServer: String,
    /** 其他非 2xx：前面拼状态码。 */
    val errHttpOther: String,
    /** 端点重定向（不跟随）。 */
    val errRedirect: String,
    /** 响应体超过上限。 */
    val errTooLarge: String,
    /** 响应为空（204 / 空 body）。 */
    val errEmptyResponse: String,
    /** 响应不是 chat completions 结构。 */
    val errBadResponse: String,
    /** 其他未归类失败（技术细节只进日志）。 */
    val errUnknown: String,
) {
    /**
     * 清单 [com.eratw.port.core.compat.NativePluginConfigField] 的字段 id → 输入标签。
     * 新增字段漏补三语键直接炸，不让裸 id 上屏（AGENTS.md §6）。
     */
    fun fieldLabel(id: String): String = when (id) {
        "endpoint" -> fieldEndpoint
        "apiKey" -> fieldApiKey
        "model" -> fieldModel
        else -> error("AiChatCopy 配置字段 $id 未映射标签（补三语键）")
    }

    /**
     * core 的错误码 → 玩家面文案（**唯一入口**）。
     *
     * HTTP 状态码经 [httpStatus] 细分；状态码是语言中立的技术事实，直接拼在句子里
     * （`HTTP 418` 三语同形，不需要为每个码建一个键）。
     *
     * 拆成「HTTP 细分 / 配置类 / 传输类」三段是 detekt 的 CyclomaticComplexMethod 阈值
     * （15）逼出来的，不是随意的分层：14 个分支挤一个 `when` 必然超阈。
     */
    fun errorText(failure: AiChatFailure, httpStatus: Int = 0): String = when {
        failure == AiChatFailure.HTTP_STATUS -> httpText(httpStatus)
        else -> configText(failure) ?: transportText(failure)
    }

    /** 配置 / 调用约定类失败（这些文案要指路到设置页或说明为什么不发请求）。 */
    private fun configText(failure: AiChatFailure): String? = when (failure) {
        AiChatFailure.NOT_CONFIGURED -> errNotConfigured
        AiChatFailure.BAD_ARGUMENT -> errBadArgument
        AiChatFailure.EMPTY_PROMPT -> errEmptyPrompt
        AiChatFailure.INVALID_CONFIG -> errInvalidConfig
        else -> null
    }

    /** 传输 / 响应类失败（含超时、取消、并发上限，兜底 UNKNOWN）。 */
    private fun transportText(failure: AiChatFailure): String = when (failure) {
        AiChatFailure.NETWORK -> errNetwork
        AiChatFailure.TIMEOUT -> errTimeout
        AiChatFailure.CANCELLED -> errCancelled
        AiChatFailure.BUSY -> errBusy
        AiChatFailure.REDIRECT -> errRedirect
        AiChatFailure.RESPONSE_TOO_LARGE -> errTooLarge
        AiChatFailure.EMPTY_RESPONSE -> errEmptyResponse
        AiChatFailure.BAD_RESPONSE -> errBadResponse
        else -> errUnknown
    }

    private fun httpText(code: Int): String = when {
        code == HTTP_UNAUTHORIZED || code == HTTP_FORBIDDEN -> errUnauthorized
        code == HTTP_NOT_FOUND -> errNotFound
        code == HTTP_TOO_MANY_REQUESTS -> errRateLimited
        code in HTTP_SERVER_ERROR_RANGE -> errServer
        else -> "$errHttpOther (HTTP $code)"
    }

    companion object {
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private val HTTP_SERVER_ERROR_RANGE = 500..599

        /** 与设置页同源取语言：不许在插件侧再造一套语言判定。 */
        fun of(lang: SettingsLanguage): AiChatCopy = when (lang) {
            SettingsLanguage.ZH -> ZH
            SettingsLanguage.EN -> EN
            SettingsLanguage.JA -> JA
        }

        /** 简体中文：玩家面底稿。 */
        val ZH: AiChatCopy = AiChatCopy(
            lang = SettingsLanguage.ZH,
            name = "AI对话补丁（需调用外部模型接口）",
            configTitle = "AI 对话设置",
            configIntro = "选一个服务商、粘贴 API 密钥，点「测试连接」验证通过即可使用（密钥无需单独保存）。" +
                "配置只保存在本机，密钥加密存储，请求经 HTTPS 直连服务商；修改后立即生效，无需重开一局",
            presetLabel = "服务商",
            presetCustom = "自定义",
            needsAndroid6 = "此功能需要 Android 6.0 或更高版本",
            fieldEndpoint = "接口地址（https://）",
            endpointHint = "填完整地址，形如 https://api.example.com/v1/chat/completions",
            fieldApiKey = "API 密钥",
            fieldModel = "模型名称",
            keyWriteFailed = "密钥保存失败，请检查系统安全存储设置",
            keyUnreadable = "已保存的密钥无法读取（系统安全存储已变更），请重新粘贴并保存",
            saveKey = "保存密钥",
            keySaved = "密钥已保存（不再显示）",
            keyCleared = "密钥已清除",
            keyStoredHint = "已保存一把密钥（输入框不回显，测试连接可直接使用）",
            promptLabel = "自定义提示词（可选）",
            promptHint = "追加到游戏自带的提示词末尾，用来补人设细节、改文风、加自己的规则；留空即不生效。",
            testButton = "测试连接",
            needConfig = "请先选择服务商并填写 API 密钥",
            testing = "正在测试…",
            testOk = "连接成功：模型已返回回复",
            testFailedPrefix = "连接失败：",
            inGameHint = "进入游戏后，在行动列表点 [AI对话:关闭] 可切换为单次/持续；行动结束时会自动生成对话",
            slowHint = "AI 正在回复，请稍候…",
            errNotConfigured = "AI 对话尚未配置：请到「设置 → Mod → AI 对话设置」选择服务商并填写 API 密钥",
            errBadArgument = "AI 对话调用参数不完整（语料或引擎接线问题），本次未发送请求",
            errEmptyPrompt = "AI 对话内容为空，本次未发送请求",
            errInvalidConfig = "AI 对话配置无效，请到设置页重新填写",
            errTimeout = "等待超时：网络或服务商没有响应，请检查网络后重试",
            errCancelled = "请求已取消",
            errBusy = "同时进行的 AI 请求过多，请稍后再试",
            errNetwork = "网络错误：无法连接到服务商，请检查网络或代理设置",
            errUnauthorized = "API 密钥无效，或该密钥没有这个模型的权限",
            errNotFound = "端点路径不存在：请检查是否漏了 /v1/chat/completions",
            errRateLimited = "请求过于频繁或额度已用尽，请稍后再试",
            errServer = "服务商暂时故障，可稍后重试",
            errHttpOther = "服务商返回了错误",
            errRedirect = "端点发生了重定向：请直接填写最终地址（通常以 /v1/chat/completions 结尾）",
            errTooLarge = "服务商返回的内容过大，已中止读取",
            errEmptyResponse = "服务商没有返回内容（HTTP 204 或空 body）",
            errBadResponse = "无法解析服务商的响应（缺少 choices[0].message.content）",
            errUnknown = "AI 对话请求失败，请稍后重试",
        )

        /** English：与 [ZH] 逐条同形，措辞另写。 */
        val EN: AiChatCopy = AiChatCopy(
            lang = SettingsLanguage.EN,
            name = "AI chat patch (external model API)",
            configTitle = "AI chat settings",
            configIntro = "Pick a provider, paste your API key, then tap Test connection - a green result " +
                "means you are set (no separate save needed). Settings stay on this device, the key is stored " +
                "encrypted, and requests go straight to the provider over HTTPS. Changes apply immediately, " +
                "no restart needed",
            presetLabel = "Provider",
            presetCustom = "Custom",
            needsAndroid6 = "This feature requires Android 6.0 or newer",
            fieldEndpoint = "Endpoint (https://)",
            endpointHint = "Use the full URL, e.g. https://api.example.com/v1/chat/completions",
            fieldApiKey = "API key",
            fieldModel = "Model name",
            keyWriteFailed = "Could not save the key - check your device security settings",
            keyUnreadable = "The saved key can no longer be read (device security store changed) - " +
                "paste and save it again",
            saveKey = "Save key",
            keySaved = "Key saved (hidden from now on)",
            keyCleared = "Key cleared",
            keyStoredHint = "A key is saved (not echoed in the field; test connection uses it)",
            promptLabel = "Custom prompt (optional)",
            promptHint =
                "Appended after the game's built-in prompt — use it to add persona details, " +
                    "adjust writing style, or set your own rules. Leave empty to disable.",
            testButton = "Test connection",
            needConfig = "Choose a provider and enter your API key first",
            testing = "Testing...",
            testOk = "Connected - the model replied",
            testFailedPrefix = "Connection failed: ",
            inGameHint = "In game, tap the AI chat button in the action list to switch between once and " +
                "always; the dialogue is generated when the action ends",
            slowHint = "AI is replying, please wait...",
            errNotConfigured = "AI chat is not configured yet - open Settings, Mod, AI chat settings and " +
                "choose a provider plus an API key",
            errBadArgument = "The AI chat call is missing arguments (corpus or engine wiring problem); " +
                "no request was sent",
            errEmptyPrompt = "The AI chat prompt was empty; no request was sent",
            errInvalidConfig = "The AI chat configuration is invalid - fill it in again on the settings page",
            errTimeout = "Timed out: the network or the provider did not respond; check your connection " +
                "and try again",
            errCancelled = "The request was cancelled",
            errBusy = "Too many AI requests at once - try again shortly",
            errNetwork = "Network error: cannot reach the provider; check your connection or proxy",
            errUnauthorized = "The API key is invalid, or it has no access to this model",
            errNotFound = "Endpoint path not found - check whether /v1/chat/completions is missing",
            errRateLimited = "Too many requests or the quota is used up - try again later",
            errServer = "The provider is temporarily failing - try again later",
            errHttpOther = "The provider returned an error",
            errRedirect = "The endpoint redirected: enter the final URL directly " +
                "(usually ending with /v1/chat/completions)",
            errTooLarge = "The provider response was too large; reading was aborted",
            errEmptyResponse = "The provider returned no content (HTTP 204 or an empty body)",
            errBadResponse = "Could not parse the provider response (missing choices[0].message.content)",
            errUnknown = "The AI chat request failed - try again later",
        )

        /** 日本語：与 [ZH] 逐条同形，措辞另写。 */
        val JA: AiChatCopy = AiChatCopy(
            lang = SettingsLanguage.JA,
            name = "AI会話パッチ（外部モデル API）",
            configTitle = "AI会話の設定",
            configIntro = "プロバイダを選んで API キーを貼り、「接続テスト」で確認できればそのまま使えます" +
                "（キーの保存は不要）。設定は端末内にのみ保存され、キーは暗号化され、通信は HTTPS で" +
                "プロバイダへ直接送られます。変更はすぐに反映され、再起動は不要です",
            presetLabel = "プロバイダ",
            presetCustom = "カスタム",
            needsAndroid6 = "この機能には Android 6.0 以上が必要です",
            fieldEndpoint = "エンドポイント（https://）",
            endpointHint = "完全な URL を入力してください（例：https://api.example.com/v1/chat/completions）",
            fieldApiKey = "API キー",
            fieldModel = "モデル名",
            keyWriteFailed = "キーを保存できませんでした。端末のセキュリティ設定をご確認ください",
            keyUnreadable = "保存済みのキーを読み出せません（端末のセキュリティストアが変更されました）。" +
                "もう一度貼り付けて保存してください",
            saveKey = "キーを保存",
            keySaved = "キーを保存しました（以後は表示されません）",
            keyCleared = "キーを削除しました",
            keyStoredHint = "キーを保存済みです（入力欄には表示されませんが、接続テストで使えます）",
            promptLabel = "カスタムプロンプト（任意）",
            promptHint = "ゲーム内蔵のプロンプトの末尾に追加します。人設の補足、文体の調整、独自のルール追加に使えます。空欄なら無効です。",
            testButton = "接続テスト",
            needConfig = "先にプロバイダを選び、API キーを入力してください",
            testing = "テスト中…",
            testOk = "接続成功：モデルが応答しました",
            testFailedPrefix = "接続失敗：",
            inGameHint = "ゲーム内の行動リストにある AI 会話ボタンを押すと単発/継続に切り替わります。" +
                "行動終了時に会話が生成されます",
            slowHint = "AI が返信中です。しばらくお待ちください…",
            errNotConfigured = "AI会話が未設定です。「設定 → Mod → AI会話の設定」でプロバイダと API キーを" +
                "入力してください",
            errBadArgument = "AI会話の呼び出し引数が不足しています（シナリオまたはエンジンの接続問題）。" +
                "今回は送信していません",
            errEmptyPrompt = "AI会話の内容が空のため、今回は送信していません",
            errInvalidConfig = "AI会話の設定が無効です。設定画面で入力し直してください",
            errTimeout = "タイムアウトしました：ネットワークまたはプロバイダが応答しません。" +
                "接続を確認して再試行してください",
            errCancelled = "リクエストはキャンセルされました",
            errBusy = "同時実行中の AI リクエストが多すぎます。しばらくしてから再試行してください",
            errNetwork = "ネットワークエラー：プロバイダに接続できません。接続やプロキシを確認してください",
            errUnauthorized = "API キーが無効か、このモデルへの権限がありません",
            errNotFound = "エンドポイントのパスが存在しません。/v1/chat/completions の漏れを確認してください",
            errRateLimited = "リクエストが多すぎるか、利用枠を使い切りました。しばらくしてから再試行してください",
            errServer = "プロバイダ側で一時的な障害が発生しています。しばらくしてから再試行してください",
            errHttpOther = "プロバイダがエラーを返しました",
            errRedirect = "エンドポイントがリダイレクトされました。最終的な URL（通常は " +
                "/v1/chat/completions で終わる）を直接入力してください",
            errTooLarge = "プロバイダの応答が大きすぎるため、読み取りを中止しました",
            errEmptyResponse = "プロバイダから内容が返されませんでした（HTTP 204 または空の body）",
            errBadResponse = "プロバイダの応答を解析できません（choices[0].message.content がありません）",
            errUnknown = "AI会話のリクエストに失敗しました。しばらくしてから再試行してください",
        )
    }
}
