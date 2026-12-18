package com.eratw.port.platform.async.assets

import java.io.File

/**
 * 渲染裸资源名 → 实际图片文件的窄缝（ASYNC-P2 收口复核问题 1）。
 *
 * 生产实现由 [com.eratw.port.platform.image.GameImageFiles] 提供，与其 legacy `locate`
 * **同源**：`resources` / `img` / `dat` 候选目录索引（文件名 stem 与全名两键）+
 * `gameRoot/<资源串>` 直查 + 图片扩展名回落，**禁止**在 [AssetTableImageProvider] 里另写
 * 一套目录扫描或扩展名猜测。纯 JVM 口（只依赖 [File]），桌面单测可直接用真临时目录 +
 * 真 `GameImageFiles` 验证「裸名字 → 键 → [AndroidAssetSource] 读到真字节」。
 *
 * 线程口径：实现内部索引并发安全（`GameImageFiles` 用 `ConcurrentHashMap` + lazy），
 * 可在 UI / VM / compute 线程调用；返回 null 表示该裸名字在游戏根下解析不到文件。
 */
fun interface ResourceNameResolver {
    /** 资源名命中的普通文件；解析不到 / 越界 / 非文件一律返回 null。 */
    fun locate(resource: String): File?
}
