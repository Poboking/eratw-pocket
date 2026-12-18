package com.eratw.port.android.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** 资源包安装链定向用例：瞬时失败重试 / 退避读数 / 不可重试直停 / 取消清断点 / 残留清理。 */
class MarketResourceInstallerRetryTest {

    private val entry = MarketIndexEntry(
        kind = MarketContract.KIND_RESOURCE,
        id = "tw-bg",
        version = "1.0.0",
        name = "TW背景图资源包",
        author = "a",
        license = "MIT",
        redistribute = true,
        minAppVersion = "0.2.489",
        summary = null,
        sourceUrl = null,
        gameId = null,
        zipUrl = "https://eratw-android.asia/vault/tw.zip",
        zipSha256 = "00".repeat(32),
        zipBytes = 10L,
        fileCount = 1,
        unpackedBytes = 10L,
        coverUrl = null,
    )

    private class FakeFetcher(
        private val onCall: (
            call: Int,
            stagingDir: File,
            stagingName: String,
            onProgress: ((Long, Long) -> Unit)?,
        ) -> MarketFetcher.DownloadResult,
    ) : MarketFetcher() {
        var calls = 0

        override fun downloadToStagingResumable(
            request: MarketFetcher.ContainerDownload,
            url: String,
            stagingName: String,
            onProgress: ((doneBytes: Long, totalBytes: Long) -> Unit)?,
        ): MarketFetcher.DownloadResult {
            calls++
            return onCall(calls, request.stagingDir, stagingName, onProgress)
        }
    }

    private fun newCache(): File = Files.createTempDirectory("res-retry-").toFile()

    @Test
    fun `瞬时 IO 失败后重试一次并退避，第二次进入对账`() {
        val cache = newCache()
        val stale = File(cache, ".old-0.9.zip.part").apply { writeBytes("old".toByteArray()) }
        val sleeps = mutableListOf<Long>()
        val fetcher = FakeFetcher { call, dir, name, _ ->
            if (call == 1) throw IOException("Connection reset")
            val target = File(dir, name)
            target.writeBytes(ByteArray(10) { 1 })
            MarketFetcher.DownloadResult(10L, 206, entry.zipUrl)
        }
        val installer = MarketResourceInstaller(
            fetcher = fetcher,
            cacheDir = cache,
            sleep = { sleeps.add(it) },
            maxAttempts = 3,
        )
        val outcome = installer.install(entry, cache)
        assertEquals(2, fetcher.calls)
        assertEquals(listOf(1_000L), sleeps)
        assertTrue("第二次落地但摘要不符应进对账拒绝", outcome is MarketResourceInstallOutcome.Rejected)
        assertEquals(MarketRejectCodes.SHA_MISMATCH, (outcome as MarketResourceInstallOutcome.Rejected).code)
        assertFalse("别包的遗留断点必须被清掉", stale.exists())
    }

    @Test
    fun `连续 IO 失败用尽重试折成 DOWNLOAD_FAILED 而非导入失败`() {
        val cache = newCache()
        val sleeps = mutableListOf<Long>()
        val fetcher = FakeFetcher { _, _, _, _ -> throw IOException("Socket timeout") }
        val installer = MarketResourceInstaller(
            fetcher = fetcher,
            cacheDir = cache,
            sleep = { sleeps.add(it) },
            maxAttempts = 3,
        )
        val outcome = installer.install(entry, cache)
        assertEquals(3, fetcher.calls)
        assertEquals(listOf(1_000L, 2_000L), sleeps)
        assertTrue(outcome is MarketResourceInstallOutcome.Rejected)
        assertEquals(MarketRejectCodes.DOWNLOAD_FAILED, (outcome as MarketResourceInstallOutcome.Rejected).code)
        assertTrue(outcome.detail.contains("3"))
    }

    @Test
    fun `不可重试拒绝只尝试一次且不退避`() {
        val cache = newCache()
        val sleeps = mutableListOf<Long>()
        val fetcher = FakeFetcher { _, _, _, _ ->
            throw MarketFetcher.RejectException(MarketRejectCodes.DOWNLOAD_FAILED, "HTTP 状态非 2xx：404", retryable = false)
        }
        val installer = MarketResourceInstaller(
            fetcher = fetcher,
            cacheDir = cache,
            sleep = { sleeps.add(it) },
            maxAttempts = 5,
        )
        val outcome = installer.install(entry, cache)
        assertEquals(1, fetcher.calls)
        assertTrue(sleeps.isEmpty())
        assertEquals(MarketRejectCodes.DOWNLOAD_FAILED, (outcome as MarketResourceInstallOutcome.Rejected).code)
        assertTrue(outcome.detail.contains("404"))
    }

    @Test
    fun `取消时连同断点文件一并清掉`() {
        val cache = newCache()
        var cancel = false
        lateinit var partFile: File
        val fetcher = FakeFetcher { _, dir, name, onProgress ->
            partFile = File(dir, MarketFetcher.resumablePartName(name))
            partFile.writeBytes(ByteArray(5) { 7 })
            cancel = true
            onProgress?.invoke(5L, 10L)
            MarketFetcher.DownloadResult(5L, 200, entry.zipUrl)
        }
        val installer = MarketResourceInstaller(fetcher = fetcher, cacheDir = cache, sleep = {})
        val outcome = installer.install(entry, cache, cancelled = { cancel })
        assertEquals(MarketResourceInstallOutcome.Cancelled, outcome)
        assertEquals(1, fetcher.calls)
        assertFalse("取消一个字节的断点也不留", partFile.exists())
    }

    @Test
    fun `本包已有断点不被开工清理误删`() {
        val cache = newCache()
        val containerName = MarketContract.packContainerName(entry.id, entry.version)
        val part = File(cache, MarketFetcher.resumablePartName(containerName)).apply { writeBytes(ByteArray(4)) }
        val fetcher = FakeFetcher { _, _, _, _ -> throw IOException("still down") }
        val installer = MarketResourceInstaller(fetcher = fetcher, cacheDir = cache, sleep = {}, maxAttempts = 1)
        installer.install(entry, cache)
        assertTrue("续传前缀必须保留到下一次安装", part.isFile)
    }
}