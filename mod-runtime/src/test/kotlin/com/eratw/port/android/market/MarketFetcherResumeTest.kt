package com.eratw.port.android.market

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/**
 * 断点续传定向用例：本地 HttpServer 只替换线路层（[MarketFetcher] 的 openConnection 测试缝），
 * URL 闸仍核真实 https 白名单字面。
 */
class MarketFetcherResumeTest {

    private lateinit var server: HttpServer
    private lateinit var dir: File
    private var port: Int = 0

    private val requestUrl = "https://eratw-android.asia/vault/x.zip"

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("market-resume-").toFile()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
        dir.deleteRecursively()
    }

    private fun fetcher() = MarketFetcher { url ->
        URL("http://127.0.0.1:$port${url.path}").openConnection() as HttpURLConnection
    }

    private fun request(maxBytes: Long = 1024L) =
        MarketFetcher.ContainerDownload(dir, maxBytes, 5_000L)

    private fun partOf(stagingName: String) = File(dir, MarketFetcher.resumablePartName(stagingName))

    private fun exchangeBody(exchange: HttpExchange, status: Int, body: ByteArray, headers: Map<String, String> = emptyMap()) {
        for ((k, v) in headers) exchange.responseHeaders.add(k, v)
        exchange.sendResponseHeaders(status, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
    }

    @Test
    fun `对端断流后保留断点，第二次按 Range 续传补齐整包`() {
        val calls = AtomicInteger(0)
        val body = "0123456789".toByteArray()
        server.createContext("/vault/x.zip") { ex ->
            val n = calls.incrementAndGet()
            if (n == 1) {
                // 声明 10B 只发 5B 就关流：对端提前断流
                ex.sendResponseHeaders(200, 10L)
                try {
                    ex.responseBody.write(body, 0, 5)
                    ex.responseBody.flush()
                } catch (_: IOException) {
                } finally {
                    ex.close()
                }
            } else {
                assertEquals("bytes=5-", ex.requestHeaders.getFirst("Range"))
                exchangeBody(
                    ex, 206, body.copyOfRange(5, 10),
                    mapOf("Content-Range" to "bytes 5-9/10"),
                )
            }
        }
        val stagingName = "pack-1.0.0.zip"
        val first = runCatching {
            fetcher().downloadToStagingResumable(request(), requestUrl, stagingName, null)
        }
        assertTrue("首轮必须失败（断流或提前结束），实际=$first", first.isFailure)
        val part = partOf(stagingName)
        assertTrue("首轮断点必须保留", part.isFile)
        assertEquals(5L, part.length())

        val second = fetcher().downloadToStagingResumable(request(), requestUrl, stagingName, null)
        assertEquals(10L, second.bytes)
        assertEquals(206, second.status)
        assertArrayEquals(body, File(dir, stagingName).readBytes())
        assertFalse("收口后断点文件必须被移走", part.exists())
        assertEquals(2, calls.get())
    }

    @Test
    fun `服务端忽略 Range 返回 200 时截断断点从头重写`() {
        partOf("p.zip").writeBytes("OLD".toByteArray())
        val body = "ABCDE".toByteArray()
        server.createContext("/vault/x.zip") { ex ->
            assertEquals("bytes=3-", ex.requestHeaders.getFirst("Range"))
            exchangeBody(ex, 200, body)
        }
        val result = fetcher().downloadToStagingResumable(request(), requestUrl, "p.zip", null)
        assertEquals(5L, result.bytes)
        assertEquals(200, result.status)
        assertArrayEquals(body, File(dir, "p.zip").readBytes())
        assertFalse(partOf("p.zip").exists())
    }

    @Test
    fun `Content-Range 起点不符时删断点并给出可重试拒绝`() {
        partOf("p.zip").writeBytes("OLD".toByteArray())
        server.createContext("/vault/x.zip") { ex ->
            exchangeBody(
                ex, 206, "XYZ".toByteArray(),
                mapOf("Content-Range" to "bytes 0-2/10"),
            )
        }
        try {
            fetcher().downloadToStagingResumable(request(), requestUrl, "p.zip", null)
            fail("起点不符必须拒绝")
        } catch (e: MarketFetcher.RejectException) {
            assertEquals(MarketRejectCodes.DOWNLOAD_FAILED, e.code)
            assertTrue("起点不符 = 断点作废，可重试从头下", e.retryable)
        }
        assertFalse("坏断点必须删除", partOf("p.zip").exists())
        assertFalse(File(dir, "p.zip").exists())
    }

    @Test
    fun `416 删断点并可重试`() {
        partOf("p.zip").writeBytes("OLD".toByteArray())
        server.createContext("/vault/x.zip") { ex ->
            ex.sendResponseHeaders(416, -1)
            ex.close()
        }
        try {
            fetcher().downloadToStagingResumable(request(), requestUrl, "p.zip", null)
            fail("416 必须拒绝")
        } catch (e: MarketFetcher.RejectException) {
            assertEquals(MarketRejectCodes.DOWNLOAD_FAILED, e.code)
            assertTrue(e.retryable)
        }
        assertFalse(partOf("p.zip").exists())
    }

    @Test
    fun `5xx 与 429 标记可重试，404 不可重试`() {
        val status = AtomicInteger(503)
        server.createContext("/vault/x.zip") { ex ->
            ex.sendResponseHeaders(status.get(), -1)
            ex.close()
        }
        for ((code, retryable) in listOf(503 to true, 429 to true, 408 to true, 404 to false, 403 to false)) {
            status.set(code)
            try {
                fetcher().downloadToStagingResumable(request(), requestUrl, "p.zip", null)
                fail("HTTP $code 必须拒绝")
            } catch (e: MarketFetcher.RejectException) {
                assertEquals(MarketRejectCodes.DOWNLOAD_FAILED, e.code)
                assertEquals("HTTP $code", retryable, e.retryable)
            }
        }
        assertFalse("4xx/5xx 不碰已有断点", partOf("p.zip").exists())
    }

    @Test
    fun `Content-Range 解析只认 bytes start-end-total 形态`() {
        assertEquals(ContentRange(5, 9, 10), parseContentRange("bytes 5-9/10"))
        assertEquals(ContentRange(0, 0, null), parseContentRange("bytes 0-0/*"))
        assertNull(parseContentRange(null))
        assertNull(parseContentRange("bytes */10"))
        assertNull(parseContentRange("bytes 9-5/10"))
        assertNull(parseContentRange("bytes 0-10/10"))
        assertNull(parseContentRange("items 0-1/2"))
    }

    @Test
    fun `非续传下载保持旧口径：中断删临时文件且不留断点`() {
        server.createContext("/vault/x.zip") { ex ->
            ex.sendResponseHeaders(200, 10L)
            try {
                ex.responseBody.write("01234".toByteArray())
                ex.responseBody.flush()
            } catch (_: IOException) {
            } finally {
                ex.close()
            }
        }
        try {
            fetcher().downloadToStaging(request(), requestUrl, "p.zip", null)
            fail("断流必须失败")
        } catch (_: IOException) {
        }
        assertFalse(File(dir, "p.zip").exists())
        assertFalse(partOf("p.zip").exists())
        assertTrue("非续传模式不得留下临时文件", (dir.listFiles() ?: emptyArray()).toList().none { it.name.endsWith(".tmp") })
    }
}