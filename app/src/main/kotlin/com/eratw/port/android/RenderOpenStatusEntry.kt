package com.eratw.port.android

/**
 * 声明式渲染接管的**进程级只读读数口**（照 [ModUiSettingsEntry] 的 install/read 范式）。
 *
 * ## 为什么要有这么一个口子
 * 接管清单位于 RT2 装载链（registry）里，而设置页与它不在同一条组合链上：设置页不能直接持有
 * registry（会把它拖进 UI 壳的构造依赖，也让单测必须造一个 registry）。所以由**持有 registry 的
 * 那一侧**在装配期 [install] 一个只读读数函数，设置页只 [read]。这与既有 Mod 运行时概览读数口
 * 同构，同一台设备上两份读数不会各说一套。
 *
 * ## 三态语义（卡片按此显示或隐藏）
 * - [read] 返回 null：**没有任何一方安装过**（旧包 / 没开混合界面 / Mod 运行时未启用）⇒
 *   卡片整块不渲染，设置页与从前逐像素一致；
 * - 返回空列表：装了口子但这局没有任何包申请接管 ⇒ 卡片保留、内部画空态（[SettingsStrings
 *   .renderOpenEmpty]），让玩家知道「这个功能活着，只是没东西」；
 * - 返回非空：逐包一行。
 *
 * 线程纪律：只在 UI 线程读（组合期一次），provider 由装配期安装，安装后不再变化 ——
 * 与 [ModUiSettingsEntry] 的读写边界一致。
 */
internal object RenderOpenStatusEntry {

    @Volatile
    private var liveProvider: (() -> List<RenderOpenRow>?)? = null

    @Volatile
    private var wiredOwner: Any? = null

    /**
     * 安装读数口（重复安装 = 后者生效，同一 owner 重复安装幂等）。
     *
     * provider 允许返回 null 表示「装了口子但这次没有账本」，此时按未安装处理（卡片隐藏）——
     * 与「运行时总闸关 ⇒ 零读数」同口径。
     */
    fun install(owner: Any, provider: () -> List<RenderOpenRow>?) {
        liveProvider = provider
        wiredOwner = owner
    }

    /**
     * 总开关门控：混合界面关（[enabled] = false）时返回 null，卡片整块不渲染（含空态卡）。
     *
     * 为什么落在读数口而不是让每个装配点各写一遍 if：null 本来就是三态语义里「无账本 ⇒ 整块
     * 隐藏」的那条出口，门控与它同源；壳层只做装配转发，调用点漏写分支的代价是关态下设置页
     * 多出一块空态卡。关态下**不调用** [rows]，控制器不必为一块看不见的卡片取快照。
     *
     * @param enabled 混合界面总开关（壳层本地镜像，回前台热切）
     * @param rows 开态下取本局接管清单快照；关态不调用
     */
    fun gatedRows(enabled: Boolean, rows: () -> List<RenderOpenRow>?): List<RenderOpenRow>? =
        if (enabled) rows() else null

    /**
     * 摘掉读数口：只有当前 owner 能摘。
     *
     * 为什么认 owner 而不是无条件清空：宿主重装（旧 owner 先卸载、新 owner 后安装）的时序不保证，
     * 无条件清空会让后装的口子被前一个的卸载顺手抹掉，症状是「设置页偶尔空一下」。
     */
    fun uninstall(owner: Any) {
        if (wiredOwner === owner) {
            liveProvider = null
            wiredOwner = null
        }
    }

    /** 读当前接管清单；null = 没人安装过（卡片整块不渲染）。 */
    fun read(): List<RenderOpenRow>? = liveProvider?.invoke()

    /** 测试用：当前 owner 快照（不当公开 API）。 */
    internal fun wiredOwnerSnapshot(): Any? = wiredOwner
}
