package com.eratw.port.platform.async.assets

import com.kotera.port.core.async.resource.AssetKey
import com.kotera.port.core.async.resource.AssetStaging
import com.eratw.port.platform.io.AtomicFile
import java.io.File

/**
 * 暂存产物序列化器：把解码产物 [Any] 编码成字节落暂存区。
 *
 * 默认实现只支持纯 JVM 可测的 [ByteArray] / [String]；Bitmap 等 Android 产物由宿主注入
 * 专用序列化器（例如 PNG compress），避免本文件 `import android.*`（平台 android-API 面有白名单哨兵）。
 */
fun interface AssetStagingSerializer {
    fun toBytes(value: Any): ByteArray
}

/** 默认序列化：ByteArray 原样、String 走 UTF-8；其余类型显式失败（不静默写空）。 */
object DefaultAssetStagingSerializer : AssetStagingSerializer {
    override fun toBytes(value: Any): ByteArray = when (value) {
        is ByteArray -> value
        is String -> value.toByteArray(Charsets.UTF_8)
        else -> throw IllegalArgumentException("不支持暂存序列化的产物类型：${value.javaClass.name}")
    }
}

/**
 * 基于文件系统的 [AssetStaging] 实现（ASYNC-C2 四端口之一：Staging）。
 *
 * ## 目录与提交流程
 * - 暂存根 [stagingRoot]（生产 = `context.cacheDir/asset-staging`）：`write` 用
 *   [AtomicFile.write] 原子写 `<keyHash>` 暂存文件，返回稳定 token（同一 key 重复写覆盖旧暂存）；
 * - 正式根 [storeRoot]（生产 = `context.cacheDir/asset-store`）：`commit` 把暂存字节经
 *   [AtomicFile.write] 原子写到 `<keyHash>.asset`（内部 tmp→rename，复用其「目标为已存在目录」
 *   守卫），成功后删暂存并清掉覆盖写留下的 `<hash>.asset.bak`；
 * - `discard` 只删暂存文件（含其 `.tmp`/`.bak` 残留），**绝不碰正式根**。
 *
 * ## 天然回滚
 * commit 失败（目标是目录 / 磁盘 / rename 失败）时 [AtomicFile.write] 在动正式文件前抛错，
 * 本类捕获后返回 false，既有正式指针原样保留；AssetTable 随后只调 `discard` 丢暂存。
 *
 * ## 路径安全
 * token 由 [stableToken] 对 `key.keyId` 做 SHA-256 取前 32 hex、再接 `-<尝试序号>`（见 [write]：
 * 同 key 的多笔装载**不共享**暂存文件），mount/path 里的 `/`、`..`、`:` 不会变成目录穿越；
 * commit/discard 再对 token 做白名单 + canonical 前缀校验。
 *
 * 纯 `java.io`（不碰 android.*），可在 JVM 单测用 TemporaryFolder 钉死。
 */
class AssetFileStaging(
    private val stagingRoot: File,
    private val storeRoot: File,
    private val serializer: AssetStagingSerializer = DefaultAssetStagingSerializer,
    private val diagnosticSink: ((String) -> Unit)? = null,
) : AssetStaging {

    /** 尝试序号：同 key 的每一笔装载各拿一个（见 [write]）。 */
    private val attemptSeq = java.util.concurrent.atomic.AtomicLong(0L)

    init {
        if (!stagingRoot.isDirectory && !stagingRoot.mkdirs()) {
            throw IllegalStateException("无法创建暂存目录：$stagingRoot")
        }
        if (!storeRoot.isDirectory && !storeRoot.mkdirs()) {
            throw IllegalStateException("无法创建正式资产目录：$storeRoot")
        }
    }

    override fun write(key: AssetKey, value: Any): String {
        // 暂存产物按「装载尝试」寻址，而不是按 key：token = sha(key) + "-" + 尝试序号。
        //
        // 为什么不能只按 key（旧实现 `stableToken(key)` 一个文件）：AssetTable 在代际切换
        // 时会 `cancel(key)` 并让新代际重新 load 同一个 key，两笔尝试于是共享同一个暂存文件。
        // 旧协程的迟到 `discard`（catch 分支）会把新尝试刚写好的暂存删掉 ⇒ 新尝试 commit
        // 读到 `!isFile` 直接失败，那张图在本代际内**永远**装不上（要等下一次代际切换）。
        // 让每笔尝试拿自己的文件，`discard`/`commit` 就再也碰不到别人的产物。
        val token = stableToken(key) + ATTEMPT_SEPARATOR + attemptSeq.incrementAndGet()
        // AtomicFile 内部先写 *.tmp 再 rename 成暂存文件；失败抛 IOException，正式区未动。
        AtomicFile.write(stagingFile(token), serializer.toBytes(value))
        return token
    }

    override fun commit(key: AssetKey, stagingToken: String): Boolean {
        val staging = resolveStaging(stagingToken) ?: return false
        if (!staging.isFile) return false
        val target = storeFile(key)
        return try {
            // 复用 AtomicFile：目标为已存在目录时在守卫处抛 IOException（正式指针原样）；
            // 成功则 tmp→rename 原子替换。
            AtomicFile.write(target, staging.readBytes())
            staging.delete()
            // 清理 AtomicFile 覆盖写时在**正式根**留下的旧档备份
            // `<storeRoot>/<hash>.asset.bak`（AtomicFile.kt:63,78-85：旧目标复制成 .bak 后
            // rename 新档，成功路径不删 .bak）。旧实现误删 stagingRoot/<token>.bak——目录与
            // 名字都不对，恒 no-op，.bak 随每次覆盖在正式根堆积（F-L-05）。
            File(storeRoot, target.name + AtomicFile.BAK_SUFFIX).delete()
            true
        } catch (t: Throwable) {
            diagnose("commit 失败（正式指针未动）：${key.keyId} ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    override fun discard(key: AssetKey, stagingToken: String) {
        val staging = resolveStaging(stagingToken) ?: return
        runCatching {
            if (staging.isFile) staging.delete()
            File(stagingRoot, stagingToken + AtomicFile.TMP_SUFFIX).delete()
            File(stagingRoot, stagingToken + AtomicFile.BAK_SUFFIX).delete()
        }
    }

    private fun stagingFile(token: String): File = File(stagingRoot, token)

    private fun storeFile(key: AssetKey): File = File(storeRoot, stableToken(key) + STORE_SUFFIX)

    /** token 白名单 + canonical 前缀校验，防穿越；非法 / 不存在返回 null。 */
    private fun resolveStaging(token: String): File? {
        if (!AssetStagingTokens.isValidToken(token)) return null
        val rootCanonical = stagingRoot.canonicalPath
        val file = File(stagingRoot, token)
        if (!AssetStagingTokens.isWithinRoot(rootCanonical, file)) return null
        return file
    }

    private fun diagnose(message: String) {
        runCatching { diagnosticSink?.invoke(message) }
    }

    companion object {
        /** 正式文件后缀（内部指针，mount 收到的是解码对象而非路径，后缀仅便于排查）。 */
        const val STORE_SUFFIX: String = AssetStagingTokens.STORE_SUFFIX

        /** 暂存 token 里「key 前缀」与「尝试序号」之间的分隔符（`[A-Za-z0-9._-]` 内合法）。 */
        const val ATTEMPT_SEPARATOR: String = "-"

        /** keyId → 稳定文件名（SHA-256 前 32 hex）；委托纯函数面 [AssetStagingTokens.stableToken]。 */
        fun stableToken(key: AssetKey): String = AssetStagingTokens.stableToken(key)
    }
}
