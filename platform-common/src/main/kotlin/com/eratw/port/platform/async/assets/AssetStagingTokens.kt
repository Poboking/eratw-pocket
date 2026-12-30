package com.eratw.port.platform.async.assets

import com.kotera.port.core.async.resource.AssetKey
import java.io.File
import java.security.MessageDigest

/**
 * 暂存 token 的纯函数面（ASYNC-C3 Staging 拆层）。
 *
 * 从 [AssetFileStaging] 抽出，**不碰 android.\***，可在纯 JVM 单测直接断言：
 * - [stableToken]：`key.keyId` → SHA-256 前 32 hex（确定性、定长、hex 字符集）；
 * - [isValidToken]：token 白名单 + 拒绝路径分隔符 / `..` / 空串 / 纯 `.`、`..`；
 * - [isWithinRoot]：canonical 前缀校验，防符号链接 / `..` 折叠后的目录穿越。
 *
 * 生产侧 [AssetFileStaging] 委托本对象，行为与抽取前逐字一致。
 */
object AssetStagingTokens {

    /** 正式文件后缀（内部指针，mount 收到的是解码对象而非路径，后缀仅便于排查）。 */
    const val STORE_SUFFIX: String = ".asset"

    private val TOKEN_REGEX = Regex("[A-Za-z0-9._-]+")

    /** keyId → 稳定文件名（SHA-256 前 32 hex），避免 mount/path 特殊字符造成路径穿越。 */
    fun stableToken(key: AssetKey): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(key.keyId.toByteArray(Charsets.UTF_8))
        return buildString(capacity = 32) {
            digest.forEach { b -> append("%02x".format(b)) }
        }.take(32)
    }

    /**
     * token 合法性：非空、不含 `/` `\` `..`、不是纯 `.`/`..`，且匹配 `[A-Za-z0-9._-]+`。
     * 非法 token（`../x`、`a/b`、`a\b`、空串等）一律拒绝，不进入文件系统解析。
     */
    fun isValidToken(token: String): Boolean {
        if (token.isBlank() || token == "." || token == "..") return false
        if (token.contains('/') || token.contains('\\') || token.contains("..")) return false
        return TOKEN_REGEX.matches(token)
    }

    /**
     * canonical 前缀校验：[file] 的 canonicalPath 必须等于 [rootCanonicalPath] 或位于其下
     * （带分隔符前缀，避免 `/staging-evil` 被 `/staging` 前缀误判）。
     */
    fun isWithinRoot(rootCanonicalPath: String, file: File): Boolean {
        val fileCanonical = file.canonicalPath
        return fileCanonical == rootCanonicalPath ||
            fileCanonical.startsWith(rootCanonicalPath + File.separator)
    }
}
