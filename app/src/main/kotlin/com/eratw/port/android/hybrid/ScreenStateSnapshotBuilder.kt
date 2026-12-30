package com.eratw.port.android.hybrid

import com.kotera.port.core.screen.ScreenKeyBuilder
import com.kotera.port.render.api.ScreenStateSnapshot
import com.kotera.port.render.frame.FragmentSnapshot
import com.kotera.port.render.view.ConsoleScreen

/**
 * 每帧单次构造不可变 [ScreenStateSnapshot] 的唯一入口（HYBRID-OPEN-W4A）。
 *
 * 设计约束：
 * - 只读一次：屏正文、可见行基址、函数键在 [build] 内各取一次，之后整帧共用同一份快照，
 *   禁止下游逐字段回读 VM 或控制台（消除同一帧里两次 snapshot 拿到不同内容的漂移面）。
 * - generation 单调：每次 [build] 自增，且不依赖外部帧号——外部 revision 会在会话重建时
 *   回退，而自定义渲染体的缓存键以 generation 为口径，必须保证只增不减。
 * - 不可变：快照构造后不再改写；[lastSnapshot] 只返回最近一次的引用，调用方不得缓存它当作
 *   跨帧真值（下一帧就有新实例）。
 *
 * hud 读数当前恒为空表：宿主侧没有运行期 HUD 数据源（ConsoleScreen 只暴露日志、视口与按钮层），
 * 与其编造读数不如如实留空。TODO(verify)：HUD 权威源待宿主壳层补，补齐后在此单点接入。
 *
 * 线程纪律：只在控制器所在线程（生产 = 主线程）调用，内部无锁。
 *
 * @param language 当前显示语言的读取器（每帧求值一次，避免快照里存壳层引用）
 */
class ScreenStateSnapshotBuilder(private val language: () -> String) {

    private var generation: Long = 0L

    private var last: ScreenStateSnapshot? = null

    /**
     * 构造本帧快照。
     *
     * @param screen 当前控制台；null 表示本帧无屏（仍产出合法空快照，generation 照常推进）
     * @param functionKey 当前函数键；null 按空串处理
     * @param fragments 本帧已抽取的片段快照
     * @return 本帧不可变快照
     */
    fun build(
        screen: ConsoleScreen?,
        functionKey: String?,
        fragments: List<FragmentSnapshot> = emptyList(),
    ): ScreenStateSnapshot {
        val texts = screen?.snapshotText().orEmpty()
        val function = functionKey.orEmpty()
        val key = ScreenKeyBuilder.buildTexts(function, texts)
        generation += 1L
        val snapshot = ScreenStateSnapshot(
            generation = generation,
            screenKey = key.stableId,
            functionKey = function,
            visibleRowBase = screen?.visibleRowBase ?: 0,
            rows = texts,
            fragments = fragments,
            hud = emptyList(),
            language = language(),
        )
        last = snapshot
        return snapshot
    }

    /** 最近一次构造的快照；尚未构造过返回 null（自定义渲染体在首帧前读到的就是 null）。 */
    fun lastSnapshot(): ScreenStateSnapshot? = last
}
