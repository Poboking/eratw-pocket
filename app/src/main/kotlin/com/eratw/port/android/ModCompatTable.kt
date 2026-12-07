package com.eratw.port.android

import android.content.res.AssetManager

/**
 * ADR-013 D2 闸 2 的 compat 表读侧：把随 APK 打包的 [ASSET_NAME] 读成 [ModDexGate.SurfaceCompat]。
 *
 * 读侧纪律（与 [ModDexGate] 的闸 2 对齐：表**只能收紧拒绝，永不放行**）：
 * - **单次读**：装配期在 main thread 读一次，结果经构造参数注入 [ModCodeCarrierProvider]，逐包装载
 *   不再碰资产面（同 `GameHost.modRuntime` 的单路传值纪律）；
 * - **缺失 / 读失败 ⇒ 空表且不抛**：资产被裁掉、AssetManager 抛 IO 异常都退化为
 *   [ModDexGate.SurfaceCompat.EMPTY]，行为与「无任何 compat 信息」逐位一致（空表上闸 2 无事可做，
 *   判定退化成主判据一条）；
 * - **坏行不算失败**：逐行解析的坏行由 [ModDexGate.loadCompatTable] 计数丢弃（只做诊断），读侧不
 *   二次过滤、不因坏行降级整表。
 *
 * 资产内容的证据与维护口径写在表头注释里（表内只有 `#` 注释行与 `surface<TAB>minEngineApi` 两列行）。
 */
internal object ModCompatTable {

    /** 资产路径（相对 assets 根）：APK 内 `assets/mod-api-abi-compat.tsv`。 */
    const val ASSET_NAME: String = "mod-api-abi-compat.tsv"

    /**
     * 从 [source] 取表文本并解析成 [ModDexGate.SurfaceCompat]。
     *
     * [source] 返回 null（资产缺失）或抛异常（读失败）⇒ [ModDexGate.SurfaceCompat.EMPTY]，**不抛**：
     * 表读不到 = 闸 2 无事可做（降级成主判据一条），不能连带把 dex 装载链带死（ADR-013 D2）。
     *
     * @param source 取表文本的惰性来源（生产 = [loadFromAssets] 的资产读取；测试 = 内存文本）
     */
    fun load(source: () -> String?): ModDexGate.SurfaceCompat {
        val text = runCatching(source).getOrNull() ?: return ModDexGate.SurfaceCompat.EMPTY
        return ModDexGate.loadCompatTable(text)
    }

    /**
     * 读 `assets/` 下的 [ASSET_NAME] 并解析；资产缺失（FileNotFoundException）与读取中途失败一律
     * 返回空表，不抛、不重试。
     *
     * 调用点纪律：只在 main thread 装配期读一次（与总闸 / 工厂同一条「取好结论再进装配期」纪律）；
     * 本对象不认识 Context 与偏好表，[assets] 由调用方给。
     */
    fun loadFromAssets(assets: AssetManager): ModDexGate.SurfaceCompat = load {
        assets.open(ASSET_NAME).use { input -> input.readBytes().toString(Charsets.UTF_8) }
    }

    /**
     * 查一行 compat 信息：`surface` ⇒ [SurfaceCompatLookup]。
     *
     * 三种结果都必须能区分，**不能把「查不到」当成「不兼容」**（ADR-013 D2：Unregistered 不是拒绝依据）：
     * - [SurfaceCompatLookup.Unregistered]：表里没有这行（资产被裁、表为空、surface 超出已登记范围、
     *   或者 surface 是负数这类无意义输入）⇒ 调用方**没有任何兼容性结论**，不得据此拒绝装载；
     * - [SurfaceCompatLookup.Registered]：表里有这行，再用
     *   [SurfaceCompatLookup.Registered.incompatibilityOn] 按引擎版本判是否不兼容。
     *
     * 本函数不抛：`compat` 无论空表、坏行表、越界 surface 都给出结论（缺失即 Unregistered）。
     * **拒绝权仍在 [ModDexGate.verdict]**：这条查表只回答「表怎么说」，不回答「放不放」。
     * [SurfaceCompatLookup.Unregistered]（表没这行）**永远不是拒绝依据**；只有 Registered 且
     * [SurfaceCompatLookup.Registered.incompatibilityOn] 非 null 时，[ModDexGate.verdict] 的闸 2
     * 才会据此拒载——表只做单向收紧，不存在「表说兼容所以放行」。
     */
    fun lookup(surface: Int, compat: ModDexGate.SurfaceCompat): SurfaceCompatLookup {
        val minEngineApi = compat.minEngineApiFor(surface) ?: return SurfaceCompatLookup.Unregistered(surface)
        return SurfaceCompatLookup.Registered(surface = surface, minEngineApi = minEngineApi)
    }

    /**
     * 一步拿到「这条 surface 在 `engineApiVersion` 的引擎上不兼容」的结构化结论；兼容 / 无该行 ⇒ null。
     *
     * 等价于 [lookup] 后再调 [SurfaceCompatLookup.Registered.incompatibilityOn]，给调用点省一层 when。
     * null 同时覆盖「兼容」与「表里没这行」——要区分这两者就分别调 [lookup]。
     *
     * 这是 [ModDexGate.verdict] **闸 2 的入口**：非 null ⇒ 这层作者面在当前引擎上确实不可用，调用点
     * 据此 fail-closed 拒载；为 null **不构成放行依据**（放行仍由主判据 `compiledSurface <=
     * engineApiVersion` 决定，空表 / 缺行 / 读失败都走这条 null 路降级，不抛）。
     */
    fun incompatibilityOf(
        surface: Int,
        engineApiVersion: Int,
        compat: ModDexGate.SurfaceCompat,
    ): SurfaceCompatIncompatibility? = when (val hit = lookup(surface, compat)) {
        is SurfaceCompatLookup.Unregistered -> null
        is SurfaceCompatLookup.Registered -> hit.incompatibilityOn(engineApiVersion)
    }
}

/**
 * compat 表一次查表的结果面（[ModCompatTable.lookup] 的返回）。
 *
 * 分成两个子类型就是为了让「表没这行」与「表说这行不兼容」在类型上不可混淆：前者没有兼容性结论，
 * 后者才有 [Registered.minEngineApi] 可比。用 `Int?` 直接当返回值会让调用点写
 * `?: something` 把缺失静默折叠成某一种结论——这正是 ADR-013 D2 要避免的「表变成第二判据」。
 * 表可以单向收紧拒绝（闸 2），但不能替主判据下结论、更不能把「没登记」读成「不兼容」。
 */
internal sealed interface SurfaceCompatLookup {
    /** 被查的 surface（原样回带，便于调用点拼诊断，不必自己再存一份）。 */
    val surface: Int

    /** 表里没有这行 ⇒ **没有兼容性结论**（不是「不兼容」，也不是「兼容」）。 */
    data class Unregistered(override val surface: Int) : SurfaceCompatLookup

    /** 表里登记了这行：surface 这层作者面自 [minEngineApi] 起的引擎提供。 */
    data class Registered(
        override val surface: Int,
        /** 表里登记的「该 surface 自哪个引擎 API 起提供」。 */
        val minEngineApi: Int,
    ) : SurfaceCompatLookup {

        /**
         * 引擎 [engineApiVersion] 是否**够不着**这层作者面：不够 ⇒ 返回结构化不兼容结论，够 ⇒ null。
         *
         * 判据只有一条 `engineApiVersion < minEngineApi`，与 [ModDexGate.verdict] 的
         * `compiledSurface <= engineApiVersion` 是同一个不等式的两面（那里比「包的 surface vs 引擎」，
         * 这里比「表登记的起供版本 vs 引擎」），不引入第二套口径；非 null 即由 [ModDexGate.verdict]
         * 的闸 2 判为拒载（主判据已放行时）。
         */
        fun incompatibilityOn(engineApiVersion: Int): SurfaceCompatIncompatibility? =
            if (engineApiVersion < minEngineApi) {
                SurfaceCompatIncompatibility(
                    surface = surface,
                    minEngineApi = minEngineApi,
                    engineApiVersion = engineApiVersion,
                )
            } else {
                null
            }
    }
}

/**
 * 「表登记的起供版本比当前引擎新」的结构化结论（[SurfaceCompatLookup.Registered.incompatibilityOn] 的产物）。
 *
 * 三个数各自独立保留，是为了让拒绝面既能量化取证（日志/上报里三个数字分开记，读的人不必再解析
 * 句子），也能拼一句独立自述（[describe]）。**拒绝权只在 [ModDexGate.verdict]**：本结论是闸 2 的
 * 输入（非 null ⇒ 主判据放行后仍判拒载），自身不装载、不拒载、不改主判据。
 */
internal data class SurfaceCompatIncompatibility(
    /** 包的编译期 surface（= [SurfaceCompatLookup.surface]）。 */
    val surface: Int,
    /** 表登记：该 surface 自哪个引擎 API 起提供。 */
    val minEngineApi: Int,
    /** 当前引擎的 mod-api surface 版本。 */
    val engineApiVersion: Int,
) {

    /**
     * 诊断句子：一句话说清「哪一层作者面、要求哪个引擎、当前是哪个引擎」。
     *
     * 措辞刻意**不复用** [ModDexGate] 的 `COMPAT_HINT_FORMAT`（那句是挂在已拒绝结论后的补充后缀）；
     * 闸 2 的拒载句另有口径（带包名，只进日志与诊断/取证面，不上玩家可见文案表），本句留给诊断导出。
     */
    fun describe(): String =
        "mod surface v$surface 需要引擎 mod-api v$minEngineApi 起，当前引擎 mod-api v$engineApiVersion"
}

/**
 * 装配期 ABI 读数快照：引擎 API 版本 + compat 表（ADR-013 D2 闸 2 的登记面）。
 *
 * 两者是同一类「main thread 取好、单路传进装配期」的读数（同总闸 / [DexLoaderFactory] 的纪律），
 * 收成一个构造参数是为了不撞 [ModCodeCarrierProvider] 构造参数表的 detekt `LongParameterList`
 * 阈值（参数表已满，不再加第 7 个并列形参）；**不是**把两个判据合成一个「读数」：
 * [ModDexGate.verdict] 的主判据仍只看 `compiledSurface <= engineApiVersion`，[compat] 只参与闸 2
 * 的单向收紧（以及主判据拒绝时的补充后缀），永不放宽。
 */
internal class ModAbiReadout(
    /** 当前引擎的 mod-api surface 版本（判定真值：[ModDexGate.verdict] 的判据输入之一）。 */
    val engineApiVersion: Int = MOD_ENGINE_API_VERSION,
    /** compat 表读数；缺省空表 = 与接线前逐位一致（闸 2 无事可做，只补主判据拒绝的文案）。 */
    val compat: ModDexGate.SurfaceCompat = ModDexGate.SurfaceCompat.EMPTY,
)
