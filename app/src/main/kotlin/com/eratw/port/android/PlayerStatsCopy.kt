package com.eratw.port.android

/**
 * 「匿名玩家数统计」设置项的三语文案表（ZH / EN / JA）。
 *
 * ## 为什么独立成表，不往 [SettingsStrings] 里加两个字段
 *
 * [SettingsStrings] 是两百多枚字段的 data class，它的构造函数参数数已经贴着
 * JVM 方法描述符「一个方法最多 255 个参数槽」的上限。再塞两枚 String 编译能过，
 * 运行期加载类却会抛 ClassFormatError: Too many arguments in method signature
 * （2026-11-08 实测，连既有用例一起红）。新增文案一律另起小表，语言只经
 * [SettingsLanguage] 单路取，形状照 [UpdateCopy]，不碰那张大表。
 *
 * 隐私口径写进 hint：默认开、可关闭、只发一枚随机编号、不含设备号/账号/位置/存档。
 * 徽章侧的完整说明在公开仓 README，两边措辞同源。
 * 2026-11-09 起开关从启动卡迁到「关于」档的独立卡片，正式说明四段
 * （detailTitle / purposeBody / privacyBody / controlBody）随卡片上屏。
 */
data class PlayerStatsCopy(
    val lang: SettingsLanguage,
    val title: String,
    val hint: String,
    /** 关于页说明节的节名。 */
    val detailTitle: String,
    /** 用途：为什么做这项统计、结果给谁看。 */
    val purposeBody: String,
    /** 范围：收什么、不收什么、编号能否关联身份。 */
    val privacyBody: String,
    /** 控制：默认态、关闭后的行为、重新开启。 */
    val controlBody: String,
) {
    companion object {

        private val ZH = PlayerStatsCopy(
            SettingsLanguage.ZH,
            "匿名玩家数统计",
            "默认开启。应用每天首次冷启动时会发送一次随机匿名编号，用于统计累计玩家数和每日活跃人数。不会收集设备编号、账号、位置或存档。关闭后，不会发送统计请求，也不会生成匿名编号。",
            "匿名统计说明",
            "本应用提供匿名玩家数量统计，帮助开发团队了解移植版的玩家规模和每日活跃情况。统计结果只以汇总数字展示，例如项目说明页面中的累计玩家数和今日活跃人数，不用于识别或分析单个玩家，也不用" +
                "于商业用途。",
            "应用只会在本机生成一个随机匿名编号，并在每天首次冷启动时最多上报一次。上报内容不包含设备标识、账号、地理位置、存档或游玩记录，无法据此确认玩家身份。未配置统计服务的版本不会发送统计" +
                "请求。",
            "此功能默认开启，你可以随时在这里关闭。关闭后，应用会立即停止发送统计请求，也不会继续生成或保存匿名编号。重新开启后，将恢复为每天最多上报一次。此设置不会影响游戏功能。",
        )

        private val EN = PlayerStatsCopy(
            SettingsLanguage.EN,
            "Anonymous player count",
            "On by default. On the first cold launch each day the app sends one random anonymous ID, " +
                "used to count the total number of players and the daily active players. It collects no " +
                "device ID, account, location or save data. Once it is off, no statistic requests are " +
                "sent and no anonymous ID is generated.",
            "About anonymous statistics",
            "This app includes an anonymous player-count statistic that helps the development team " +
                "understand the size of the port's player community and how active it is day to day. " +
                "Results are shown only as aggregate counts - for example the total-player and " +
                "today-active figures on the project's description page - and are never used to identify " +
                "or analyze a single player, or for any commercial purpose.",
            "The statistic generates one random anonymous identifier on this device and reports it at most once per day at cold launch. The report contains no device identifier, account information, location, save contents or gameplay records, and the identifier cannot be linked to a real identity. Builds without a reporting channel configured send no statistics requests at all.",
            "The statistic is enabled by default and can be turned off here at any time. Once disabled, the app immediately stops the related network reports and no longer generates or stores an anonymous identifier for this device; re-enabling resumes the at-most-once-daily statistic. The choice can be changed at any time and does not affect gameplay.",
        )

        private val JA = PlayerStatsCopy(
            SettingsLanguage.JA,
            "匿名プレイヤー数",
            "既定はオンです。毎日初めてコールド起動したときにランダムな匿名 ID を 1 回送信し、累計プレイヤー数と" +
                "日間アクティブ人数の集計に使います。端末 ID・アカウント・位置情報・セーブデータは収集しません。" +
                "オフにすると統計リクエストの送信も匿名 ID の生成も行いません。",
            "匿名統計に関する説明",
            "本アプリは匿名のプレイヤー数統計を提供しており、開発チームが移植版のプレイヤー規模と日々の" +
                "アクティブ状況を把握するために用いられます。統計結果は集計値としてのみ表示されます。例えば" +
                "プロジェクトの説明ページにある累計プレイヤー数と本日アクティブ人数で、個人を特定・分析したり、" +
                "商業目的に使うことはありません。",
            "統計は本端末でランダムな匿名識別子を 1 つ生成し、毎日のコールド起動時に最大 1 回だけ送信します。送信内容に端末識別子・アカウント情報・位置情報・セーブ内容・プレイ記録は含まれず、識別子が実際の身元に関連付けられることはありません。送信チャネルが設定されていないビルドは統計リクエストを一切送信しません。",
            "本統計は既定でオンになっており、ここでいつでもオフにできます。オフにするとアプリは関連するネットワーク送信を直ちに停止し、本端末の匿名識別子の生成も保存も行いません。再度オンにすると一日最大 1 回の統計が再開されます。この設定はいつでも変更でき、ゲーム本体の機能には影響しません。",
        )

        /** 与设置页 `text.lang` 同源的单路取值；不认识的值回落 [SettingsLanguage.DEFAULT]。 */
        fun of(lang: SettingsLanguage): PlayerStatsCopy = when (lang) {
            SettingsLanguage.ZH -> ZH
            SettingsLanguage.EN -> EN
            SettingsLanguage.JA -> JA
        }
    }
}
