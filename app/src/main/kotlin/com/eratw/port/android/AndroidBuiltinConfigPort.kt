package com.eratw.port.android

import com.kotera.port.core.plugin.PluginBuiltinConfigPort
import java.io.File

/**
 * 内置公用配置读取端口的 Android 实现：读 `<游戏根>/plugins/AiKeyBuiltin.txt`。
 *
 * 261220 随包 `plugins/` 目录里带着这个文件（`StageGameAssetsTask` 的
 * `OVERLAY_DATA_DIRS` 含 `plugins`，随 staging 进 APK）；上游 `AiKeyProtect.dll` 按
 * 「DLL 同目录」找它，移植侧 DLL 不存在，落点等价为 `<游戏根>/plugins/`。
 *
 * 按「修改时间 + 大小」缓存文本，文件缺失/读失败返回 null（core 回落上游默认值）。
 */
internal class AndroidBuiltinConfigPort(gameRoot: String) : PluginBuiltinConfigPort {

    private val file = File(File(gameRoot, PLUGINS_DIR), FILE_NAME)
    private var cachedStamp: Pair<Long, Long>? = null
    private var cachedText: String? = null

    @Synchronized
    override fun readText(): String? {
        if (!file.isFile) return null
        val stamp = file.lastModified() to file.length()
        return if (stamp == cachedStamp) {
            cachedText
        } else {
            runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.also {
                cachedStamp = stamp
                cachedText = it
            }
        }
    }

    private companion object {
        const val PLUGINS_DIR = "plugins"
        const val FILE_NAME = "AiKeyBuiltin.txt"
    }
}
