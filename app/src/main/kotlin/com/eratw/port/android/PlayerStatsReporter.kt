package com.eratw.port.android

import com.kotera.port.core.diag.ErrorReportUpload
import java.security.SecureRandom

/**
 * 匿名玩家数统计的 app 侧**纯判式与发送口**（零 Android API，定向单测直接钉）。
 *
 * ## 只数「有多少人来过」，不数「谁来了」
 *
 * 每个安装包在首次需要上报时生成一枚 32 字节 [SecureRandom] 随机编号（64 位小写 hex），
 * 之后**稳定复用**。服务端 `tools/report-endpoint/worker.js` 只把它当 `player/<id>` 的
 * 不可变去重键：键的条数就是累计玩家数，同一天再写 `active/<UTC 日>/<id>` 就是今日活跃。
 * 编号不是设备号、不含 Android ID / IMEI / 序列号 / 广告 ID，也不与存档、账号、路径有任何关系。
 * 出网的 body 只有一个 kind 与一个 id —— 连客户端时间、版本号、语言都不带（服务端自己取 UTC 日）。
 *
 * ## 与既有上报链同一套口径
 *
 * 1. **端点与令牌**：出包时由 `-PeratwReportEndpoint` / `-PeratwReportToken` 注入
 *    `R.string.eratw_report_endpoint` / `R.string.eratw_report_token`。没配 = [isEnabled] 直接
 *    短路，[flush] 一个字节都不出网（开发包 / CI 包零网络行为，与错误报告、更新漏斗同一条闸）；
 * 2. **https-only**：[isEnabled] 复用 core 的 [ErrorReportUpload.isHttpsEndpoint]，不另起判定；
 * 3. **传输口**：直接复用 [UpdateTelemetrySink.Transport] 与 [UpdateTelemetrySink.defaultTransport]，
 *    超时、[ErrorReportUpload.TOKEN_HEADER]、2xx 才算成功、finally disconnect 全部照旧，
 *    本文件不复制第二份 HttpURLConnection；
 * 4. **约每 20 小时最多一次**：[shouldPing] 用「上次成功心跳的时间戳 + 最小间隔」做节流闸，
 *    成功才由接线层记下时间戳。不拿本地 UTC 日做判据：本机时钟与真实日界错位时，日界会把
 *    一天切两段或把两天并一段，而时间窗不受日界定义影响。20 小时略短于 24 小时，固定作息
 *    （例如每天同一时刻开机）也不会因为「总差几分钟」而永远错过下一次；极端情况下同一 UTC 日
 *    内可能再发一次，服务端按 `active/<日>/<id>` 幂等去重，当日活跃不会虚增，只多一个请求。
 *    失败不记时间戳，下次进入前台或冷启再试（配服务端 503）。
 *
 * ## 为什么通道关着时 [flush] 返回 false
 *
 * 与 [UpdateTelemetrySink.flush] 不同，这里没有需要清掉的缓冲：false 只表示「这次没被服务端收下」，
 * 接线层因此**不写时间戳**，等下次再判。若通道未配置也回 true，玩家装上带端点的
 * 新包后当天就再也不会登记，徽章会莫名少一个人。
 *
 * KDoc 注意：正文不出现块注释定界符字符对（见 AGENTS.md 铁律 5）。
 */
object PlayerStatsReporter {

    /** body 的 kind 标签；worker.js 用它把登记与错误报告、更新漏斗分流。 */
    const val KIND: String = "player-presence"

    /** 匿名编号的随机字节数：32 字节 = 64 位小写 hex，与服务端 PLAYER_ID_RE 同口径。 */
    const val ID_BYTES: Int = 32

    /** 两次成功心跳的最小间隔：20 小时。比一天稍短，固定作息也不会被日界卡死。 */
    const val MIN_PING_INTERVAL_MS: Long = 20L * 60L * 60L * 1000L

    /** 只认 64 位小写十六进制；大写、短串、路径、任意自由文本一律拒（服务端也会 400）。 */
    private val ID_RE = Regex("[0-9a-f]{64}")

    private const val HEX = "0123456789abcdef"

    /** 端点是否已配置且合法（https-only、缺省关闭）；复用 core 判定，不另写一套。 */
    fun isEnabled(endpoint: String): Boolean = ErrorReportUpload.isHttpsEndpoint(endpoint)

    /** 编号形状闸：null / 大写 / 长度不对 / 带路径都不许出网。 */
    fun isValidId(id: String?): Boolean = id != null && ID_RE.matches(id)

    /** 唯一一次取随机数的地方（core 不碰随机数）；线上是 [SecureRandom]。 */
    internal fun secureBytes(size: Int): ByteArray = ByteArray(size).also { SecureRandom().nextBytes(it) }

    /** 字节转小写 hex，手写表：不碰 Locale，也不碰格式化器在部分语言下的数字形状。 */
    internal fun toHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            val v = b.toInt() and 0xff
            append(HEX[v ushr 4])
            append(HEX[v and 0x0f])
        }
    }

    /** 生成一枚新编号；随机源可注入，线上传 [secureBytes]。坏长度会产出非法 id，由 [isValidId] 挡住。 */
    fun freshId(random: (Int) -> ByteArray = ::secureBytes): String = toHex(random(ID_BYTES))

    /**
     * 这一拍该不该发：玩家关了、端点没配、距上次成功不足 [MIN_PING_INTERVAL_MS] —— 任一命中就不发。
     * 编号不在这一格判：首次上报时它还没生成，由接线层在闸后现取，[flush] 再验一次形状。
     *
     * [lastPingAtMillis] 为 null = 从未成功发过；时钟回拨（差为负）按「很久没发」放行，
     * 免得玩家调一次时间就永久停摆。真正的日界仍由服务端 `new Date()` 说了算。
     */
    fun shouldPing(
        enabled: Boolean,
        endpoint: String,
        lastPingAtMillis: Long?,
        nowMillis: Long,
    ): Boolean {
        if (!enabled || !isEnabled(endpoint)) return false
        // 从没成功过 = 视作无限久以前；这样下面只用一条区间判据，不用再多一个出口。
        val elapsed = if (lastPingAtMillis == null) Long.MAX_VALUE else nowMillis - lastPingAtMillis
        return elapsed < 0L || elapsed >= MIN_PING_INTERVAL_MS
    }

    /** body 手写 JSON、零依赖：id 已过 [isValidId]，无需转义也没有第二处内容可注入。 */
    fun encodeBody(id: String): String = "{\"kind\":\"$KIND\",\"id\":\"$id\"}"

    /**
     * 发一次心跳。
     *
     * @return true = 服务端 2xx 收下了（接线层可记时间戳）；
     *         false = 通道关 / 编号不合法 / 非 2xx / 传输抛错（下次再试，不记时间戳）
     */
    fun flush(
        endpoint: String,
        token: String,
        id: String,
        transport: UpdateTelemetrySink.Transport,
    ): Boolean {
        if (!isEnabled(endpoint)) return false
        if (!isValidId(id)) return false
        return runCatching { transport.post(endpoint, token, encodeBody(id)) }.getOrDefault(false)
    }

    /** 线上默认传输口：与更新漏斗共用同一只 HttpURLConnection 实现，口径见类头第 3 条。 */
    fun defaultTransport(): UpdateTelemetrySink.Transport = UpdateTelemetrySink.defaultTransport()
}
