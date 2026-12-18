/** C 档：java.io/java.net.HttpURLConnection/java.util.concurrent，JVM 专属。 */
package com.eratw.port.android.market

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 发布上传口：把 [BuiltPack] 交给 eratw 自己的 Worker（`POST /market/publish`）。
 *
 * ## 为什么是「我们的 Worker」而不是直连 GitHub
 *
 * 要让客户端一键把包写进 GitHub，必须有能写的凭据。放玩家手机上（GitHub 设备授权）会让
 * 绝大多数 EraTW 玩家在授权页就放弃；放服务端则已经有一台在跑的 Worker（报错上报 + 更新分发）
 * 顺手承载。玩家侧因此**零账号、零登录**，只带 APK 内置的共享口令（与上报面同一把）。
 *
 * ## 与市场取数面的关系
 *
 * 不复用 [MarketFetcher]：那东西的主机白名单只放 GitHub 系主机（`market.rs:51-62` 的语义），
 * 发布端点是自有域名，混进白名单等于给下载面开一个新出口。发布是**写**通道，闸的形态本来就不同
 * （要 >2xx 的失败面、要人话拒因、要幂等）。
 *
 * ## 超时与重试
 *
 * 不自动重试。上传是不可幂等的动作在用户看来（会开一条 PR），失败必须让作者看见原因并自己决定
 * 再点一次；静默重试只会在 GitHub 侧刷出重复 PR。包体已经在内存里，重试成本本来就低。
 *
 * 纯 JVM，定向单测用 `com.sun.net.httpserver` 假栈可直接跑。
 */
open class MarketPublisher(
    /** 测试缝：把任意 URL 的连接指到本地假栈（闸仍核真实字面）。 */
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    /** 单飞闸：同一个进程里同时只允许一次发布（重复点按钮不该开两条 PR）。 */
    private val inFlight: AtomicBoolean = AtomicBoolean(false),
) {

    /** 发布回执三态：成功 / 被端点拒（结构或策略）/ 没到达（网络或服务不可用）。 */
    sealed interface Outcome {
        /** 端点已开 PR（[reused] = 这个包版本本来就有 open PR，本次是把提交推上去）。 */
        data class Accepted(
            val prUrl: String,
            val kind: String,
            val id: String,
            val version: String,
            val reused: Boolean,
        ) : Outcome

        /**
         * 端点明确拒收：`code` 是机器码（UI 按它出三语；不在映射内的回退 [message]），
         * `message` 是端点给的中文人话（兜底），[pendingKey] 只在 `pr-failed` 时非空——
         * 包已经存进待审区但 PR 没开成，作者拿这把钥匙找维护者人工补发。
         */
        data class Rejected(
            val code: String,
            val message: String,
            val pendingKey: String? = null,
        ) : Outcome

        /**
         * 没走到端点（离线 / DNS / 超时 / 5xx）：可以原样重试。[code] 是客户端自己的
         * 拒因码（[PublishCodes] 封闭集），供 UI 出三语；null = 无映射，直接显示 [message]。
         */
        data class Unreachable(val message: String, val code: String? = null) : Outcome

        /**
         * 作者主动取消：不是故障，别用「这次没传上去」收尾。
         *
         * 与 [Unreachable] 分开的理由就是话术——把「我自己停的」说成「传失败了」，作者会去查网络。
         */
        data object Cancelled : Outcome
    }

    /** 连接与读写超时：连接建立用固定基线；读回执按包体伸缩（见 [readTimeoutMs]）。 */
    private val timeoutMs = UPLOAD_TIMEOUT_MS

    /**
     * 读回执超时随包体伸缩：`60s + 每 MiB 加 1s`（与下载面同一公式）。
     *
     * 为什么不能固定 60s：32 MiB 在弱网上行方向传完就要几分钟，服务端收完还要写 R2 再开 PR，
     * 固定超时会在「服务端其实正在干活」时把连接掐了——作者看到失败、重试、又吃一句
     * `version-exists`（PR 其实已经开出来了），三头对不上。伸缩式宁可多等，也不制造
     * 「失败但实际成功」的窗口；作者手里始终有「取消上传」这个出口。
     */
    internal fun readTimeoutMs(zipBytes: Int): Int {
        val mib = MIB_BYTES
        val scaled = READ_TIMEOUT_BASE_MS + zipBytes / mib * READ_TIMEOUT_PER_MIB_MS
        // 防御上界：公式在 2 GiB 内不会越 Int；显式钳一下，超限形态宁可短不可溢出成负数。
        return if (scaled > Int.MAX_VALUE) Int.MAX_VALUE else scaled.toInt()
    }

    /** 正在跑的那条连接：取消靠它把阻塞中的写打断（`disconnect` 对已连接套接字生效）。 */
    @Volatile
    private var activeConnection: HttpURLConnection? = null

    /** 本次发布是否被作者取消 —— 取消与断网都抛 `IOException`，靠这个标志分开话术。 */
    @Volatile
    private var cancelled = false

    /**
     * 取消正在进行的上传。
     *
     * 作者点了取消就**不该再被 UI 锁住**：弱网下 32 MiB 可能传几分钟，而上传中表单是禁用的。
     * 这里只断连接、不碰单飞闸（闸由 [publish] 的 finally 放开），重复调用无副作用。
     * 断在半路的请求不会被端点接受（`Content-Length` 不齐，结构闸必拒），所以不存在
     * 「取消了却开出半条 PR」；要发就让作者再点一次。
     */
    fun cancel() {
        cancelled = true
        activeConnection?.let { conn -> runCatching { conn.disconnect() } }
    }

    /**
     * 上传一个已构建好的包。[onProgress] 在上传线程上按已写字节数回调（打包阶段不回调），
     * 只用于进度展示；UI 自己负责切线程。
     *
     * @param endpoint 发布端点基址（形如 `https://eratw-android.asia`，来自构建期注入的
     *   `eratw_report_endpoint`）；为空 = 通道未启用，直接回 [Outcome.Unreachable]。
     * @param token 与上报面同一把共享口令（`X-Eratw-Token`）。
     * @param playerId 匿名玩家 id（可空）：只用于端点侧限流与事后追溯，不是身份。
     */
    fun publish(
        endpoint: String,
        token: String,
        playerId: String?,
        pack: BuiltPack,
        onProgress: (Long) -> Unit = {},
    ): Outcome {
        // 三个前置拒因归成一条表达式：它们都是「根本没发请求」，与下面真正上传失败不是一回事。
        val blocked = when {
            endpoint.isBlank() ->
                Outcome.Unreachable("发布通道未启用：这个安装包没有配置服务器地址，无法一键上传", PublishCodes.CHANNEL_DISABLED)
            token.isBlank() ->
                Outcome.Unreachable("发布通道未启用：安装包里没有发布凭据，无法一键上传", PublishCodes.CREDENTIAL_MISSING)
            !inFlight.compareAndSet(false, true) -> Outcome.Unreachable("上一次上传还没结束，请稍等", PublishCodes.BUSY)
            else -> null
        }
        if (blocked != null) return blocked
        // 上一轮取消标志不能泄漏到这一轮（取消请求可能晚于上一轮 finally 到达）。
        cancelled = false
        return try {
            // 地址不合法与「真发出去但没到」都归 Unreachable：作者能做的都是「改地址 / 稍后重试」，
            // 分开两个态只会让 UI 多一条没人读的分支。单飞闸在 finally 里必然放开。
            val url = publishUrlOrNull(endpoint)
            val tooBig = oversizeProblem(pack)
            when {
                // 体积闸在本地：几十 MB 传完再吃 413 是最坏的体验，而且弱网下能拖几分钟。
                tooBig != null -> tooBig
                url == null -> Outcome.Unreachable("服务器地址不合法（$endpoint），无法上传", PublishCodes.ENDPOINT_INVALID)
                // B-7：发布是写通道（带共享口令），非 https 且非本机回环一律拒发，不把凭据明文送上网。
                !isSecurePublishEndpoint(url) -> Outcome.Unreachable(
                    "发布端点必须使用 HTTPS（本机回环测试地址除外）：$endpoint",
                    PublishCodes.ENDPOINT_INSECURE,
                )
                else -> send(url, token, playerId, pack, onProgress)
            }
        } finally {
            inFlight.set(false)
        }
    }

    /** 容器超出单次上传上限时的人话（与服务端的 `zip-too-big` 同机器码）。 */
    private fun oversizeProblem(pack: BuiltPack): Outcome.Unreachable? =
        if (pack.zipBytes.size > MarketContract.MAX_UPLOAD_BYTES) {
            Outcome.Unreachable(
                "打包后 ${MarketContract.humanBytes(pack.zipBytes.size.toLong())}，" +
                    "超过单次上传上限 ${MarketContract.humanBytes(MarketContract.MAX_UPLOAD_BYTES)}：" +
                    "请拆成几个包，或先删掉不必要的大素材",
                PublishCodes.ZIP_TOO_BIG,
            )
        } else {
            null
        }

    /**
     * 归一到发布路由：**只取同源（协议 + 主机 + 端口），路径一律换成 [MarketContract.PUBLISH_PATH]**。
     *
     * 出包注入的 `eratw_report_endpoint` 是上报面的完整地址（形如
     * `https://eratw-android.asia/report`，见 `devtools/pack_release.py`），不是裸基址。
     * 按「基址 + 路径」拼会得到 `/report/market/publish` —— 线上必然 404，而本地单测用裸基址
     * 却能过。这里按同源重拼，两种形态都落到同一个端点。解析失败回 null（由调用方给可行动提示）。
     */
    private fun publishUrlOrNull(endpoint: String): String? = runCatching {
        val url = URL(endpoint.trim())
        val origin = StringBuilder()
            .append(url.protocol)
            .append("://")
            .append(url.host)
        if (url.port != -1) origin.append(':').append(url.port)
        origin.append(MarketContract.PUBLISH_PATH).toString()
    }.getOrNull()

    /**
     * 发布端点安全闸（B-7）：生产端点必须 `https`；`http` 仅放行本机回环（本地假栈 / 调试），
     * 其余明文端点一律拒绝——发布请求带共享口令，明文通道等于把凭据与包体裸送。解析失败按不安全处理。
     */
    internal fun isSecurePublishEndpoint(endpoint: String): Boolean = runCatching {
        val url = URL(endpoint)
        when {
            url.protocol.equals("https", ignoreCase = true) -> true
            url.protocol.equals("http", ignoreCase = true) -> {
                val host = url.host.lowercase()
                host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]"
            }
            else -> false
        }
    }.getOrDefault(false)

    private fun send(
        url: String,
        token: String,
        playerId: String?,
        pack: BuiltPack,
        onProgress: (Long) -> Unit,
    ): Outcome {
        val conn = try {
            openConnection(URL(url))
        } catch (e: IOException) {
            return Outcome.Unreachable("地址不合法或无法连接：${e.message ?: "未知错误"}", PublishCodes.ENDPOINT_INVALID)
        }
        // 连接一建立就登记：取消是异步来的，晚一步登记就等于「点了取消照样传完」。
        activeConnection = conn
        return try {
            if (cancelled) cancelledOutcome() else upload(conn, token, playerId, pack, onProgress)
        } catch (e: IOException) {
            if (cancelled) {
                cancelledOutcome()
            } else {
                Outcome.Unreachable("上传中断：${e.message ?: "网络不可用"}，可以重试", PublishCodes.NETWORK)
            }
        } finally {
            activeConnection = null
            conn.disconnect()
        }
    }

    /** 真正把字节发出去的段（`IOException` 上抛给 [send] 收口，这里只认 HTTP 回执）。 */
    private fun upload(
        conn: HttpURLConnection,
        token: String,
        playerId: String?,
        pack: BuiltPack,
        onProgress: (Long) -> Unit,
    ): Outcome {
        conn.requestMethod = "POST"
        conn.connectTimeout = timeoutMs
        conn.readTimeout = readTimeoutMs(pack.zipBytes.size)
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/zip")
        conn.setRequestProperty(MarketContract.TOKEN_HEADER, token)
        conn.setRequestProperty(MarketContract.ZIP_SHA256_HEADER, pack.sha256)
        if (!playerId.isNullOrBlank()) conn.setRequestProperty(MarketContract.PLAYER_HEADER, playerId)
        conn.setFixedLengthStreamingMode(pack.zipBytes.size)
        conn.outputStream.use { out ->
            val buf = pack.zipBytes
            var sent = 0
            while (sent < buf.size) {
                val n = minOf(PROGRESS_CHUNK, buf.size - sent)
                out.write(buf, sent, n)
                sent += n
                onProgress(sent.toLong())
            }
        }
        val code = conn.responseCode
        val responseStream = if (code in HTTP_OK_MIN..HTTP_OK_MAX) conn.inputStream else conn.errorStream
        // B-7：回执体有界读（复用 INDEX_MAX_BYTES 额度），超限抛 IOException 由 send 折可重试失败，
        // 不静默截断成半截 JSON。
        val body = if (responseStream == null) {
            ""
        } else {
            String(readBoundedMarketBody(responseStream, MarketContract.INDEX_MAX_BYTES, "发布回执"), Charsets.UTF_8)
        }
        return interpret(code, body)
    }

    /** 取消与断网都会抛 `IOException`：被作者取消时给他「已取消」而不是「传失败了」。 */
    private fun cancelledOutcome(): Outcome = Outcome.Cancelled

    /** 端点回执解读（公开给单测：判定逻辑不该只有一条端到端路径能覆盖）。 */
    fun interpret(code: Int, body: String): Outcome {
        val json = MarketJson.parseOrNull(body) as? JsonObject
        val rejected = (json?.opt("rejected") as? JsonObject)
        val message = (rejected?.opt("message") as? JsonString)?.value
        val rejectCode = (rejected?.opt("code") as? JsonString)?.value
        val pendingKey = (rejected?.opt("pendingKey") as? JsonString)?.value
        return when {
            code in HTTP_OK_MIN..HTTP_OK_MAX -> {
                val prUrl = (json?.opt("prUrl") as? JsonString)?.value
                val id = (json?.opt("id") as? JsonString)?.value
                val kind = (json?.opt("kind") as? JsonString)?.value
                val version = (json?.opt("version") as? JsonString)?.value
                val reused = (json?.opt("reused") as? JsonBoolean)?.value ?: false
                if (prUrl.isNullOrBlank() || id.isNullOrBlank() || version.isNullOrBlank()) {
                    Outcome.Unreachable(
                        "端点回执不完整（缺 PR 链接），请稍后在 GitHub 上确认是否已开 PR",
                        PublishCodes.RECEIPT_INCOMPLETE,
                    )
                } else {
                    Outcome.Accepted(prUrl, kind.orEmpty(), id, version, reused)
                }
            }
            rejectCode != null -> Outcome.Rejected(rejectCode, message ?: "端点拒收，但没有给原因", pendingKey)
            code >= HTTP_SERVER_ERROR_MIN ->
                Outcome.Unreachable("服务器暂时不可用（HTTP $code），请稍后重试", PublishCodes.SERVER_UNAVAILABLE)
            else -> Outcome.Unreachable(
                "上传被拒（HTTP $code）：${message ?: body.take(ERROR_BODY_TAKE)}",
                PublishCodes.HTTP_ERROR,
            )
        }
    }
}

/**
 * 上传侧的客户端拒因码（与 [MarketRejectCodes] 分开一张表：那边是包结构/内容闸，
 * 这边是「根本没传成」的通道层原因）。UI 穷尽映射，未知码回退端点原话。
 */
object PublishCodes {
    const val CHANNEL_DISABLED = "channel-disabled"
    const val CREDENTIAL_MISSING = "credential-missing"
    const val BUSY = "publisher-busy"
    const val ZIP_TOO_BIG = "zip-too-big"
    const val ENDPOINT_INVALID = "endpoint-invalid"
    const val NETWORK = "network-unreachable"
    const val SERVER_UNAVAILABLE = "server-unavailable"
    const val RECEIPT_INCOMPLETE = "receipt-incomplete"
    const val HTTP_ERROR = "http-error"
    const val ENDPOINT_INSECURE = "endpoint-insecure"

    /** 封闭集全表（UI 穷尽映射与测试断言用）。 */
    val ALL: List<String> = listOf(
        CHANNEL_DISABLED, CREDENTIAL_MISSING, BUSY, ZIP_TOO_BIG,
        ENDPOINT_INVALID, ENDPOINT_INSECURE, NETWORK, SERVER_UNAVAILABLE, RECEIPT_INCOMPLETE, HTTP_ERROR,
    )
}

/** 上传超时（毫秒）：连接建立阶段的基线，大包弱网下的等待另由 [readTimeoutMs] 伸缩。 */
private const val UPLOAD_TIMEOUT_MS = 60_000

/** 读回执超时的基础段（毫秒）：与包体无关的固定开销（服务端开 PR / 读 R2 回执）。 */
internal const val READ_TIMEOUT_BASE_MS = 60_000L

/** 读回执超时的体积分段（毫秒 / 整 MiB）：整 MiB 计（不足一段不计时），与下载面 `60s + size/1MiB s` 同口径。 */
internal const val READ_TIMEOUT_PER_MIB_MS = 1_000L

/** 进度回调的分块大小：按 256 KiB 切段写流，既不让回调密到刷屏，也不至于一格跳几 MB。 */
private const val PROGRESS_CHUNK = 256 * 1024

/** 1 MiB 的字节数（读回执超时的体积分段单位）。 */
private const val MIB_BYTES = 1024L * 1024L

/** HTTP 判定基（直白数字散在回执读法里会让「什么算成功」只能靠读代码推）。 */
private const val HTTP_OK_MIN = 200
private const val HTTP_OK_MAX = 299
private const val HTTP_SERVER_ERROR_MIN = 500

/** 拒收回执里最多带出多少字符给人看（防整页 HTTP 错误页渲到界面上）。 */
private const val ERROR_BODY_TAKE = 200
