package com.eratw.port.platform.async.assets

import android.content.res.AssetManager
import com.kotera.port.core.async.resource.AssetKey
import com.kotera.port.core.async.resource.AssetSource
import com.kotera.port.core.host.SoundResourcePaths
import com.kotera.port.core.mod.ModResourceStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/**
 * 双源 [AssetSource] 平台实现（ASYNC-C2 四端口之一：Source）。
 *
 * ## 路由（按 [AssetKey.mount]）
 * - [AssetSourceMounts.ASSETS]：走 [AssetManager]（APK 内只读资产），流用 `.use{}` 关闭后返回字节；
 * - 其余 mount：走构造注入的文件系统根（默认装配 `mods` / `patch` / `resources` / `sound`，
 *   见 [forGameRoot]），根目录下的相对路径解析复用 core-vm 已测的
 *   [SoundResourcePaths.resolve]（`.`/`..` 折叠、绝对路径 / 盘符 / 冒号拒绝、大小写回落），
 *   **不另造一套路径安全逻辑**。
 *
 * ## 缺失 / 失败语义（不穿透）
 * - 平台原生口径 [readBytes]：文件缺失、未知 mount、AssetManager / 文件 IO 异常一律返回 null，
 *   绝不把异常抛过端口边界；
 * - core-async 契约的 [read] 是非空 `ByteArray`，故 [readBytes] 为 null 时抛
 *   [AssetSourceNotFoundException]，由 `AssetTable` 捕获转 FAILED（可重试），不吞异常、也不崩线程。
 *
 * 线程口径：compute 线程被 `AssetTable` 调用；本类无共享可变状态（`fileRoots` 构造后只读）。
 *
 * @param assetReader assets mount 的字节读取缝；生产用 [AssetManagerBytesReader]，测试注入假实现。
 * @param fileRoots mount → 文件系统根目录（构造后只读）。
 * @param diagnosticSink 诊断出口（未知 mount / IO 异常 / 超限）；null = 静默。
 * @param maxFileBytes 单文件字节上限（缺省 [ModResourceStore.MAX_OVERRIDE_ASSET_BYTES] = 16 MiB）。
 */
class AndroidAssetSource(
    private val assetReader: AssetBytesReader?,
    private val fileRoots: Map<String, File>,
    private val diagnosticSink: ((String) -> Unit)? = null,
    private val maxFileBytes: Long = ModResourceStore.MAX_OVERRIDE_ASSET_BYTES,
) : AssetSource {

    /** 生产构造：直接吃 [AssetManager]（内部包一层 [AssetManagerBytesReader]）。 */
    constructor(
        assetManager: AssetManager?,
        fileRoots: Map<String, File>,
        diagnosticSink: ((String) -> Unit)? = null,
        maxFileBytes: Long = ModResourceStore.MAX_OVERRIDE_ASSET_BYTES,
    ) : this(
        assetReader = assetManager?.let {
            AssetManagerBytesReader(it, maxFileBytes) { message -> diagnosticSink?.invoke(message) }
        },
        fileRoots = fileRoots,
        diagnosticSink = diagnosticSink,
        maxFileBytes = maxFileBytes,
    )

    /** core-async 端口：非空字节；缺失抛 [AssetSourceNotFoundException]（AssetTable 转 FAILED）。 */
    override fun read(key: AssetKey): ByteArray =
        readBytes(key) ?: throw AssetSourceNotFoundException(key)

    /** 平台原生空值口径：任何缺失 / IO 失败都返回 null，不抛。 */
    fun readBytes(key: AssetKey): ByteArray? {
        return if (AssetSourceRouting.isAssetsMount(key.mount)) {
            val reader = assetReader
            if (reader == null) {
                diagnose("assets 源未装配 AssetManager：${key.keyId}")
                return null
            }
            val bytes = try {
                reader.read(key.path)
            } catch (t: Throwable) {
                diagnose("assets 读取异常 ${key.keyId}: ${t.javaClass.simpleName}: ${t.message}")
                null
            }
            // 注入式 reader（测试假实现 / 未来其它实现）的出口复核：生产 reader 已在流式拷贝内
            // 封顶，这里兜住「先分配后返回」的 reader，超限同样 fail-closed 不返回整份字节。
            if (bytes != null && bytes.size.toLong() > maxFileBytes) {
                diagnose("assets 资源超过单文件字节上限：${key.keyId} size=${bytes.size} limit=$maxFileBytes")
                null
            } else {
                bytes
            }
        } else {
            val root = AssetSourceRouting.fileRootFor(key.mount, fileRoots)
            if (root == null) {
                diagnose("未知 mount=${key.mount}（未配置文件根）：${key.keyId}")
                return null
            }
            readFileRoot(root, key.path, key)
        }
    }

    private fun readFileRoot(root: File, relativePath: String, key: AssetKey): ByteArray? {
        // 复用 core-vm 安全相对解析：逃出根 / 绝对路径 / 盘符 / 冒号 / 目录形态一律 null。
        // core 侧返回 String 路径（K1 去 java.io.File），platform 仍以 File 做流/长度操作。
        val resolved = SoundResourcePaths.resolve(root.toString(), relativePath) ?: return null
        val file = File(resolved)
        if (!file.isFile) return null
        // 先按文件长度 fail-closed：超限不进流式拷贝、不分配整份字节（F-L-03）。
        val length = file.length()
        if (length > maxFileBytes) {
            diagnose("资源超过单文件字节上限：${file.absolutePath} size=$length limit=$maxFileBytes（${key.keyId}）")
            return null
        }
        return try {
            file.inputStream().use { input -> readBoundedStream(input, maxFileBytes, file.absolutePath) }
        } catch (t: Throwable) {
            diagnose("文件读取异常 ${file.absolutePath}: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    /**
     * 带硬上限的流式拷贝：64 KiB 缓冲循环，累加超过 [limit] 立即放弃整份返回 null（不截断）。
     * 与 [com.eratw.port.android.UriNames.readBoundedBytes] 同形（app 侧 ContentResolver 口），
     * 本口在 platform 纯 JVM 面，不引 android.net.Uri。
     */
    private fun readBoundedStream(input: InputStream, limit: Long, pathForDiagnostic: String): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) {
                diagnose("资源读取超过单文件字节上限：$pathForDiagnostic limit=$limit")
                return null
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun diagnose(message: String) {
        runCatching { diagnosticSink?.invoke(message) }
    }

    /** AssetManager → [AssetBytesReader]：`open` 失败（FileNotFoundException 等）折成 null；流式拷贝带上限。 */
    private class AssetManagerBytesReader(
        private val assets: AssetManager,
        private val maxBytes: Long,
        private val diagnose: (String) -> Unit,
    ) : AssetBytesReader {
        override fun read(path: String): ByteArray? = try {
            assets.open(path, AssetManager.ACCESS_STREAMING).use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) {
                        diagnose("assets 资源超过单文件字节上限：$path limit=$maxBytes")
                        return null
                    }
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        /**
         * 生产装配：`assets` 走 [AssetManager]；`mods` / `patch` / `resources` / `sound`
         * 相对 [gameRoot] 拼文件根；[AssetSourceMounts.GAME] 直接以 [gameRoot] 为根
         * （渲染裸名经 `ResourceNameResolver` 解析后取相对路径挂此 mount）。
         * 目录不存在也合法（读取时按缺失返回 null）。
         */
        @JvmStatic
        fun forGameRoot(
            assetManager: AssetManager?,
            gameRoot: File,
            diagnosticSink: ((String) -> Unit)? = null,
        ): AndroidAssetSource {
            val roots = linkedMapOf(
                AssetSourceMounts.MODS to File(gameRoot, AssetSourceMounts.MODS),
                AssetSourceMounts.PATCH to File(gameRoot, AssetSourceMounts.PATCH),
                AssetSourceMounts.RESOURCES to File(gameRoot, AssetSourceMounts.RESOURCES),
                AssetSourceMounts.SOUND to File(gameRoot, AssetSourceMounts.SOUND),
                AssetSourceMounts.GAME to gameRoot,
            )
            return AndroidAssetSource(assetManager, roots, diagnosticSink)
        }
    }
}
