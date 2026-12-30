package com.eratw.port.platform.async.assets

import com.kotera.port.core.async.resource.AssetKey
import java.io.File

/**
 * [AssetKey.mount] 的平台侧取值口径。
 *
 * core-async 的 [AssetKey] 只把 mount 当自由字符串，不定义常量；本文件**不新造词汇**，
 * 全部对齐仓库既有目录 / Android 概念：
 *
 * - [ASSETS] = `"assets"`：APK 内只读资产，走 `android.content.res.AssetManager`
 *   （与 `GameStorage.openAsset` / `AndroidAssetTree` 同源）；
 * - [MODS] = `"mods"`：游戏根下 mod 覆盖目录顶层，对齐 core-vm
 *   `ModResourceStore.RT2_DIR_RELATIVE_PATH = "mods/rt2"`（包资源在 `mods/rt2/<pkg>.assets/`）；
 * - [PATCH] = `"patch"`：宿主配置的补丁覆盖根（本轮任务点名的 mod / patch 双源之一）。
 *   注意仓库内 OTA 块补丁是 zip 内的 `update-blocks/` 虚拟树（`BlockDeltaAssetTree`），
 *   与本文件系统覆盖根不是同一机制，勿混；生产可经构造参数把它指向任意目录；
 * - [RESOURCES] = `"resources"`：官方 CSV 图片资源子树（`ResourceContents` 的 `resources/`）；
 * - [SOUND] = `"sound"`：音效目录（`SoundResourcePaths.SOUND_DIR_NAME`）；
 * - [GAME] = `"game"`：**游戏根本身**作为文件根。渲染裸名经 `ResourceNameResolver`
 *   （`GameImageFiles.locate`）解析出的文件可能落在 `resources/`、`img/`、`dat/` 子树，
 *   也可能直接在 gameRoot 根下（带扩展名直查）；用一个 gameRoot 根的 mount 统一承载，
 *   键 path 取「相对 gameRoot 的正斜杠路径」，避免按子目录拆多个 mount 再各写一套路由。
 *
 * 路由是纯字符串 / Map 查找（[AssetSourceRouting]），不碰 Android API，便于纯 JVM 单测。
 */
object AssetSourceMounts {
    /** APK 内只读 assets：走 AssetManager。 */
    const val ASSETS: String = "assets"

    /** 游戏根下 mod 覆盖目录（`mods/rt2/...` 的顶层）。 */
    const val MODS: String = "mods"

    /** 宿主补丁覆盖根（文件系统源；具体目录由装配注入）。 */
    const val PATCH: String = "patch"

    /** 官方 CSV 图片资源目录。 */
    const val RESOURCES: String = "resources"

    /** 音效目录。 */
    const val SOUND: String = "sound"

    /** 游戏根本身（裸名解析后的相对路径统一挂此 mount；根 = gameRoot）。 */
    const val GAME: String = "game"
}

/**
 * 平台侧字节读取缝：生产由 AssetManager 实现，单测注入假 reader，
 * 避免在纯 JVM 测试里构造不可实例化的 `android.content.res.AssetManager` 桩。
 *
 * 实现约定：读到字节返回；文件不存在 / IO 失败一律返回 null，**不抛异常**。
 */
fun interface AssetBytesReader {
    fun read(path: String): ByteArray?
}

/**
 * 资源缺失的显式信号。
 *
 * core-async 的 `AssetSource.read(key)` 签名是非空 `ByteArray`，无法直接返回 null；
 * 故平台源在「缺失 / 读不到」时抛本异常，由 `AssetTable.runLoad` 的 `catch (Throwable)`
 * 统一转成 FAILED（可重试），异常不穿透协程 / 计算线程。平台原生空值口径见
 * `AndroidAssetSource.readBytes`（返回 null，不抛）。
 */
class AssetSourceNotFoundException(val key: AssetKey) :
    java.io.IOException("资源源缺失：${key.keyId}")

/**
 * mount → 源 的纯路由（无 Android 依赖）。
 *
 * - [AssetSourceMounts.ASSETS] 走 AssetManager（由 [AndroidAssetSource] 持有 reader）；
 * - 其余 mount 在 `fileRoots` 里查文件系统根；查不到 = 未知 mount，调用方记诊断并按缺失处理，
 *   **不假装命中**。
 */
object AssetSourceRouting {

    fun isAssetsMount(mount: String): Boolean = mount == AssetSourceMounts.ASSETS

    fun fileRootFor(mount: String, fileRoots: Map<String, File>): File? = fileRoots[mount]
}
