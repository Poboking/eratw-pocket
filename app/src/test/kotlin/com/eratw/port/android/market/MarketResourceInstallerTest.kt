package com.eratw.port.android.market

import com.eratw.port.platform.storage.ResourcePackPhase
import com.eratw.port.platform.storage.ResourcePackProgress
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 资源包专用安装链的定向单测（CONTRACT-ASSETVAULT §2 要求 6）：纯 JVM，不碰 Android API。
 *
 * 断言的是链上的五件事：两段真实进度、1 GiB 上限与大包超时、整包 sha 对账、非 zip / 7z 拒收、
 * 导入报告空 / 失败拒收；以及成功 / 失败 / 取消三条路径都清掉 cache 里的临时包。
 */
class MarketResourceInstallerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val backgroundId = "tw-background-pack"
    private val backgroundVersion = "1.0.0"
    private val containerName = "$backgroundId-$backgroundVersion.zip"
    private val releaseUrl =
        "https://github.com/Poboking/eratw-vault/releases/download/v1.0.0/tw-background-20260807.zip"

    /** 覆写下载段：把预置 payload 写到 stagingName，字节读数按真实 payload 给出。 */
    private class FakeFetcher(
        private val payload: ByteArray,
    ) : MarketFetcher() {
        var maxBytesSeen = 0L
            private set
        var timeoutSeen = 0L
            private set
        var progressCalls = 0
            private set

        override fun downloadToStaging(
            request: ContainerDownload,
            url: String,
            stagingName: String,
            onProgress: ((Long, Long) -> Unit)?,
        ): DownloadResult = fakeDownload(request, url, stagingName, onProgress)

        override fun downloadToStagingResumable(
            request: ContainerDownload,
            url: String,
            stagingName: String,
            onProgress: ((Long, Long) -> Unit)?,
        ): DownloadResult = fakeDownload(request, url, stagingName, onProgress)

        private fun fakeDownload(
            request: ContainerDownload,
            url: String,
            stagingName: String,
            onProgress: ((Long, Long) -> Unit)?,
        ): DownloadResult {
            maxBytesSeen = request.maxBytes
            timeoutSeen = request.timeoutMs
            request.stagingDir.mkdirs()
            File(request.stagingDir, stagingName).writeBytes(payload)
            progressCalls++
            onProgress?.invoke(payload.size.toLong(), payload.size.toLong())
            return DownloadResult(payload.size.toLong(), 200, url)
        }
    }

    private fun entry(sha: String, bytes: Long): MarketIndexEntry = MarketIndexEntry(
        kind = MarketContract.KIND_RESOURCE,
        id = backgroundId,
        version = backgroundVersion,
        name = "TW背景图资源包（260807）",
        author = "eratw",
        license = "see-pack",
        redistribute = true,
        minAppVersion = "0.2.489",
        summary = null,
        sourceUrl = null,
        gameId = null,
        zipUrl = releaseUrl,
        zipSha256 = sha,
        zipBytes = bytes,
        fileCount = 1,
        unpackedBytes = 4L,
        coverUrl = null,
    )

    private fun zip(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString(separator = "") { b -> (b.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private fun fixture(payload: ByteArray): Triple<MarketResourceInstaller, File, File> {
        val cache = tmp.newFolder()
        val gameRoot = tmp.newFolder()
        return Triple(MarketResourceInstaller(FakeFetcher(payload), cache), cache, gameRoot)
    }

    @Test
    fun `下载成功导入成功时发两段真实进度且清掉临时包`() {
        val payload = zip(mapOf("resources/背景图/a.png" to byteArrayOf(1, 2, 3, 4)))
        val (installer, cache, gameRoot) = fixture(payload)
        val downloadPhases = ArrayList<MarketInstallPhase>()
        val imports = ArrayList<ResourcePackProgress>()
        val result = installer.install(
            entry(sha(payload), payload.size.toLong()),
            gameRoot,
            onDownloadProgress = { phase, _, _ -> downloadPhases += phase },
            onImportProgress = { imports += it },
        )

        assertTrue(result is MarketResourceInstallOutcome.Ok)
        val ok = result as MarketResourceInstallOutcome.Ok
        assertEquals(1, ok.report.installedFiles)
        assertEquals(4L, ok.report.installedBytes)
        assertTrue(File(gameRoot, "resources/背景图/a.png").isFile)
        assertEquals(listOf(MarketInstallPhase.DOWNLOAD), downloadPhases)
        assertEquals(listOf(ResourcePackPhase.SCANNING, ResourcePackPhase.FINISHED), imports.map { it.phase })
        assertEquals(1, imports[1].doneFiles)
        assertEquals(4L, imports[1].doneBytes)
        assertFalse("成功路径也必须先删临时包", File(cache, containerName).exists())
    }

    @Test
    fun `开装前清掉上一次进程被杀留下的半截临时文件`() {
        val payload = zip(mapOf("resources/背景图/a.png" to byteArrayOf(1, 2, 3, 4)))
        val (installer, cache, gameRoot) = fixture(payload)
        // 取数器的临时名形态：.<容器名>.<序号>.tmp；上一次进程没走 finally 就会残留。
        val stale = File(cache, ".$containerName.7.tmp").apply { writeBytes(byteArrayOf(9, 9)) }
        // 旧版本（索引换代前那个 version）的半截同样要清：缓存目录是资源包专用且本次
        // 安装进程级单飞，任何 .tmp 都是死文件，只按当前容器名清会让它永远占着几百 MB。
        val orphan = File(cache, ".$backgroundId-0.9.9.3.tmp").apply { writeBytes(byteArrayOf(8, 8)) }
        assertTrue(stale.isFile && orphan.isFile)

        val result = installer.install(entry(sha(payload), payload.size.toLong()), gameRoot)

        assertTrue(result is MarketResourceInstallOutcome.Ok)
        assertFalse("半截下载不许继续占着缓存", stale.exists())
        assertFalse("旧版本留下的半截同样要清", orphan.exists())
        assertFalse(File(cache, containerName).exists())
    }

    @Test
    fun `下载上限为1GiB且超时按声明体积放宽`() {
        val payload = zip(mapOf("resources/背景图/a.png" to byteArrayOf(1)))
        val fetcher = FakeFetcher(payload)
        val gameRoot = tmp.newFolder()
        val installer = MarketResourceInstaller(fetcher, tmp.newFolder())
        val declared = 900L * 1024 * 1024

        installer.install(entry(sha(payload), declared), gameRoot)

        assertEquals(MarketResourceInstaller.MAX_RESOURCE_BYTES, fetcher.maxBytesSeen)
        assertEquals(60_000L + 900L * 1_000L, fetcher.timeoutSeen)
    }

    @Test
    fun `整包sha不符给出明确拒因且清掉临时包`() {
        val payload = zip(mapOf("resources/背景图/a.png" to byteArrayOf(1, 2, 3)))
        val (installer, cache, gameRoot) = fixture(payload)
        val expected = "0".repeat(64)

        val result = installer.install(entry(expected, payload.size.toLong()), gameRoot)

        assertTrue(result is MarketResourceInstallOutcome.Rejected)
        val rejected = result as MarketResourceInstallOutcome.Rejected
        assertEquals(MarketRejectCodes.SHA_MISMATCH, rejected.code)
        assertEquals(ResourceRejectReason.SHA_MISMATCH, rejected.reason)
        assertTrue("拒因要点出期望与实算", rejected.detail.contains(expected) && rejected.detail.contains("实算"))
        assertFalse(File(cache, containerName).exists())
    }

    @Test
    fun `字节数不符同归sha拒因`() {
        val payload = zip(mapOf("resources/背景图/a.png" to byteArrayOf(1, 2, 3)))
        val (installer, cache, gameRoot) = fixture(payload)

        val result = installer.install(entry(sha(payload), payload.size.toLong() + 1), gameRoot)

        assertTrue(result is MarketResourceInstallOutcome.Rejected)
        val rejected = result as MarketResourceInstallOutcome.Rejected
        assertEquals(ResourceRejectReason.SHA_MISMATCH, rejected.reason)
        assertTrue(rejected.detail.contains("字节数不符"))
        assertFalse(File(cache, containerName).exists())
    }

    @Test
    fun `非zip非7z在导入前拒收且清掉临时包`() {
        val payload = "not an archive".toByteArray()
        val (installer, cache, gameRoot) = fixture(payload)

        val result = installer.install(entry(sha(payload), payload.size.toLong()), gameRoot)

        assertTrue(result is MarketResourceInstallOutcome.Rejected)
        val rejected = result as MarketResourceInstallOutcome.Rejected
        assertEquals(MarketRejectCodes.EXTRACT_FAILED, rejected.code)
        assertEquals(ResourceRejectReason.NOT_ARCHIVE, rejected.reason)
        assertFalse(File(cache, containerName).exists())
    }

    @Test
    fun `导入报告为空时拒收且清掉临时包`() {
        val payload = zip(mapOf("readme.txt" to "no material here".toByteArray()))
        val (installer, cache, gameRoot) = fixture(payload)

        val result = installer.install(entry(sha(payload), payload.size.toLong()), gameRoot)

        assertTrue(result is MarketResourceInstallOutcome.Rejected)
        val rejected = result as MarketResourceInstallOutcome.Rejected
        assertEquals(ResourceRejectReason.IMPORT_EMPTY, rejected.reason)
        assertFalse(File(cache, containerName).exists())
    }

    @Test
    fun `导入报告失败时拒收且清掉临时包`() {
        // PK 头骗过安装器的格式闸，但存储层打不开这份坏 zip，报告带 error。
        val payload = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4, 5, 6)
        val (installer, cache, gameRoot) = fixture(payload)

        val result = installer.install(entry(sha(payload), payload.size.toLong()), gameRoot)

        assertTrue(result is MarketResourceInstallOutcome.Rejected)
        val rejected = result as MarketResourceInstallOutcome.Rejected
        assertEquals(ResourceRejectReason.IMPORT_FAILED, rejected.reason)
        assertTrue(rejected.detail.contains("导入报告失败"))
        assertFalse(File(cache, containerName).exists())
    }

    @Test
    fun `下载中取消也清掉已落盘的临时包`() {
        val payload = zip(mapOf("resources/背景图/a.png" to byteArrayOf(1, 2)))
        val cache = tmp.newFolder()
        val gameRoot = tmp.newFolder()
        val fetcher = FakeFetcher(payload)
        val installer = MarketResourceInstaller(fetcher, cache)

        val result = installer.install(
            entry(sha(payload), payload.size.toLong()),
            gameRoot,
            // 入口闸时 progressCalls = 0（放行）；fake 报进度时先自增再回调 ⇒ 当场取消。
            cancelled = { fetcher.progressCalls > 0 },
        )

        assertTrue(result is MarketResourceInstallOutcome.Cancelled)
        assertFalse(File(cache, containerName).exists())
    }
}
