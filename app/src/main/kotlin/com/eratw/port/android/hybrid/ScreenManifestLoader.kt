package com.eratw.port.android.hybrid

import com.eratw.port.android.UriNames
import com.kotera.port.core.patch.ScreenManifestRef
import com.kotera.port.platform.storage.ModStore
import com.kotera.port.render.api.PackageScreenManifest
import com.kotera.port.render.api.ScreenDeclValidator
import com.kotera.port.render.api.ScreenManifestCodec
import com.kotera.port.render.api.ScreenManifestFormatException
import java.io.File
import java.security.MessageDigest

/**
 * 一个包的屏声明侧车指针（来源 = RT2MANIFEST/9 的 screens 段，解码后由装配面转交）。
 *
 * @param packageId 包唯一标识（与侧车文件名的前缀必须一致）
 * @param ref 文件名 + 64 位小写 sha256 摘要
 */
data class ScreenManifestSource(val packageId: String, val ref: ScreenManifestRef)

/**
 * 装载结果：合法包与拒载包分开列，调用方据此决定注册面与日志面。
 *
 * @param loaded 通过全部闸门的包（包名 → 屏声明）
 * @param rejected 被拒载的包（包名 → 首条原因：带侧车文件名与行号/节点名，可直接定位到磁盘）；
 *   拒载的包不进 loaded
 */
data class ScreenManifestLoadResult(
    val loaded: Map<String, PackageScreenManifest>,
    val rejected: Map<String, String>,
) {

    /** 拒载包数（日志与单测读数用）。 */
    val rejectedCount: Int
        get() = rejected.size
}

/**
 * 屏声明侧车装载器（HYBRID-OPEN-W4A）：把 RT2MANIFEST/9 的 screens 指针读成可注册的屏声明。
 *
 * 闸序（任一步失败 = 该包整包拒载，不上抛，绝不把主装配链带崩）：
 * 1. 文件存在性与可读性；
 * 2. 字节 sha256 与指针逐字对齐（64 位小写十六进制，拒绝大小写漂移与截断）；
 * 3. [ScreenManifestCodec.decode] 解码（RT2SCREENS/1 语法、行格式、行序、根级 takeover 属性）；
 * 4. 侧车内的包名与指针包名一致（防拿 A 包声明冒充 B 包）；
 * 5. [ScreenDeclValidator] 结构复核（屏数、认领数、角色、优先级、instance、maxRows）；
 * 6. 同包重复指针只认第一份（后续一份拒载并记日志）。
 *
 * 拒载原因一律带侧车文件名（缺文件 / sha256 / 语法 / 结构），声明预留 hud 节点的
 * manifest 在第 3 步解码闸即被拒载 —— 作者能一眼看出是哪个文件、哪个节点、为什么。
 *
 * 拒载的包不出现在 [ScreenManifestLoadResult.loaded] 里，于是它的片段声明不会被注册——
 * 运行期表现为该包不接管任何屏，而不是半接管。
 *
 * 纯 JVM：不依赖 Android API、无静态可变全局，便于直接单测。
 */
object ScreenManifestLoader {

    /**
     * 按指针清单装载全部可用屏声明。
     *
     * @param rt2Dir 侧车所在目录（与 manifest 同目录）
     * @param sources 指针清单（缺省空 = 零动作）
     * @param logSink 拒载原因与非拒载型诊断的日志面（取证行，非玩家可见文案）
     * @return 装载结果
     */
    fun load(
        rt2Dir: File,
        sources: List<ScreenManifestSource>,
        logSink: (String) -> Unit = {},
    ): ScreenManifestLoadResult {
        val loaded = LinkedHashMap<String, PackageScreenManifest>()
        val rejected = LinkedHashMap<String, String>()
        for (source in sources) {
            try {
                loaded[source.packageId] = loadOne(rt2Dir, source, loaded, logSink)
            } catch (rejectedSource: ManifestRejected) {
                reject(rejected, source.packageId, rejectedSource.message.orEmpty(), logSink)
            } catch (expectedFault: Exception) {
                // 闸门之外的意外（日志面故障、摘要实现抛错等）同样只连坐本包：
                // 整条装配链不许被一个坏包带崩（类 KDoc 的「不上抛」契约）。命名按 detekt
                // 「预期内异常」约定（TooGenericExceptionCaught 的 allowedExceptionNameRegex）。
                // Error 不放行在这里吞：OOM / StackOverflowError 仍交给崩溃处理面。
                reject(
                    rejected,
                    source.packageId,
                    "装载期意外异常：" + (expectedFault.message ?: expectedFault.javaClass.simpleName),
                    logSink,
                )
            }
        }
        return ScreenManifestLoadResult(loaded, rejected)
    }

    /**
     * 收一个拒载包：拒因入库 + 日志面上报。日志面自身抛错也不许把装配链带崩
     * （它只是取证面，不是判据面），因此这里单独兜一层 `Exception`。
     */
    private fun reject(
        rejected: MutableMap<String, String>,
        packageId: String,
        reason: String,
        logSink: (String) -> Unit,
    ) {
        rejected[packageId] = reason
        try {
            logSink("mod.render pkg=" + packageId + " fail-closed: " + reason)
        } catch (expectedLogFault: Exception) {
            // 日志面故障只丢这一条取证行；拒载结论已经落在 rejected 里。
            // 空 catch 合法：变量名按 detekt「预期内异常」约定（EmptyCatchBlock 的 allowedExceptionNameRegex）。
        }
    }

    /**
     * 指针级与字节级闸：同包重复、缺文件、读失败、sha256 不符。
     *
     * 用 [ManifestRejected] 而不是九个 `return 原因`：每条闸门保持「一句判据一句原因」的直读性，
     * 拒载在 [load] 就地收成日志行，异常永不出本对象。每层只留两条 throw，故按闸的种类分层。
     */
    private fun loadOne(
        rt2Dir: File,
        source: ScreenManifestSource,
        loaded: Map<String, PackageScreenManifest>,
        logSink: (String) -> Unit,
    ): PackageScreenManifest {
        if (loaded.containsKey(source.packageId)) throw ManifestRejected("同包重复屏声明指针")
        val file = File(rt2Dir, source.ref.fileName)
        if (!file.isFile) throw ManifestRejected("缺侧车文件 " + source.ref.fileName)
        val decoded = decodeSidecar(readSidecar(file, source), file.name, source.packageId, logSink)
        // 根级意图逐屏盖章（架构组裁决 2）：上游 declare(packageId, screen) 只读元素，装配行不动。
        // theme 与 takeover 同源同路（都是根级属性），故同一处盖章，避免出现第二条传递链。
        val stamped = decoded.copy(
            screens = decoded.screens.map { it.copy(takeover = decoded.takeover, theme = decoded.theme) },
        )
        return validateSidecar(stamped, source)
    }

    /**
     * 字节闸：超上限、读取失败与摘要不符。
     *
     * 有界读（F-E-05）：侧车是第三方 mod 包成员，读取口额度复用 [ModStore.MAX_MOD_BYTES]
     * （64 MiB，导入包压缩后读取闸，ModStore.kt:268）；先 [File.length] 预检再流式有界读，
     * 超限 fail-closed 拒载，不把整份侧车吸进堆（sha256 闸在读之后，不能让读入阶段先 OOM）。
     */
    private fun readSidecar(file: File, source: ScreenManifestSource): ByteArray {
        if (file.length() > MAX_SCREEN_SIDECAR_BYTES) {
            throw ManifestRejected(
                "侧车过大：${file.length()} 字节，超过读取上限 $MAX_SCREEN_SIDECAR_BYTES 字节",
            )
        }
        val bytes = runCatching {
            file.inputStream().use { input -> UriNames.readBoundedBytes(input, MAX_SCREEN_SIDECAR_BYTES) }
        }.getOrElse { failure ->
            throw ManifestRejected("侧车读取失败：" + failure.message, failure)
        } ?: throw ManifestRejected("侧车超过读取上限 $MAX_SCREEN_SIDECAR_BYTES 字节")
        val actual = sha256(bytes)
        if (actual != source.ref.sha256) {
            throw ManifestRejected("sha256 不符（期望 " + source.ref.sha256 + "，实际 " + actual + "）")
        }
        return bytes
    }

    /**
     * 语法闸：整包交给 [ScreenManifestCodec] 解码（根级 takeover 已由编解码器认），
     * 解码失败转成「文件名 + 行号 + 原因」的拒载原因，原始异常留作 cause；
     * 非拒载型诊断（如未知 takeover 值）进日志面。
     */
    private fun decodeSidecar(
        bytes: ByteArray,
        fileName: String,
        packageId: String,
        logSink: (String) -> Unit,
    ): PackageScreenManifest = try {
        ScreenManifestCodec.decode(bytes.toString(Charsets.UTF_8)) { diagnostic ->
            logSink("mod.render pkg=" + packageId + " warn: " + diagnostic)
        }
    } catch (e: ScreenManifestFormatException) {
        throw ManifestRejected(fileName + " 第 " + e.lineNumber + " 行格式错误：" + e.detail, e)
    } catch (e: IllegalArgumentException) {
        throw ManifestRejected(fileName + " 屏声明语法错误：" + e.message, e)
    }

    /** 语义闸：包名一致性与结构复核；诊断同样点名侧车文件名。 */
    private fun validateSidecar(manifest: PackageScreenManifest, source: ScreenManifestSource): PackageScreenManifest {
        if (manifest.packageId != source.packageId) {
            throw ManifestRejected(
                source.ref.fileName + " 侧车包名不符（期望 " + source.packageId + "，实际 " + manifest.packageId + "）",
            )
        }
        val violations = ScreenDeclValidator.validate(manifest)
        if (violations.isNotEmpty()) {
            throw ManifestRejected(source.ref.fileName + " 结构非法：" + violations.first())
        }
        return manifest
    }

    /** 单包拒载（fail-closed）的本地信号：只在 [load] 与各闸门之间流转，永不出本对象。 */
    private class ManifestRejected(message: String, cause: Throwable? = null) : Exception(message, cause)

    /** 64 位小写十六进制 sha256（与 ScreenManifestRef 的校验口径一致）。 */
    internal fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val builder = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val value = byte.toInt() and BYTE_MASK
            builder.append(HEX[value ushr HIGH_NIBBLE_SHIFT]).append(HEX[value and LOW_NIBBLE_MASK])
        }
        return builder.toString()
    }

    private const val HEX = "0123456789abcdef"
    private const val BYTE_MASK: Int = 0xFF
    private const val HIGH_NIBBLE_SHIFT: Int = 4
    private const val LOW_NIBBLE_MASK: Int = 0x0F

    /** 屏声明侧车读取上限：复用 mod 包读取口额度 [ModStore.MAX_MOD_BYTES]（见 [readSidecar]）。 */
    private const val MAX_SCREEN_SIDECAR_BYTES: Long = ModStore.MAX_MOD_BYTES
}
