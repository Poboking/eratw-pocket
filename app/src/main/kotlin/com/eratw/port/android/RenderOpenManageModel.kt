package com.eratw.port.android

/**
 * 声明式渲染接管的**单包状态行**（纯数据，不碰 Android、不碰 Compose）。
 *
 * 一行回答玩家一个问题：「这个包现在管着什么、有没有出事、我关没关它」。
 *
 * ## 字段口径
 * - [activeClaims]：该包当前**活跃**的挂点声明数。0 = 声明过但这次没生效（角色不在场等运行期
 *   no-op），行仍要画出来 —— 否则玩家会以为包没装。
 * - [conflictCount]：同一挂点被多个包同时声明而判冲突的条数（装载期结构判定的结果，不是运行期）。
 * - [tombstonedCount]：被熔断机制停掉的接管条数（一旦熔断，本进程内不再复活，见契约
 *   fail-closed 的「运行期缺角色 no-op 不算熔断」那条边界）。
 * - [enabled]：**缺省值**，权威是 [UiPrefs.readRenderOpenDisabledPackages] 的名册；渲染前一律经
 *   [RenderOpenManage.withEnabled] 覆盖，别信行里这个值。
 */
data class RenderOpenRow(
    val packageId: String,
    val activeClaims: Int = 0,
    val conflictCount: Int = 0,
    val tombstonedCount: Int = 0,
    val enabled: Boolean = true,
) {

    /** 有活跃接管。 */
    val hasActive: Boolean get() = activeClaims > 0

    /** 有挂点冲突。 */
    val hasConflict: Boolean get() = conflictCount > 0

    /** 有被熔断的接管。 */
    val hasTombstone: Boolean get() = tombstonedCount > 0
}

/**
 * 清单筛选档。
 *
 * 阶段 1 卡片只画 [ALL]（契约只给 5 条三语文案，筛选标签不在其中，界面不擅自造字）；
 * 枚举与筛选逻辑先落在模型层，等文案列进契约再挂成 chips —— 逻辑已经可单测，不必等 UI。
 */
enum class RenderOpenFilter {
    /** 全部已申请接管的包。 */
    ALL,

    /** 开着的、且有活跃挂点的包。 */
    ACTIVE,

    /** 有冲突的包（无论开关）。 */
    CONFLICT,

    /** 有熔断的包（无论开关）。 */
    TOMBSTONED,

    /** 被玩家关掉的包。 */
    OFF,
}

/**
 * 清单摘要（标题右侧徽标用）：全部按「覆盖开关后的全量」算，**不受当前筛选影响** ——
 * 徽标报的是账本总数，不是这一屏可见条数，否则筛选一动读数就骗人。
 */
data class RenderOpenSummary(
    val total: Int,
    val enabled: Int,
    val disabled: Int,
    val active: Int,
    val conflicted: Int,
    val tombstoned: Int,
)

/**
 * 清单的纯逻辑：排序 / 名册覆盖 / 筛选 / 摘要。
 *
 * 分出这一层的理由：卡片只做「画」，判断全在这里，因此每条规则都能用纯 JVM 单测钉住
 * （见 RenderOpenManageModelTest），不用为了一条排序去起 Compose。
 */
internal object RenderOpenManage {

    /** 稳定排序：packageId 升序；同 id（多 owner 各报一条）保持输入顺序，重组时列表不跳动。 */
    fun sort(rows: List<RenderOpenRow>): List<RenderOpenRow> = rows.sortedBy { it.packageId }

    /**
     * 把关闭名册覆盖到每行的 [RenderOpenRow.enabled] 上。
     *
     * 名册是唯一权威（见 [UiPrefs.readRenderOpenDisabledPackages]）：行里带的 enabled 只当缺省，
     * 绝不反过来用行去纠正名册 —— 否则「注册表说开、玩家关了」时玩家关不掉。
     */
    fun withEnabled(rows: List<RenderOpenRow>, disabledPackages: Set<String>): List<RenderOpenRow> =
        rows.map { it.copy(enabled = it.packageId !in disabledPackages) }

    /** 按档筛选（入参请先过 [withEnabled]，否则 [RenderOpenFilter.ACTIVE] 与 [RenderOpenFilter.OFF] 没意义）。 */
    fun filter(rows: List<RenderOpenRow>, filter: RenderOpenFilter): List<RenderOpenRow> =
        when (filter) {
            RenderOpenFilter.ALL -> rows
            RenderOpenFilter.ACTIVE -> rows.filter { it.enabled && it.hasActive }
            RenderOpenFilter.CONFLICT -> rows.filter { it.hasConflict }
            RenderOpenFilter.TOMBSTONED -> rows.filter { it.hasTombstone }
            RenderOpenFilter.OFF -> rows.filter { !it.enabled }
        }

    /** 卡片真正渲染的那一串：覆盖开关 → 筛选 → 稳定排序。 */
    fun visible(
        rows: List<RenderOpenRow>,
        disabledPackages: Set<String>,
        filter: RenderOpenFilter = RenderOpenFilter.ALL,
    ): List<RenderOpenRow> = sort(filter(withEnabled(rows, disabledPackages), filter))

    /** 摘要计数：按覆盖开关后的全量算（与筛选无关）。 */
    fun summarize(rows: List<RenderOpenRow>, disabledPackages: Set<String>): RenderOpenSummary {
        val merged = withEnabled(rows, disabledPackages)
        return RenderOpenSummary(
            total = merged.size,
            enabled = merged.count { it.enabled },
            disabled = merged.count { !it.enabled },
            active = merged.count { it.hasActive },
            conflicted = merged.count { it.hasConflict },
            tombstoned = merged.count { it.hasTombstone },
        )
    }
}
