package com.eratw.port.android.market

import com.eratw.port.platform.storage.ResourcePackPhase
import com.eratw.port.platform.storage.ResourcePackProgress
import com.eratw.port.platform.storage.ResourcePackReport
import com.eratw.port.platform.storage.ResourcePackStore
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * 拒因细分：只供 UI 在三语模板之间选句，机器码仍走 [MarketRejectCodes] 的 18 码封闭集，
 * 不往封闭集里塞新码（免得穷尽映射与三语形状闸一起改）。
 */
enum class ResourceRejectReason { SHA_MISMATCH, NOT_ARCHIVE, IMPORT_EMPTY, IMPORT_FAILED, OTHER }

/**
 * 官方资源包（`resource-pack`）的**专用安装链**（CONTRACT-ASSETVAULT §2 要求 3）。
 *
 * 与 [MarketInstaller] 的三段容器链刻意分开：那条的下载上限取声明与 128 MiB 解压闸的较小值，
 * 且整包 `readBytes()` 进堆；官方素材包是 220 MB / 855 MiB 量级，既过不了闸也会 OOM。
 * 本链只做四件事，缺一不可：
 *
 * 1. [MarketFetcher.downloadToStaging] 流式落 cache，上限 1 GiB，超时按大包公式放宽；
 * 2. 整包 sha256 **流式对账**（不整包进堆），字节数与摘要任一不符都给出封闭拒因；
 * 3. 现成 [ResourcePackStore.install] 直接导入游戏根（不拆包、不改存储层）；
 * 4. 临时容器在成功 / 失败 / 取消各路径的 `finally` 里删掉。
 *
 * 进度分两段且都不编造：下载段透传取数器的真实字节读数并标 [MarketInstallPhase.DOWNLOAD]；
 * 导入段只在真实节点发 [ResourcePackProgress]——开始时扫描态（无读数），成功收口时把
 * [ResourcePackReport] 的实落文件数与字节数发成 FINISHED。资源包不进市场库、不记账，
 * 也不走口上包桥，宿主只需把结果折成文案上屏。
 *
 * 纯 JVM 依赖，定向单测可跑；调用线程阻塞，宿主在后台线程调用。
 */
sealed interface MarketResourceInstallOutcome {
    /** 下载、核对、导入全过；[report] 是存储层的真实读数（已落盘文件数可能小于条目数）。 */
    data class Ok(val entry: MarketIndexEntry, val report: ResourcePackReport) : MarketResourceInstallOutcome

    /**
     * 契约性拒绝：[code] 取自 [MarketRejectCodes] 封闭集，[detail] 只进日志与取证，不上屏；
     * [reason] 只供 UI 选三语模板（同码 EXTRACT_FAILED 的非归档 / 空报告 / 导入失败三分）。
     */
    data class Rejected(
        val code: String,
        val detail: String,
        val reason: ResourceRejectReason = ResourceRejectReason.OTHER,
    ) : MarketResourceInstallOutcome

    /** 非预期的 IO / 运行时失败（不静默，宿主按失败态出声）。 */
    data class Failed(val problem: String) : MarketResourceInstallOutcome

    /** 调用方在下载或导入途中撤回：一个字节的临时容器也不留。 */
    data object Cancelled : MarketResourceInstallOutcome
}

/** 取消信号：从进度回调里抛出去，让取数器的 finally 先删自己的半截临时文件。 */
private class InstallCancelled : IOException("资源包安装已取消")

/**
 * 资源包安装器本体。测试缝：[storeFactory] 注入导入侧（生产 = [ResourcePackStore]），
 * [fetcher] 覆写下载侧，[cacheDir] 指向测试临时目录——三条缝都不碰 Android API。
 */
open class MarketResourceInstaller(
    private val fetcher: MarketFetcher,
    private val cacheDir: File,
    private val storeFactory: (gameRoot: File) -> ResourcePackStore = { ResourcePackStore(it) },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
) {

    /**
     * 安装一个索引条目。前置闸在动盘前全部走完；任何收口路径都经 [container] 的 finally 清理。
     *
     * 下载段带断点续传与重试：每次尝试走 [MarketFetcher.downloadToStagingResumable]，网络中断
     * 后保留 `.part` 前缀下次按 Range 接着下（[maxAttempts] 次封顶，退避由 [sleep] 注入）；
     * 重试用尽统一折成 `DOWNLOAD_FAILED` 拒绝（不再误报成导入/解压失败）。取消时断点一并删除。
     *
     * @param gameRoot 游戏根（[ResourcePackStore] 的投放目标），由宿主给出，本类不猜路径。
     * @param onDownloadProgress 下载段的真实字节读数，阶段恒为 [MarketInstallPhase.DOWNLOAD]。
     * @param onImportProgress 导入段的 [ResourcePackProgress]（扫描态 / 收口态两条真实读数）。
     * @param cancelled 取消探针：在下载进度、下载收口、导入收口三处检查。
     */
    open fun install(
        entry: MarketIndexEntry,
        gameRoot: File,
        onDownloadProgress: (phase: MarketInstallPhase, doneBytes: Long, totalBytes: Long) -> Unit =
            { _, _, _ -> },
        onImportProgress: (ResourcePackProgress) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): MarketResourceInstallOutcome {
        guardProblem(entry, cancelled)?.let { return it }
        val container = File(cacheDir, MarketContract.packContainerName(entry.id, entry.version))
        val part = File(cacheDir, MarketFetcher.resumablePartName(container.name))
        // 上一次进程被杀留下的半截下载（`.<容器名>.<n>.tmp`）与别的包遗留的 `.part`
        // 不会被复用，但会一直占着 220 MB / 855 MiB 量级的缓存；开工前先扫掉。本包的
        // `.part` 保留：上次网络中断的合法前缀要接着下。
        purgeStaleStaging(keepName = part.name)
        if (part.isFile && part.length() > entry.zipBytes) part.delete()
        return try {
            when (val verified = downloadAndVerify(entry, container, onDownloadProgress, cancelled)) {
                is Verify.Stop -> verified.outcome
                is Verify.Done -> importContainer(entry, container, gameRoot, onImportProgress, cancelled)
            }
        } catch (e: InstallCancelled) {
            runCatching { part.delete() }
            MarketResourceInstallOutcome.Cancelled
        } catch (e: MarketFetcher.RejectException) {
            MarketResourceInstallOutcome.Rejected(e.code, e.message ?: e.code)
        } catch (e: IOException) {
            MarketResourceInstallOutcome.Failed("资源包没能装好：${e.message}")
        } catch (e: RuntimeException) {
            MarketResourceInstallOutcome.Failed("资源包导入发生未预期异常：${e::class.simpleName}: ${e.message}")
        } finally {
            runCatching { container.delete() }
        }
    }

    /**
     * 清掉缓存目录里上一次没走完的下载残留。
     *
     * 只认取数器的临时名形态 `.<容器名>.<数字>.tmp` 与断点名 `.<容器名>.part`；**不限定
     * 当前容器名**（进程被杀留下的残壳可能属于旧版本，索引换代后同 id 换了 version），
     * 只留当前条目的 [keepName]。缓存目录是资源包安装专用（宿主传 `<cache>/market-resource`），
     * 加上进程级单飞闸保证同一时刻只有这一条安装链在读它，所以其余都是死文件。
     */
    private fun purgeStaleStaging(keepName: String) {
        for (file in cacheDir.listFiles() ?: return) {
            if (!file.isFile || !file.name.startsWith(".")) continue
            val stale = (file.name.endsWith(".tmp") || file.name.endsWith(".part")) && file.name != keepName
            if (stale) runCatching { file.delete() }
        }
    }

    /** 零 IO 的入口闸：kind / URL 白名单 / 1 GiB 上限 / 取消，任一命中都不下载。 */
    private fun guardProblem(entry: MarketIndexEntry, cancelled: () -> Boolean): MarketResourceInstallOutcome? {
        val urlProblem = fetcher.urlProblem(entry.zipUrl)
        return when {
            entry.kind != MarketContract.KIND_RESOURCE -> MarketResourceInstallOutcome.Rejected(
                MarketRejectCodes.KIND_INVALID,
                "资源包安装器只接 ${MarketContract.KIND_RESOURCE}，收到的是 ${entry.kind}",
            )
            urlProblem != null -> MarketResourceInstallOutcome.Rejected(MarketRejectCodes.ENDPOINT_FORBIDDEN, urlProblem)
            entry.zipBytes <= 0L || entry.zipBytes > MAX_RESOURCE_BYTES -> MarketResourceInstallOutcome.Rejected(
                MarketRejectCodes.ZIP_TOO_BIG,
                "资源包声明 ${entry.zipBytes}B，允许范围 1..$MAX_RESOURCE_BYTES（1 GiB）",
            )
            cancelled() -> MarketResourceInstallOutcome.Cancelled
            else -> null
        }
    }

    /** 下载 + 整包对账的中间态：Stop = 已收口，Done = 可以继续导入。 */
    private sealed interface Verify {
        data class Done(val downloaded: MarketFetcher.DownloadResult) : Verify
        data class Stop(val outcome: MarketResourceInstallOutcome) : Verify
    }

    /**
     * 下载（断点续传 + 瞬时失败重试）→ 整包对账。
     *
     * 重试判据：[MarketFetcher.RejectException.retryable] 为 true（建连/读头 IO、5xx/429/408、
     * 断点响应失效、对端提前关流）或响应体读取途中的原始 IOException。断点文件由取数器保留，
     * 下一次尝试按 Range 从已有字节继续。重试用尽折成 `DOWNLOAD_FAILED` 拒绝——这是下载面
     * 的网络失败，不是导入/解压失败。策略性拒绝（4xx、体积闸、摘要不符）不重试。
     */
    private fun downloadAndVerify(
        entry: MarketIndexEntry,
        container: File,
        onDownloadProgress: (MarketInstallPhase, Long, Long) -> Unit,
        cancelled: () -> Boolean,
    ): Verify {
        var attempt = 0
        while (true) {
            try {
                val downloaded = fetcher.downloadToStagingResumable(
                    MarketFetcher.ContainerDownload(
                        stagingDir = cacheDir,
                        maxBytes = MAX_RESOURCE_BYTES,
                        timeoutMs = MarketContract.downloadTimeoutMs(entry.zipBytes),
                    ),
                    entry.zipUrl,
                    container.name,
                ) { done, total ->
                    if (cancelled()) throw InstallCancelled()
                    onDownloadProgress(MarketInstallPhase.DOWNLOAD, done, total)
                }
                if (cancelled()) return Verify.Stop(MarketResourceInstallOutcome.Cancelled)
                return verifyContainer(entry, container, downloaded)
            } catch (e: InstallCancelled) {
                throw e
            } catch (e: MarketFetcher.RejectException) {
                if (!e.retryable || attempt + 1 >= maxAttempts) {
                    return Verify.Stop(MarketResourceInstallOutcome.Rejected(e.code, e.message ?: e.code))
                }
                attempt++
                sleep(RETRY_BASE_DELAY_MS * attempt)
            } catch (e: IOException) {
                if (attempt + 1 >= maxAttempts) {
                    return Verify.Stop(
                        MarketResourceInstallOutcome.Rejected(
                            MarketRejectCodes.DOWNLOAD_FAILED,
                            "资源包下载重试 $maxAttempts 次仍失败：${e.message}",
                        ),
                    )
                }
                attempt++
                sleep(RETRY_BASE_DELAY_MS * attempt)
            }
        }
    }

    /** 整包对账：字节数、整包 sha256、压缩包魔数（任一不符给封闭拒因，不重试）。 */
    private fun verifyContainer(
        entry: MarketIndexEntry,
        container: File,
        downloaded: MarketFetcher.DownloadResult,
    ): Verify {
        val facts = digest(container)
        val problem = when {
            downloaded.bytes != entry.zipBytes || facts.bytes != entry.zipBytes -> Verify.Stop(
                MarketResourceInstallOutcome.Rejected(
                    MarketRejectCodes.SHA_MISMATCH,
                    "资源包字节数不符：下载回报 ${downloaded.bytes}B、盘上 ${facts.bytes}B、索引声明 ${entry.zipBytes}B",
                    reason = ResourceRejectReason.SHA_MISMATCH,
                ),
            )
            facts.sha256 != entry.zipSha256 -> Verify.Stop(
                MarketResourceInstallOutcome.Rejected(
                    MarketRejectCodes.SHA_MISMATCH,
                    "资源包整包摘要不符：期望 ${entry.zipSha256}，实算 ${facts.sha256}",
                    reason = ResourceRejectReason.SHA_MISMATCH,
                ),
            )
            !isArchive(container) -> Verify.Stop(
                MarketResourceInstallOutcome.Rejected(
                    MarketRejectCodes.EXTRACT_FAILED,
                    "资源包只收 zip / 7z，落盘文件不是这两种格式",
                    reason = ResourceRejectReason.NOT_ARCHIVE,
                ),
            )
            else -> null
        }
        return problem ?: Verify.Done(downloaded)
    }

    /** 导入段：扫描态如实开场，收口态的读数取自存储层报告（不估算、不编造）。 */
    private fun importContainer(
        entry: MarketIndexEntry,
        container: File,
        gameRoot: File,
        onImportProgress: (ResourcePackProgress) -> Unit,
        cancelled: () -> Boolean,
    ): MarketResourceInstallOutcome {
        onImportProgress(ResourcePackProgress(phase = ResourcePackPhase.SCANNING))
        if (cancelled()) return MarketResourceInstallOutcome.Cancelled
        val report = storeFactory(gameRoot).install(container)
        return when {
            report.error != null -> MarketResourceInstallOutcome.Rejected(
                MarketRejectCodes.EXTRACT_FAILED,
                "资源包导入报告失败：${report.error}",
                reason = ResourceRejectReason.IMPORT_FAILED,
            )
            report.installedFiles == 0 -> MarketResourceInstallOutcome.Rejected(
                MarketRejectCodes.EXTRACT_FAILED,
                "资源包导入报告为空：0 个文件落盘，且没有可识别的素材条目",
                reason = ResourceRejectReason.IMPORT_EMPTY,
            )
            else -> {
                onImportProgress(
                    ResourcePackProgress(
                        phase = ResourcePackPhase.FINISHED,
                        doneFiles = report.installedFiles,
                        totalFiles = report.installedFiles,
                        doneBytes = report.installedBytes,
                        totalBytes = report.installedBytes,
                    ),
                )
                MarketResourceInstallOutcome.Ok(entry, report)
            }
        }
    }

    /** 落盘文件的字节数与 sha256，单次流式扫描同时拿到两样，不整包进堆。 */
    private class Facts(val bytes: Long, val sha256: String)

    private fun digest(file: File): Facts {
        val md = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        val buf = ByteArray(COPY_BUFFER)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                bytes += n
                md.update(buf, 0, n)
            }
        }
        return Facts(bytes, md.digest().joinToString(separator = "") { b ->
            (b.toInt() and BYTE_MASK).toString(HEX_RADIX).padStart(2, '0')
        })
    }

    /** 只看魔数：zip 的 PK 头与 7z 的 37 7A BC AF 27 1C 头，不依赖扩展名。 */
    private fun isArchive(file: File): Boolean {
        val head = ByteArray(SEVEN_Z_MAGIC.size)
        var read = 0
        FileInputStream(file).use { input ->
            while (read < head.size) {
                val n = input.read(head, read, head.size - read)
                if (n < 0) break
                read += n
            }
        }
        val zip = read >= ZIP_MAGIC.size && head[0] == ZIP_MAGIC[0] && head[1] == ZIP_MAGIC[1]
        val sevenZip = read == SEVEN_Z_MAGIC.size && head.contentEquals(SEVEN_Z_MAGIC)
        return zip || sevenZip
    }

    companion object {
        /** 单个资源包下载上限：1 GiB（两包 220 MB / 855 MiB 都在内）。 */
        const val MAX_RESOURCE_BYTES: Long = 1024L * 1024L * 1024L

        /** 一次安装内的总尝试次数（首次 + 续传重试）。 */
        const val DEFAULT_MAX_ATTEMPTS: Int = 5

        /** 重试退避基数：第 n 次重试前等待 n × 该值（1s / 2s / 3s / 4s）。 */
        const val RETRY_BASE_DELAY_MS: Long = 1_000L

        private const val COPY_BUFFER = 64 * 1024
        private const val BYTE_MASK = 0xFF
        private const val HEX_RADIX = 16
        private val ZIP_MAGIC = byteArrayOf('P'.code.toByte(), 'K'.code.toByte())
        private val SEVEN_Z_MAGIC = byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)
    }
}
