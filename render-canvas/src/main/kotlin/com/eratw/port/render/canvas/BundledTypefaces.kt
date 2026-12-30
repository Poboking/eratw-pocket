package com.kotera.port.render.canvas

import android.content.res.AssetManager
import android.graphics.Typeface
import com.kotera.port.render.font.BundledFontFamily

/**
 * 随包字体族 → [Typeface] 的**进程级**加载口。
 *
 * 提出来的理由：这条「族 → `Typeface.createFromAsset`」的规则原先只长在
 * [CanvasConsoleView] 的实例缓存里，字体卡要做预览就必须再抄一份 —— 缺包/坏包吞
 * RuntimeException 的口径一旦分叉，就会出现「设置页画得出来、进游戏却是方块」这种分不清
 * 谁对的现象。现在创建规则只有这一处，正文渲染与设置页预览共用同一份 Typeface 实例。
 *
 * 缓存口径：**按族名 LRU 4 项**。单个 CJK 子集解码后的原生内存是 MB 级，九族全留会顶到
 * 几十 MB（本项目有内存闸），而正文同一时刻只用一族、预览一次只看一族，4 项足够覆盖
 * 「切族来回比较」的最短循环。淘汰只是丢引用，下次再解码，行为不变。
 *
 * 线程：`createFromAsset` 是解码动作（十到几百毫秒），调用方可放到 IO 线程；本对象自身
 * 加锁，逐字形热路径命中缓存时只是一次哈希查表。
 */
object BundledTypefaces {

    /** 同时驻留的族数上限（见类文档：九族全留会抵掉内存闸的余量）。 */
    private const val MAX_ENTRIES = 4

    /** 访问序 LRU 的装载因子（条目数只有个位数，取值不影响行为）。 */
    private const val LOAD_FACTOR = 0.75f

    /** 访问序 LRU：`get` 也记一次访问，让「来回切两族」不至于每次都重解码。 */
    private val cache = object : LinkedHashMap<String, Typeface>(MAX_ENTRIES, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Typeface>?): Boolean =
            size > MAX_ENTRIES
    }

    /**
     * 取该族的 Typeface；`assets` 缺文件（裁剪包/坏包）或解码失败时回 `null`。
     *
     * 失败一律吞成 `null` 而**不抛**：`Typeface.createFromAsset` 对缺包/坏包抛
     * `RuntimeException`，但字体缺失不许把整帧渲染或整页设置打挂 —— 调用侧退
     * [Typeface.MONOSPACE]，与原版 `FontFactory.cs:52-54` 的容错同源。
     */
    @Synchronized
    fun of(assets: AssetManager, family: BundledFontFamily): Typeface? {
        cache[family.family]?.let { return it }
        val loaded = try {
            Typeface.createFromAsset(assets, family.asset)
        } catch (_: RuntimeException) {
            null
        }
        if (loaded != null) cache[family.family] = loaded
        return loaded
    }

    /** 丢掉全部已解码实例（内存闸低档时调用；下次取用重新解码）。 */
    @Synchronized
    fun clear() {
        cache.clear()
    }
}
