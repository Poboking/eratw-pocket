package com.eratw.port.android

import com.kotera.port.core.plugin.PluginHttpPort
import com.kotera.port.core.plugin.PluginHttpRequest
import com.kotera.port.core.plugin.PluginHttpResult
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 插件 HTTP 端口的 Android 实现（`HttpURLConnection`，无第三方依赖）。
 *
 * 服务 261220 AI 对话补丁的两条通道：
 * - `ChatCallSharp` 的 `Chat`（OpenAI 兼容 `/chat/completions` 或自定义 `message` 端点）；
 * - `HttpSharp` 的 `HttpGet`（拉 `/models` 列表、探 TTS `/docs`）与 `HttpPostDownload`
 *   （GPT-SoVITS `/tts` 下载 wav 到 `<游戏根>/sound/`）。
 *
 * ## 纪律
 * - **不抛异常**：任何 IO/协议/保存错误收成 [PluginHttpResult.error]（httpStatus = 0），
 *   由 core 按各插件语义翻成 `HttpError` / `LastError` 文本；
 * - **允许 http 与 https**：上游 TTS 默认地址就是 `http://127.0.0.1:9880`，自定义中转也常
 *   走明文 http；Manifest 已显式放开明文流量以对齐上游行为；
 * - **不跟随重定向**：302 会把 POST 改写成 GET（丢 body），跨域重定向还可能把
 *   `Authorization` 带出去；3xx 原样按非 2xx 报给 core；
 * - **响应体限长**：成功体 [MAX_RESPONSE_BYTES]、错误体 [MAX_ERROR_BYTES]、下载
 *   [MAX_DOWNLOAD_BYTES]，边读边判，挡住异常巨体把低端机打 OOM；
 * - **下载路径锁在游戏根内**：ERB 传相对路径 `sound/xxx.wav`，解析后必须仍在
 *   `gameRoot` 之下（防路径穿越写出游戏目录）。
 */
internal class AndroidPluginHttpPort(private val gameRoot: String) : PluginHttpPort {

    override fun request(spec: PluginHttpRequest): PluginHttpResult {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL(spec.url.trim())
            val opened = url.openConnection() as? HttpURLConnection
                ?: return PluginHttpResult(error = "不支持的 URL 协议：${url.protocol}")
            connection = opened
            configure(opened, spec)
            val bodyBytes = spec.body?.toByteArray(Charsets.UTF_8)
            if (bodyBytes != null) {
                opened.doOutput = true
                if (!hasContentType(spec.headers) && spec.contentType != null) {
                    opened.setRequestProperty("Content-Type", spec.contentType)
                }
                opened.outputStream.use { it.write(bodyBytes) }
            }
            readResponse(opened, spec)
        } catch (e: IOException) {
            PluginHttpResult(error = e.message ?: e::class.java.simpleName)
        } catch (e: SecurityException) {
            PluginHttpResult(error = e.message ?: e::class.java.simpleName)
        } catch (e: IllegalArgumentException) {
            PluginHttpResult(error = e.message ?: e::class.java.simpleName)
        } finally {
            connection?.disconnect()
        }
    }

    private fun readResponse(conn: HttpURLConnection, spec: PluginHttpRequest): PluginHttpResult {
        val code = conn.responseCode
        val reason = conn.responseMessage.orEmpty()
        val success = code in PluginHttpResult.HTTP_OK_RANGE
        val downloadPath = spec.downloadPath
        if (success && downloadPath != null) {
            val bytes = readBytes(conn.inputStream, MAX_DOWNLOAD_BYTES)
            writeDownload(downloadPath, bytes)
            return PluginHttpResult(httpStatus = code, reasonPhrase = reason, body = "")
        }
        val stream = if (success) conn.inputStream else conn.errorStream
        val text = readText(stream, if (success) MAX_RESPONSE_BYTES else MAX_ERROR_BYTES)
        return PluginHttpResult(httpStatus = code, reasonPhrase = reason, body = text)
    }

    private fun configure(conn: HttpURLConnection, spec: PluginHttpRequest) {
        conn.instanceFollowRedirects = false
        conn.requestMethod = spec.method
        conn.connectTimeout = minOf(spec.timeoutMs, MAX_CONNECT_TIMEOUT_MS).toInt()
        conn.readTimeout = spec.timeoutMs.coerceIn(MIN_TIMEOUT_MS, Int.MAX_VALUE.toLong()).toInt()
        conn.setRequestProperty("Accept-Encoding", "identity")
        for ((name, value) in spec.headers) {
            conn.setRequestProperty(name, value)
        }
    }

    private fun hasContentType(headers: Map<String, String>): Boolean =
        headers.keys.any { it.equals("Content-Type", ignoreCase = true) }

    private fun readText(stream: InputStream?, limitBytes: Int): String {
        if (stream == null) return ""
        return String(readBytes(stream, limitBytes), Charsets.UTF_8)
    }

    /** 读取流至多 [limitBytes] 字节；超限即停（截断），不把整段读进内存。 */
    private fun readBytes(stream: InputStream, limitBytes: Int): ByteArray {
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(minOf(READ_BUFFER_BYTES, limitBytes))
            var total = 0
            while (total < limitBytes) {
                val read = input.read(buffer, 0, minOf(buffer.size, limitBytes - total))
                if (read < 0) break
                out.write(buffer, 0, read)
                total += read
            }
            return out.toByteArray()
        }
    }

    private fun writeDownload(relativePath: String, bytes: ByteArray) {
        val root = File(gameRoot).canonicalFile
        val target = File(root, relativePath).canonicalFile
        val rootPrefix = root.path + File.separator
        if (target.path != root.path && !target.path.startsWith(rootPrefix)) {
            throw IOException("保存路径越界：$relativePath")
        }
        target.parentFile?.mkdirs()
        target.writeBytes(bytes)
    }

    private companion object {
        const val MAX_CONNECT_TIMEOUT_MS: Long = 15_000L
        const val MIN_TIMEOUT_MS: Long = 1_000L
        const val READ_BUFFER_BYTES: Int = 8 * 1024
        const val MAX_RESPONSE_BYTES: Int = 8 * 1024 * 1024
        const val MAX_ERROR_BYTES: Int = 256 * 1024
        const val MAX_DOWNLOAD_BYTES: Int = 64 * 1024 * 1024
    }
}
