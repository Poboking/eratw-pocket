package com.eratw.port.android.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL

/**
 * 发布上传口（[MarketPublisher]）的定向单测。
 *
 * 两条线：
 * 1. **回执解读**（纯函数）：200 / 403 `rejected` / 5xx / 半截回执各一条，判的是「作者最后
 *    看到什么」——把 5xx 说成「被拒」会让人去改包，把 `rejected` 说成网络问题会让人一直重试。
 * 2. **线上形态**：用本地裸 socket 假栈接一次真实请求，钉住三个头（口令 / 容器摘要 / 长度）
 *    与 body 字节 —— 这三个少一个端点就拒，而失败面在客户端看起来只是「上传失败」。
 */
class MarketPublisherTest {

    /* ---- 回执解读 ---- */

    private val publisher = MarketPublisher()

    @Test
    fun `200 且回执完整才算 Accepted`() {
        val out = publisher.interpret(
            200,
            OK_BODY.replace("/pull/7", "/pull/7"),
        )
        val accepted = out as MarketPublisher.Outcome.Accepted
        assertEquals("https://github.com/Poboking/eratw-market/pull/7", accepted.prUrl)
        assertEquals("demo.pack", accepted.id)
        assertEquals("kojo-pack", accepted.kind)
        assertEquals(false, accepted.reused)
    }

    @Test
    fun `200 但缺 PR 链接按未到达处理`() {
        val out = publisher.interpret(200, """{"ok":true,"id":"demo.pack","version":"1.0.0"}""")
        assertTrue("回执不完整不能报成功，否则作者找不到 PR：$out", out is MarketPublisher.Outcome.Unreachable)
    }

    @Test
    fun `端点拒收要原样带出机器码与人话`() {
        val out = publisher.interpret(
            400,
            """{"rejected":{"code":"manifest-mismatch","message":"清单声明了 files/ghost.ERB，但 ZIP 里没有这个文件"}}""",
        )
        val rejected = out as MarketPublisher.Outcome.Rejected
        assertEquals("manifest-mismatch", rejected.code)
        assertTrue(rejected.message.contains("ghost.ERB"))
    }

    @Test
    fun `5xx 归为可重试而不是作者改包`() {
        val out = publisher.interpret(503, """{"rejected":{"code":"publisher-offline","message":"发布通道尚未配置"}}""")
        assertTrue("带 rejected 的 503 仍按端点明说处理：$out", out is MarketPublisher.Outcome.Rejected)
        val bare = publisher.interpret(502, "Bad Gateway")
        assertTrue("裸 5xx 必须是可重试：$bare", bare is MarketPublisher.Outcome.Unreachable)
    }

    @Test
    fun `非 JSON 回执也不崩`() {
        val out = publisher.interpret(500, "<html>oops</html>")
        assertTrue(out is MarketPublisher.Outcome.Unreachable)
    }

    /* ---- 线上形态 ---- */

    private class StubServer(private val status: Int, private val body: String) : AutoCloseable {
        private val socket = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val port: Int get() = socket.localPort
        private var seen: Map<String, String> = emptyMap()
        private var seenBody: ByteArray = ByteArray(0)

        private val thread = Thread {
            runCatching {
                socket.accept().use { conn ->
                    // 按字节读到头部边界再精确读 Content-Length：用 BufferedReader 会把它预读的
                    // body 前缀一起吞进缓冲，后续按长度补齐时等不到数据 —— 双方互等直到超时。
                    val input = conn.getInputStream()
                    val raw = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    var headEnd = -1
                    while (headEnd < 0) {
                        val n = input.read(chunk)
                        if (n < 0) break
                        raw.write(chunk, 0, n)
                        headEnd = indexOfHeaderEnd(raw.toByteArray())
                    }
                    val headBytes = raw.toByteArray()
                    val headText = String(headBytes, 0, headEnd + 4, Charsets.ISO_8859_1)
                    val headers = LinkedHashMap<String, String>()
                    for (line in headText.split("\r\n")) {
                        val idx = line.indexOf(':')
                        if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                    }
                    val len = headers["content-length"]?.toIntOrNull() ?: 0
                    val bodyBuf = java.io.ByteArrayOutputStream()
                    val carry = headBytes.size - (headEnd + 4)
                    if (carry > 0) bodyBuf.write(headBytes, headEnd + 4, carry)
                    while (bodyBuf.size() < len) {
                        val n = input.read(chunk, 0, minOf(chunk.size, len - bodyBuf.size()))
                        if (n < 0) break
                        bodyBuf.write(chunk, 0, n)
                    }
                    synchronized(this@StubServer) {
                        seen = headers
                        seenBody = bodyBuf.toByteArray()
                    }
                    val payload = body.toByteArray(Charsets.UTF_8)
                    val head = "HTTP/1.1 $status Stub\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${payload.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    conn.getOutputStream().apply {
                        write(head.toByteArray(Charsets.ISO_8859_1))
                        write(payload)
                        flush()
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        /** 找 `\r\n\r\n` 的起点；找不到回 -1。 */
        private fun indexOfHeaderEnd(bytes: ByteArray): Int {
            for (i in 0..(bytes.size - HEADER_END_BYTES.size)) {
                if (bytes.copyOfRange(i, i + HEADER_END_BYTES.size).contentEquals(HEADER_END_BYTES)) return i
            }
            return -1
        }

        fun headers(): Map<String, String> = synchronized(this) { seen }
        fun body(): ByteArray = synchronized(this) { seenBody }

        override fun close() {
            runCatching { socket.close() }
            runCatching { thread.join(1_000) }
        }
    }

    private fun samplePack(): BuiltPack {
        val built = MarketPackBuilder.build(
            MarketPackBuilder.Draft(
                id = "demo.pack",
                version = "1.0.0",
                name = "演示",
                author = "作者",
                license = "CC0",
                minAppVersion = "0.2.480",
            ),
            listOf(MarketPackBuilder.SourceFile("a.ERB", "x".toByteArray())),
        )
        return built
    }

    @Test
    fun `上传带齐三个头且 body 就是容器字节`() {
        StubServer(
            200,
            OK_BODY.replace("/pull/7", "/pull/3"),
        ).use { server ->
            val pack = samplePack()
            val out = publisher.publish("http://127.0.0.1:${server.port}", "tok-123", "player-abc", pack)
            assertTrue("应成功：$out", out is MarketPublisher.Outcome.Accepted)
            val h = server.headers()
            assertEquals("tok-123", h["x-eratw-token"])
            assertEquals(pack.sha256, h["x-market-zip-sha256"])
            assertEquals("player-abc", h["x-eratw-player"])
            assertEquals("application/zip", h["content-type"])
            assertTrue("body 必须逐字节等于容器", server.body().contentEquals(pack.zipBytes))
        }
    }

    @Test
    fun `端点拒收原样回到 UI`() {
        StubServer(403, """{"rejected":{"code":"forbidden","message":"凭据不符：请更新到最新版客户端"}}""").use { server ->
            val out = publisher.publish("http://127.0.0.1:${server.port}", "bad", null, samplePack())
            val rejected = out as? MarketPublisher.Outcome.Rejected
            assertTrue("应为 Rejected，实际 $out", rejected != null)
            assertEquals("forbidden", rejected!!.code)
            assertTrue(rejected.message.contains("更新"))
        }
    }

    @Test
    fun `端点为空直接给出可行动提示`() {
        val out = publisher.publish("", "tok", null, samplePack())
        assertTrue(out is MarketPublisher.Outcome.Unreachable)
        assertTrue((out as MarketPublisher.Outcome.Unreachable).message.contains("未启用"))
    }

    @Test
    fun `连不上归为可重试`() {
        // 0 端口不监听：连接必然失败
        val out = publisher.publish("http://127.0.0.1:1", "tok", null, samplePack())
        assertTrue("网络失败必须可重试：$out", out is MarketPublisher.Outcome.Unreachable)
    }

    @Test
    fun `端点已带路由时不再重复拼接`() {
        assertEquals(
            "https://eratw-android.asia/market/publish",
            captureUrl("https://eratw-android.asia/market/publish"),
        )
    }

    @Test
    fun `裸基址与上报面完整地址都归到同一个发布端点`() {
        // 出包注入的是上报面地址（带 /report），按「基址 + 路径」拼会 404 —— 这条钉住同源重拼
        assertEquals(
            "https://eratw-android.asia/market/publish",
            captureUrl("https://eratw-android.asia/report"),
        )
        assertEquals(
            "https://eratw-android.asia/market/publish",
            captureUrl("https://eratw-android.asia/"),
        )
        assertEquals(
            "http://127.0.0.1:8/market/publish",
            captureUrl("http://127.0.0.1:8/report"),
        )
    }

    @Test
    fun `地址不合法给可行动提示而不是崩`() {
        val out = publisher.publish("not a url", "tok", null, samplePack())
        val unreachable = out as? MarketPublisher.Outcome.Unreachable
        assertTrue("应为可重试的人话：$out", unreachable != null)
        assertTrue(unreachable!!.message.contains("不合法"))
    }

    /** 把 [endpoint] 经 [MarketPublisher] 拼出来的地址抓下来（不真发请求）。 */
    private fun captureUrl(endpoint: String): String {
        val captured = java.util.concurrent.atomic.AtomicReference<String>()
        val publisher = MarketPublisher(openConnection = { url ->
            captured.set(url.toString())
            URL("http://127.0.0.1:1").openConnection() as HttpURLConnection
        })
        publisher.publish(endpoint, "tok", null, samplePack())
        return captured.get()
    }

    /* ---- 体积闸：超限在本地拒，不把几十 MB 传完再吃 413 ---- */

    @Test
    fun `容器超上传上限在本地就拒`() {
        val huge = BuiltPack(
            zipBytes = ByteArray((MarketContract.MAX_UPLOAD_BYTES + 1).toInt()),
            manifestJson = "{}",
            sha256 = "0".repeat(64),
            fileCount = 1,
            unpackedBytes = 0,
        )
        var opened = false
        val publisher = MarketPublisher(openConnection = { url ->
            opened = true
            URL("http://127.0.0.1:${url.port}").openConnection() as HttpURLConnection
        })
        val out = publisher.publish("http://127.0.0.1:1", "tok", null, huge)
        val unreachable = out as? MarketPublisher.Outcome.Unreachable
        assertTrue("超限必须本地拒（实际 $out）", unreachable != null)
        assertEquals("与 Worker 413 同码，作者两边看到同一类问题", PublishCodes.ZIP_TOO_BIG, unreachable!!.code)
        assertTrue("超限不该发请求", !opened)
    }

    /* ---- 拒因码：UI 按它出三语，未知码回退端点原话 ---- */

    @Test
    fun `通道前置拒因各带自己的码`() {
        assertEquals(
            PublishCodes.CHANNEL_DISABLED,
            (publisher.publish("", "tok", null, samplePack()) as MarketPublisher.Outcome.Unreachable).code,
        )
        assertEquals(
            PublishCodes.ENDPOINT_INVALID,
            (publisher.publish("not a url", "tok", null, samplePack()) as MarketPublisher.Outcome.Unreachable).code,
        )
    }

    @Test
    fun `回执不完整与裸 5xx 带可重试码`() {
        assertEquals(
            PublishCodes.RECEIPT_INCOMPLETE,
            (publisher.interpret(200, """{"ok":true,"id":"demo.pack","version":"1.0.0"}""")
                as MarketPublisher.Outcome.Unreachable).code,
        )
        assertEquals(
            PublishCodes.SERVER_UNAVAILABLE,
            (publisher.interpret(502, "Bad Gateway") as MarketPublisher.Outcome.Unreachable).code,
        )
        assertEquals(
            PublishCodes.HTTP_ERROR,
            (publisher.interpret(400, "<html>oops</html>") as MarketPublisher.Outcome.Unreachable).code,
        )
    }

    @Test
    fun `pr-failed 的 pendingKey 原样透出`() {
        val out = publisher.interpret(
            409,
            """{"rejected":{"code":"pr-failed","message":"开 PR 时出错","pendingKey":"market/pending/1733.zip"}}""",
        )
        val rejected = out as MarketPublisher.Outcome.Rejected
        assertEquals("pr-failed", rejected.code)
        assertEquals("market/pending/1733.zip", rejected.pendingKey)
    }

    /* ---- 读回执超时随包体伸缩：固定 60s 会把弱网大包描成「失败但实际成功」 ---- */

    @Test
    fun `读回执超时按体积分段伸缩`() {
        assertEquals(
            "小包至少给足基础段",
            READ_TIMEOUT_BASE_MS.toInt(),
            publisher.readTimeoutMs(0),
        )
        val oneMiB = READ_TIMEOUT_BASE_MS.toInt() + 1_000
        assertEquals("每 MiB 加 1s（与下载面同口径）", oneMiB, publisher.readTimeoutMs(1024 * 1024))
        val thirtyTwoMiB = READ_TIMEOUT_BASE_MS.toInt() + 32_000
        assertEquals("上传上限 32 MiB 时约 92s", thirtyTwoMiB, publisher.readTimeoutMs(32 * 1024 * 1024))
    }

    /* ---- 进度回调：作者在弱网上传中能看到「传到哪儿了」 ---- */

    @Test
    fun `上传中按已写字节回调进度且终值等于包体`() {
        StubServer(200, OK_BODY.replace("/pull/7", "/pull/9")).use { server ->
            val pack = samplePack()
            val progress = java.util.concurrent.CopyOnWriteArrayList<Long>()
            val out = publisher.publish(
                "http://127.0.0.1:${server.port}",
                "tok",
                null,
                pack,
                onProgress = { progress += it },
            )
            assertTrue("应成功：$out", out is MarketPublisher.Outcome.Accepted)
            assertTrue("进度必须单调不减", progress.zipWithNext().all { (a, b) -> a <= b })
            assertEquals("终值 = 包体总长", pack.zipBytes.size.toLong(), progress.last())
            assertTrue("回调不能密到刷屏（分块 ≥ 每次字节）", progress.size <= pack.zipBytes.size / (256 * 1024) + 2)
        }
    }

    /* ---- 取消：弱网下几十 MB 可能传几分钟，作者要有出口 ---- */

    @Test
    fun `取消上传把作者从等待里放出来`() {
        HangingServer().use { server ->
            val publisher = MarketPublisher()
            val outcome = java.util.concurrent.atomic.AtomicReference<MarketPublisher.Outcome?>()
            val worker = Thread {
                outcome.set(publisher.publish("http://127.0.0.1:${server.port}", "tok", null, samplePack()))
            }.apply { isDaemon = true; start() }
            assertTrue("客户端应连上假服务端", server.awaitAccepted())
            publisher.cancel()
            worker.join(CANCEL_WAIT_MS)
            val result = outcome.get()
            assertEquals("取消要落成 Cancelled（不是「传失败了」）：$result", MarketPublisher.Outcome.Cancelled, result)
        }
    }

    @Test
    fun `取消之后还能立刻重发`() {
        val publisher = MarketPublisher()
        // 第一发的结局要拿在手里：不确认「取消确实收尾了」就重发，失败会被误读成单飞闸泄漏。
        val first = java.util.concurrent.atomic.AtomicReference<MarketPublisher.Outcome?>()
        HangingServer().use { server ->
            val worker = Thread {
                first.set(publisher.publish("http://127.0.0.1:${server.port}", "tok", null, samplePack()))
            }.apply { isDaemon = true; start() }
            assertTrue("客户端应连上假服务端", server.awaitAccepted())
            publisher.cancel()
            worker.join(CANCEL_WAIT_MS)
            assertTrue(
                "取消要在 ${CANCEL_WAIT_MS}ms 内把第一发落成 Cancelled：${first.get()}",
                first.get() is MarketPublisher.Outcome.Cancelled,
            )
        }
        // 同一个实例再发一次：单飞闸必须已放开（取消不能留下「上一次还没结束」）
        StubServer(200, OK_BODY).use { ok ->
            val out = publisher.publish("http://127.0.0.1:${ok.port}", "tok", null, samplePack())
            assertTrue("取消不该把单飞闸留关着：$out", out is MarketPublisher.Outcome.Accepted)
        }
    }

    /** 只接不回的服务端：把客户端钉在「等回执」上，用来验证取消能把它拉回来。 */
    private class HangingServer : AutoCloseable {
        private val socket = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        @Volatile
        private var seen = false
        val port: Int get() = socket.localPort

        private val thread = Thread {
            runCatching {
                socket.accept().use {
                    seen = true
                    // 不读不问不回：客户端会阻塞在 responseCode（本用例要的就是这个状态）
                    Thread.sleep(HANG_MS)
                }
            }
        }.apply { isDaemon = true; start() }

        /** 等客户端连上来（最多 [CONNECT_WAIT_MS]）。 */
        fun awaitAccepted(): Boolean {
            val deadline = System.nanoTime() + CONNECT_WAIT_MS * NANOS_PER_MS
            while (!seen && System.nanoTime() < deadline) Thread.sleep(POLL_MS)
            return seen
        }

        override fun close() {
            runCatching { socket.close() }
            thread.interrupt()
            runCatching { thread.join(CLOSE_WAIT_MS) }
        }
    }
}

/** 假栈的回执主体（只变 PR 号，字段集合不变）。 */
private const val OK_BODY = """{"ok":true,"prUrl":"https://github.com/Poboking/eratw-market/pull/7",""" +
    """"kind":"kojo-pack","id":"demo.pack","version":"1.0.0","reused":false}"""

/** HTTP 头结束序列。 */
private val HEADER_END_BYTES = byteArrayOf(13, 10, 13, 10)

/** 一秒的纳秒数（等待窗口换算）。 */
private const val NANOS_PER_MS = 1_000_000L

/** 等客户端连上假服务端的窗口。 */
private const val CONNECT_WAIT_MS = 5_000L

/** 轮询间隔。 */
private const val POLL_MS = 10L

/** 取消后等上传线程收尾的窗口（超过它说明取消没把阻塞打断）。 */
private const val CANCEL_WAIT_MS = 5_000L

/** 假服务端挂住多久（用例结束就 close，不会真等这么久）。 */
private const val HANG_MS = 20_000L

/** 关假服务端时等线程退出。 */
private const val CLOSE_WAIT_MS = 500L
