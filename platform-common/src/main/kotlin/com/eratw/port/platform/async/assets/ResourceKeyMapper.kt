package com.eratw.port.platform.async.assets

import com.kotera.port.core.async.resource.AssetKey
import java.io.File

/**
 * 渲染裸资源串 → core-async [AssetKey] 的键映射策略（ASYNC-P2 收口复核问题 1）。
 *
 * [AssetTableImageProvider] 只依赖本口，不认识「裸名如何落到文件」；生产由
 * [GameRootResourceKeyMapper] 用同源 [ResourceNameResolver]（`GameImageFiles.locate`）
 * + gameRoot 相对化实现，台架 / 纯 JVM 测试可注入显式映射。
 */
fun interface ResourceKeyMapper {
    /** 资源串对应的键；解析不到（resolver miss / 越界 / 无法相对化）返回 null，调用方不得触发 load。 */
    fun keyFor(resource: String): AssetKey?
}

/**
 * 生产键映射：裸名 → [ResourceNameResolver] 命中真实文件 → 相对 [gameRoot] 的正斜杠路径
 * → [AssetSourceMounts.GAME] 键（根 = gameRoot，`AndroidAssetSource.forGameRoot` 已注册）。
 *
 * 选 GAME 单根而非按 resources/img/dat 拆 mount：`GameImageFiles.locate` 的结果可能在
 * `resources/`、`img/`、`dat/` 子树，也可能直接在 gameRoot 根下（带扩展名直查），
 * 一个 gameRoot 根统一承载，键 path 即相对路径，`AndroidAssetSource` 经
 * `SoundResourcePaths.resolve` 安全读取，不另写目录扫描。
 *
 * 纯 JVM（只依赖 [File] 与 core-async [AssetKey]），桌面单测可用真临时目录 + 真
 * `GameImageFiles` 验证「裸名 → 键 → AndroidAssetSource.read 读到真字节」。
 */
class GameRootResourceKeyMapper(
    private val resolver: ResourceNameResolver,
    private val gameRoot: File,
) : ResourceKeyMapper {

    override fun keyFor(resource: String): AssetKey? = when {
        resource.isEmpty() -> null
        else -> resolver.locate(resource)?.let { file ->
            relativize(file)?.let { relative -> AssetKey(AssetSourceMounts.GAME, relative) }
        }
    }

    /** 把命中文件转成相对 gameRoot 的正斜杠路径；不在根内 / IO 异常返回 null。 */
    private fun relativize(file: File): String? = try {
        val rootPath = gameRoot.toPath()
        val filePath = file.toPath()
        if (!filePath.startsWith(rootPath)) {
            null
        } else {
            rootPath.relativize(filePath).toString().replace(File.separatorChar, '/')
        }
    } catch (_: Throwable) {
        null
    }
}
