package com.eratw.port.android

import com.eratw.port.core.plugin.AiChatFailure
import com.eratw.port.core.plugin.ChatTransport
import com.eratw.port.core.plugin.ChatTransportException
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpRetryException
import java.net.URL
import java.util.concurrent.CancellationException
import javax.net.ssl.HttpsURLConnection

/**
 * OpenAI-compatible chat completions 的 HTTPS 传输实现（app 侧，无第三方依赖）。
 *
 * ## 安全纪律
 * - **HTTPS-only**：`http://` 一律拒（不静默放行明文 key）；重定向也**不跟随** ——
 *   302 会把 POST 改写成 GET（丢 body），跨域重定向还有把 Authorization 带出去的风险；
 * - 非 2xx 只留状态码 + 一小段截断 body（**绝不回显 key / endpoint 凭据**）；
 * - 无日志、无重试、无缓存 —— 由脚本层决定是否再调，避免重复计费。
 *
 * ## 失败只产错误码
 *
 * 本类只抛 [ChatTransportException]（[AiChatFailure] + 语言中立的技术细节），**不产玩家
 * 文案**：状态码的人话解释、超时/网络失败的提示都由 [AiChatCopy.errorText] 按错误码翻三语
 * （英文/日文玩家不会再看到中文）。`apiKey` / `endpoint` 永远不进 `detail`。
 *
 * ## 安卓端边界（2026-12-03 加固，逐条都有防御）
 * 1. **任何异常都收成 [ChatTransportException]**：`openConnection` 也在 try 内，
 *    `ClassCastException` / 非法 header 的 `IllegalArgumentException` / `SecurityException`
 *    一并转译。core 的 `AiChatPluginMethods` 只认这一种异常，漏一个就会冒到 ERB 引擎。
 * 2. **响应体限长**：`readText()` 会把整段读进内存，异常网关回一个几百 MB 的页面就能把
 *    低端机打 OOM（`largeHeap` 也救不了）。成功体上限 [MAX_RESPONSE_CHARS]，错误体
 *    [MAX_ERROR_BODY_CHARS]，都是边读边判、超限即断流。
 * 3. **不压缩**：`HttpURLConnection` 不会自动解 gzip，个别 CDN 不看客户端声明就压缩，
 *    解出来是乱码 ⇒ 解析失败会把玩家指向错误方向。显式要求 `identity`。
 * 4. **密钥控制字符**：网页复制常带尾部换行，进 header 直接抛 `IllegalArgumentException`
 *    （玩家只看到「请求无法发起」）。这里先按 [AiChatFailure.INVALID_CONFIG] 拦下。
 * 5. **BOM / 204 空体**：部分反向代理加 UTF-8 BOM，`org.json` 不认；空体给 EMPTY_RESPONSE。
 *
 * 超时：连接 8 s / 读取 30 s。**注意这两个都管不到域名解析**，硬总超时由
 * [com.eratw.port.core.plugin.TimeoutGuardedTransport] 在外层兜（见该类的 KDoc）。
 */
class HttpsChatTransport(
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
) : ChatTransport {

    @Suppress("TooGenericExceptionCaught")
    override fun complete(endpoint: String, apiKey: String, model: String, prompt: String): String {
        var conn: HttpsURLConnection? = null
        return try {
            val opened = openConnection(endpoint, apiKey)
            conn = opened
            extractContent(postAndRead(opened, model, prompt))
        } catch (e: ChatTransportException) {
            throw e
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw ChatTransportException(AiChatFailure.CANCELLED, "interrupted", cause = e)
        } catch (e: HttpRetryException) {
            // followRedirects=false 时部分实现会在取流阶段抛这个（而不是给 3xx 状态码）。
            throw ChatTransportException(
                AiChatFailure.REDIRECT,
                "HTTP ${e.responseCode()}",
                e.responseCode(),
                e,
            )
        } catch (e: IOException) {
            throw ChatTransportException(AiChatFailure.NETWORK, e::class.simpleName.orEmpty(), cause = e)
        } catch (e: JSONException) {
            throw ChatTransportException(AiChatFailure.BAD_RESPONSE, e::class.simpleName.orEmpty(), cause = e)
        } catch (e: CancellationException) {
            // 协程取消不是网络失败：原样放行，别让上层把它翻成「连接失败」。
            throw e
        } catch (e: RuntimeException) {
            // 兜底：协议处理器异常 / 非法 header / CCE 等不该冒到 ERB 引擎（core 只认上面那一种）。
            throw ChatTransportException(AiChatFailure.UNKNOWN, e::class.simpleName.orEmpty(), cause = e)
        } finally {
            conn?.disconnect()
        }
    }

    /** 只接受 https 端点；URL/连接失败转成可控错误码（不回显 key / endpoint）。 */
    private fun openConnection(endpoint: String, apiKey: String): HttpsURLConnection {
        val target = endpoint.trim()
        if (!target.startsWith("https://", ignoreCase = true)) {
            throw ChatTransportException(AiChatFailure.INVALID_CONFIG, "endpoint is not https")
        }
        if (apiKey.any { it == '\r' || it == '\n' || it == '\u0000' }) {
            throw ChatTransportException(AiChatFailure.INVALID_CONFIG, "api key has control chars")
        }
        val raw = try {
            URL(target).openConnection()
        } catch (e: IOException) {
            // MalformedURLException 是 IOException 子类：一个 catch 覆盖 URL 不合法与连接失败。
            throw ChatTransportException(AiChatFailure.NETWORK, "openConnection failed", cause = e)
        }
        val conn = raw as? HttpsURLConnection
            ?: throw ChatTransportException(AiChatFailure.INVALID_CONFIG, "not an https url")
        if (conn.url.host.isNullOrBlank()) {
            throw ChatTransportException(AiChatFailure.INVALID_CONFIG, "missing host")
        }
        return conn.apply {
            // 不跟随重定向：POST 被 302 改写会丢 body（服务商回 405），跨域还有凭据外带风险。
            instanceFollowRedirects = false
            requestMethod = "POST"
            this.connectTimeout = connectTimeoutMs
            this.readTimeout = readTimeoutMs
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("Authorization", "Bearer $apiKey")
            doOutput = true
        }
    }

    /** POST 请求体并读回响应；非 2xx 截断错误体，不带 key。 */
    private fun postAndRead(conn: HttpsURLConnection, model: String, prompt: String): String {
        val body = JSONObject().apply {
            put("model", model)
            put("messages", org.json.JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("content", prompt)
            }))
            put("stream", false)
        }.toString()
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        if (code in REDIRECT_RANGE) {
            throw ChatTransportException(AiChatFailure.REDIRECT, "HTTP $code", code)
        }
        val success = code in HTTP_OK_RANGE
        val raw = readLimited(
            if (success) conn.inputStream else conn.errorStream,
            if (success) MAX_RESPONSE_CHARS else MAX_ERROR_BODY_CHARS,
        )
        if (!success) {
            // 错误体只留可诊断片段（服务商常回 JSON/HTML），由 app 按状态码出三语文案。
            throw ChatTransportException(
                AiChatFailure.HTTP_STATUS,
                raw.take(ERROR_BODY_CHARS).replace(WHITESPACE, " "),
                code,
            )
        }
        return raw
    }

    /**
     * 边读边判上限；超限立刻抛（`use` 会关流），**不把整段读进内存**。
     *
     * `limit` 是字符数不是字节数：UTF-8 下一个字符最多 4 字节，最坏 512 KB 字符 ≈ 2 MB 内存，
     * 对低端机仍然安全（原实现是「有多大读多大」）。
     */
    private fun readLimited(stream: InputStream?, limit: Int): String {
        if (stream == null) return ""
        val out = StringBuilder()
        stream.bufferedReader(Charsets.UTF_8).use { reader ->
            val chunk = CharArray(READ_CHUNK_CHARS)
            while (true) {
                val read = reader.read(chunk)
                if (read < 0) break
                if (out.length + read > limit) {
                    out.append(chunk, 0, (limit - out.length).coerceAtLeast(0))
                    throw ChatTransportException(
                        AiChatFailure.RESPONSE_TOO_LARGE,
                        "limitChars=$limit read=${out.length + read}",
                    )
                }
                out.append(chunk, 0, read)
            }
        }
        return out.toString()
    }

    /** 只取 `choices[0].message.content`；空内容按失败处理。 */
    private fun extractContent(raw: String): String {
        // BOM 不算 JSON 空白，org.json 会直接抛「not a JSONObject」；部分反向代理会加。
        val text = raw.trim().removePrefix("\uFEFF").trim()
        if (text.isEmpty()) {
            throw ChatTransportException(AiChatFailure.EMPTY_RESPONSE, "empty body")
        }
        val content = JSONObject(text)
            .optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optString("content")
        if (content.isNullOrEmpty()) {
            throw ChatTransportException(AiChatFailure.BAD_RESPONSE, "missing choices[0].message.content")
        }
        return content
    }

    private companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 8_000
        const val DEFAULT_READ_TIMEOUT_MS = 30_000
        /** 非 2xx 错误体上屏长度（字符）——只取可诊断片段。 */
        const val ERROR_BODY_CHARS = 160
        /** 成功响应上限（字符）：正常 chat 回复几 KB，512 KB 足够且挡住异常巨体。 */
        const val MAX_RESPONSE_CHARS = 512 * 1024
        /** 错误体上限：诊断片段够用，不把整页 HTML 读进内存。 */
        const val MAX_ERROR_BODY_CHARS = 8 * 1024
        const val READ_CHUNK_CHARS = 4 * 1024
        /** HTTP 成功状态码区间（2xx）。 */
        val HTTP_OK_RANGE = 200..299
        /** 重定向区间（3xx）：显式拒，不跟随。 */
        val REDIRECT_RANGE = 300..399
        val WHITESPACE = Regex("\\s+")
    }
}
