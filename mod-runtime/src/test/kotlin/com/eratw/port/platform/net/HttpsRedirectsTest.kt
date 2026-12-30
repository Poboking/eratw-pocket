package com.eratw.port.platform.net

import com.eratw.port.android.market.TinyHttpServer
import com.kotera.port.platform.net.HttpsRedirects
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

/**
 * 逐跳重核跟跳循环的定向单测（市场取数 / 更新链共用的那一份）。
 *
 * 假栈复用 `MarketFetcherTest` 里的 [TinyHttpServer]（裸 `ServerSocket` 写的 HTTP/1.1 子集，
 * 同模块测试源集可见）：把「任意 URL 的连接」映射到 `http://127.0.0.1:<port><同一 path>`，
 * 闸照旧核真实 URL 字面，于是「https → http」这类中间跳能在本地完整复现。
 *
 * 反向证明锚：
 * - `per hop gate rejects an intermediate plain http hop` 摘掉循环顶部的 `policy(current)`
 *   即转红（终态仍是 https，只看落点判不出来）；
 * - `redirects are never auto followed by the jdk` 把 `instanceFollowRedirects` 置回 true
 *   即转红（届时 `conn.url` 直接是终态、跳数不再可控）；
 * - `hop budget is enforced` 摘掉 `hops > MAX_HOPS` 即死循环/超时转红。
 */
class HttpsRedirectsTest {

    private lateinit var server: TinyHttpServer

    @Before
    fun startServer() {
        server = TinyHttpServer { path -> route(path) }
        server.start()
    }

    @After
    fun stopServer() {
        server.stop()
    }

    private fun route(path: String): TinyHttpServer.Response = when (path) {
        "/final" -> TinyHttpServer.body(200, "ok".toByteArray())
        "/hop" -> TinyHttpServer.redirect("https://github.com/final")
        "/hop-http" -> TinyHttpServer.redirect("http://github.com/final")
        "/hop-userinfo" -> TinyHttpServer.redirect("https://github.com@evil.example.com/final")
        "/hop-noloc" -> TinyHttpServer.Response(302)
        "/hop-garbage" -> TinyHttpServer.Response(302, mapOf("Location" to "https://[bad"))
        "/loop" -> TinyHttpServer.redirect("https://github.com/loop")
        "/notfound" -> TinyHttpServer.body(404, "nope".toByteArray())
        else -> TinyHttpServer.body(404, "unknown path".toByteArray())
    }

    /** 白名单内 URL → 本地假栈（闸照核真实 URL 字面）。 */
    private fun open(url: URL): HttpURLConnection =
        URL("http://127.0.0.1:${server.port}${url.path}").openConnection() as HttpURLConnection

    private fun gateway(path: String) = "https://github.com$path"

    private fun rejects(kind: HttpsRedirects.Kind, block: () -> Unit): HttpsRedirects.RejectedException = try {
        block()
        fail("期望拒绝 $kind，实际成功")
        error("unreachable")
    } catch (e: HttpsRedirects.RejectedException) {
        assertEquals(kind, e.kind)
        e
    }

    /* ---------------- 纯判据面 ---------------- */

    @Test
    fun `https gate accepts plain https and names every rejection`() {
        assertNull(HttpsRedirects.httpsProblem("https://github.com/x"))
        assertTrue(HttpsRedirects.httpsProblem("http://github.com/x")!!.contains("https"))
        assertTrue(HttpsRedirects.httpsProblem("https:///x")!!.contains("主机"))
        assertTrue(HttpsRedirects.httpsProblem("https://github.com@evil.example.com/x")!!.contains("userinfo"))
        // 解析不了的串不许被当作放行
        assertTrue(HttpsRedirects.httpsProblem("https://[bad") != null)
    }

    /* ---------------- 线路面 ---------------- */

    @Test
    fun `redirects are never auto followed by the jdk`() {
        val terminal = HttpsRedirects.follow(gateway("/hop"), ::open)
        assertFalse(terminal.conn.instanceFollowRedirects)
        assertEquals("https://github.com/final", terminal.url)
        assertEquals(200, terminal.status)
        terminal.conn.disconnect()
    }

    @Test
    fun `per hop gate rejects an intermediate plain http hop`() {
        rejects(HttpsRedirects.Kind.URL_FORBIDDEN) {
            HttpsRedirects.follow(gateway("/hop-http"), ::open)
        }
    }

    @Test
    fun `per hop gate rejects redirect targets carrying userinfo`() {
        rejects(HttpsRedirects.Kind.URL_FORBIDDEN) {
            HttpsRedirects.follow(gateway("/hop-userinfo"), ::open)
        }
    }

    @Test
    fun `hop budget is enforced`() {
        rejects(HttpsRedirects.Kind.TOO_MANY_HOPS) {
            HttpsRedirects.follow(gateway("/loop"), ::open)
        }
    }

    @Test
    fun `redirect without location is rejected`() {
        rejects(HttpsRedirects.Kind.MISSING_LOCATION) {
            HttpsRedirects.follow(gateway("/hop-noloc"), ::open)
        }
    }

    @Test
    fun `redirect with unparsable location is rejected`() {
        rejects(HttpsRedirects.Kind.MISSING_LOCATION) {
            HttpsRedirects.follow(gateway("/hop-garbage"), ::open)
        }
    }

    @Test
    fun `connection failure is reported as request failed`() {
        rejects(HttpsRedirects.Kind.REQUEST_FAILED) {
            HttpsRedirects.follow(
                startUrl = gateway("/final"),
                // 指到一个必然被拒的端口：建连失败必须折成 REQUEST_FAILED，而不是冒成别的类型
                open = { url -> URL("http://127.0.0.1:1${url.path}").openConnection() as HttpURLConnection },
            )
        }
    }

    @Test
    fun `non redirect statuses are handed back verbatim`() {
        val terminal = HttpsRedirects.follow(gateway("/notfound"), ::open)
        assertEquals(404, terminal.status)
        terminal.conn.disconnect()
    }

    @Test
    fun `custom policy receives every hop url`() {
        val seen = mutableListOf<String>()
        val terminal = HttpsRedirects.follow(
            startUrl = gateway("/hop"),
            open = ::open,
            policy = { url ->
                seen += url
                HttpsRedirects.httpsProblem(url)
            },
        )
        // 终态落点会再过一次闸（「逐跳闸管跳、落点闸管落」），故最后一项重复出现
        assertEquals(listOf(gateway("/hop"), "https://github.com/final"), seen.take(2))
        assertEquals("https://github.com/final", seen.last())
        terminal.conn.disconnect()
    }

    @Test
    fun `start url is gated before any connection is opened`() {
        var opened = 0
        rejects(HttpsRedirects.Kind.URL_FORBIDDEN) {
            HttpsRedirects.follow(
                startUrl = "http://github.com/final",
                open = { url ->
                    opened++
                    open(url)
                },
            )
        }
        assertEquals("首跳之前就该拦下，不许真建连", 0, opened)
    }
}
