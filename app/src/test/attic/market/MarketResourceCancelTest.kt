package com.eratw.port.android.market

import com.eratw.port.platform.storage.ResourcePackPhase
import com.eratw.port.platform.storage.ResourcePackProgress
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 资源包安装取消键的定向单测：探针收口、标志复位、VM 状态收口，以及宿主/行卡的接线形状。
 *
 * 纯 JVM：安装器与状态机都不碰 Android API；宿主侧照本仓既有 DispatchTest 的源码面口径
 * 钉形状（SettingsActivity 挂运行时，测试实例化不了）。
 */
class MarketResourceCancelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val copy = MarketCopy.ZH
    private val containerName = "tw-background-pack-1.0.0.zip"
    // 真值与注册表 external-packs.json 同源：玩家实际下载走 CF 镜像，Github Release 是反代源。
    private val releaseUrl =
        "https://eratw-android.asia/vault/tw-background-20260807.zip"

    /** 覆写下载段；可在报进度前模拟玩家点击取消（进度回调里探针已为真）。 */
    private class FakeFetcher(
        private val payload: ByteArray,
        private val onClickProgress: (() -> Unit)? = null,
    ) : MarketFetcher() {
        var calls = 0
            private set

        override fun downloadToStaging(
            request: ContainerDownload,
            url: String,
            stagingName: String,
            onProgress: ((Long, Long) -> Unit)?,
        ): DownloadResult {
            calls++
            request.stagingDir.mkdirs()
            File(request.stagingDir, stagingName).writeBytes(payload)
            onClickProgress?.invoke()
            onProgress?.invoke(payload.size.toLong(), payload.size.toLong())
            return DownloadResult(payload.size.toLong(), 200, url)
        }
    }

    private fun entry(sha: String, bytes: Long): MarketIndexEntry = MarketIndexEntry(
        kind = MarketContract.KIND_RESOURCE,
        id = "tw-background-pack",
        version = "1.0.0",
        name = "TW背景图资源包",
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

    @Test
    fun `点取消后探针为真安装立即Cancelled收口且不导入不落盘`() {
        val payload = zip(mapOf("resources/背景图/a.png" to byteArrayOf(1, 2, 3, 4)))
        val cache = tmp.newFolder()
        val gameRoot = tmp.newFolder()
        val flag = AtomicBoolean(false)
        val fetcher = FakeFetcher(payload) { flag.set(true) }
        val installer = MarketResourceInstaller(fetcher, cache)
        val importPhases = ArrayList<ResourcePackPhase>()

        val result = installer.install(
            entry(sha(payload), payload.size.toLong()),
            gameRoot,
            onImportProgress = { importPhases += it.phase },
            cancelled = { flag.get() },
        )

        assertTrue("下载进度回调里探针已真 ⇒ InstallCancelled 当场收口", result is MarketResourceInstallOutcome.Cancelled)
        assertTrue("取消后不得进入导入段", importPhases.isEmpty())
        assertFalse(File(gameRoot, "resources/背景图/a.png").exists())
        assertFalse("取消也要删半截临时包", File(cache, containerName).exists())
    }

    @Test
    fun `取消标志复位后同一安装器能正常装成`() {
        val payload = zip(mapOf("resources/背景图/a.png" to byteArrayOf(1, 2, 3, 4)))
        val cache = tmp.newFolder()
        val gameRoot = tmp.newFolder()
        val flag = AtomicBoolean(true)
        val fetcher = FakeFetcher(payload)
        val installer = MarketResourceInstaller(fetcher, cache)
        val entry = entry(sha(payload), payload.size.toLong())

        assertTrue(installer.install(entry, gameRoot, cancelled = { flag.get() }) is MarketResourceInstallOutcome.Cancelled)
        assertEquals("入口闸就拦下，一个字节没下", 0, fetcher.calls)
        flag.set(false)
        val again = installer.install(entry, gameRoot, cancelled = { flag.get() })
        assertTrue("复位后不能被上一次取消误伤", again is MarketResourceInstallOutcome.Ok)
        assertEquals(1, fetcher.calls)
        assertTrue(File(gameRoot, "resources/背景图/a.png").isFile)
    }

    @Test
    fun `VM取消收口——互斥闸归还进度清空状态行出取消句`() {
        val entry = entry("a".repeat(64), 1024L)
        val key = MarketViewModel.indexRowKey(entry)
        val snapshot = MarketOptimistic.snapshotOf(
            index = MarketIndexState.Ok(
                MarketIndex(
                    schema = MarketContract.SCHEMA_VERSION,
                    generatedAt = null,
                    packs = listOf(entry),
                    dropped = 0,
                    coverIgnored = 0,
                    fetchedAtMs = 1_000L,
                ),
            ),
            updates = emptyMap(),
            installed = emptyList(),
            installedBytes = 0L,
            endpoint = MarketContract.DEFAULT_INDEX_URL,
        )
        fun reduce(
            state: MarketViewModel.MarketUiState,
            event: MarketViewModel.MarketUiEvent,
        ) = MarketViewModel.reduce(state, event, copy)

        var state = reduce(MarketViewModel.initial("1.0.0"), MarketViewModel.MarketUiEvent.LocalLoaded(snapshot))
        state = reduce(
            state,
            MarketViewModel.MarketUiEvent.InstallStarted(
                key,
                MarketPhrases.installBusyPhrase(copy, false, entry.name),
            ),
        )
        state = reduce(
            state,
            MarketViewModel.MarketUiEvent.ResourceImportProgress(
                ResourcePackProgress(phase = ResourcePackPhase.SCANNING),
            ),
        )
        assertEquals(key, state.installingKey)
        assertEquals(MarketViewModel.InstallPhase.IMPORT, state.phase)
        val cancelNote = copy.fill(copy.resourceImportFailedFormat, entry.name, copy.uninstallConfirmCancel)
        state = reduce(state, MarketViewModel.MarketUiEvent.InstallFinished(key, cancelNote, null))

        assertNull("取消后互斥闸必须归还", state.installingKey)
        assertNull(state.progress)
        assertNull(state.resourceImportProgress)
        assertEquals(MarketViewModel.InstallPhase.DOWNLOAD, state.phase)
        assertTrue(state.noteWarn)
        assertEquals(cancelNote, state.note)
        assertEquals(0, state.snapshot?.installed?.size)
    }

    @Test
    fun `宿主与行卡按判据接线取消探针且标志在收口路径复位`() {
        val host = File("src/main/kotlin/com/eratw/port/android/SettingsActivity.kt")
            .readText(Charsets.UTF_8).replace("\r\n", "\n")
        assertTrue("取消标志必须是并发安全的单飞标志，且挂进程级单例（跨 Activity 重建仍生效）",
            host.contains("private val marketResourceCancel: AtomicBoolean get() = MarketResourceInstallSession.cancel"))
        val session = File("src/main/kotlin/com/eratw/port/android/market/MarketResourceInstallSession.kt")
            .readText(Charsets.UTF_8).replace("\r\n", "\n")
        assertTrue("令牌必须是进程级 object", session.contains("object MarketResourceInstallSession"))
        assertTrue("令牌必须是 AtomicBoolean", session.contains("val cancel = AtomicBoolean(false)"))
        // 单例令牌跨重建共用：新 UI 置位后，探针读同一实例立即为真。
        MarketResourceInstallSession.cancel.set(false)
        MarketResourceInstallSession.cancel.set(true)
        assertTrue("进程级令牌置位后探针必读真", MarketResourceInstallSession.cancel.get())
        MarketResourceInstallSession.cancel.set(false)
        assertTrue("actions 必须把点击接到置位", host.contains("onCancelInstall = { marketResourceCancel.set(true) }"))
        val start = host.indexOf("    private fun marketInstallResource(")
        val end = host.indexOf("    /** 更新链的折叠结果")
        assertTrue("找不到 marketInstallResource 源码面", start >= 0 && end > start)
        val body = host.substring(start, end)
        assertTrue("启动前清零", body.indexOf("marketResourceCancel.set(false)") < body.indexOf("MarketUiEvent.InstallStarted"))
        assertTrue("探针必须接到安装器", body.contains("cancelled = { marketResourceCancel.get() }"))
        assertTrue("收口路径含异常都复位", body.contains("} finally {") && body.contains("marketResourceCancel.set(false)"))

        val ui = File("src/main/kotlin/com/eratw/port/android/market/MarketUi.kt")
            .readText(Charsets.UTF_8).replace("\r\n", "\n")
        assertTrue("行卡必须接取消动作", ui.contains("onClick = actions.onCancelInstall"))
        assertTrue("取消键只对资源包显示", ui.contains("if (MarketResourceInstallUi.isResource(row.entry))"))
        assertTrue("取消键只在 installingKey 命中那一行出现", ui.contains("if (state.installingKey == key)"))
    }
}
