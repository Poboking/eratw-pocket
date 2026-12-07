package com.eratw.port.android

import java.io.File

/**
 * 盘面热更新（MODHOT-1）的**纯 Kotlin 判定层**：事件文件名 → packageId、包指纹、静默窗合并。
 *
 * 为什么单拆这一层：`FileObserver` 是 Android 面（JVM 单测里构造即 `Stub!`），而
 * 「哪个文件属于哪个包 / 这一包是否真变了 / 一批事件何时算落定」是纯判定，必须能在
 * JVM 定向单测里钉死。装配（观察者 + 轮询线程）在 [ModDirWatch]，本文件不 import Android。
 *
 * ## 指纹口径
 *
 * 指纹 = `ModRt2Paths.memberNames(packageId)`（导入链写出的全部产物，写序即名单序）+
 * `<pkg>.settings` 的 `长度/最后修改`串。**不看内容**：热更新要判的是「盘面换过没有」，
 * 内容级判等已由 `.sources.sha256`（Lane O）在导入期负责；这里每 tick 都会被调用，读字节
 * 会把一次静默窗变成一次全包 IO。
 *
 * 指纹相同 ⇒ 换成 [ModHotChangeRequests] 的 `applied` 读数后**不再重建**：市场更新链自己
 * 写盘 + 自提交 `Update`，盘面事件随后到达时指纹必然相同，跳过即可（这是「一次更新只重建
 * 一次」的唯一保证）。
 */
internal object ModDiskFingerprint {

    /** packageId 形态（与 `ModResourceStore` 的 `PACKAGE_ID_PATTERN` 同形，只做事件名过滤）。 */
    private val PACKAGE_ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")

    /** 指纹串的预分配估算（每成员 `名:长度/时间;` 三十来字节；只影响 StringBuilder 初始容量）。 */
    private const val FINGERPRINT_ESTIMATE_PER_MEMBER = 32

    /**
     * `mods/rt2/` 下**属于某个包**的成员后缀，按长度降序（`.sources.sha256` 先于 `.sources`）。
     *
     * 全部直引 `ModRt2Paths` / `ModSettingsStore` 的常量，不镜像字面量：盘面布局换了这里
     * 必须先红（穷举名单由 `ModPackageInventory` 的成员面守护）。
     */
    private val EVENT_SUFFIXES: List<String> = listOf(
        ModRt2Paths.FINGERPRINT_EXTENSION,
        ModRt2Paths.SOURCES_EXTENSION,
        ModRt2Paths.PACK_ID_EXTENSION,
        ModRt2Paths.MANIFEST_EXTENSION,
        ModRt2Paths.MODULE_EXTENSION,
        ModRt2Paths.ASSETMAP_EXTENSION,
        ModRt2Paths.CODE_ID_EXTENSION,
        ModRt2Paths.ASSET_DIR_SUFFIX,
        ModRt2Paths.CHARA_DIR_SUFFIX,
        ModSettingsStore.SETTINGS_EXTENSION,
    ).sortedByDescending { it.length }

    /**
     * 事件文件名 → packageId；不属于任何包（临时件 / journal / 未知后缀 / 非法段）返回 null。
     *
     * 点号是 packageId 的合法字符（`kojo-a.b`），所以**不能**按第一个 `.` 切，必须按已知
     * 后缀剥。`.tmp` / `.journal` 一类在途件自然落在「未知后缀」里被丢掉。
     */
    fun packageIdOf(eventName: String?): String? = eventName
        ?.takeIf { it.isNotEmpty() && !it.startsWith('.') }
        ?.let { name ->
            EVENT_SUFFIXES
                .firstOrNull { name.length > it.length && name.endsWith(it) }
                ?.let { name.dropLast(it.length) }
        }
        ?.takeIf { PACKAGE_ID.matches(it) }

    /** 该包当前盘面指纹（成员逐个 `长度/最后修改`；缺失成员记 `-`）。 */
    fun of(rt2Dir: File, packageId: String): String {
        val names = ModRt2Paths.memberNames(packageId) + (packageId + ModSettingsStore.SETTINGS_EXTENSION)
        val out = StringBuilder(names.size * FINGERPRINT_ESTIMATE_PER_MEMBER)
        for (name in names) {
            val file = File(rt2Dir, name)
            out.append(name).append(':')
            if (file.isFile) {
                out.append(file.length()).append('/').append(file.lastModified())
            } else {
                out.append('-')
            }
            out.append(';')
        }
        return out.toString()
    }

    /**
     * 该包是否「写完了」：manifest 与容器两件在盘上。
     *
     * 导入链逐件写盘，静默窗仍可能卡在写 `.assetmap` 的中途；容器或 manifest 缺一即判定
     * 半成品，**不入队**（半成品重建只会失败回退，白置一次「下次启动生效」）。
     */
    fun isComplete(rt2Dir: File, packageId: String): Boolean =
        File(rt2Dir, packageId + ModRt2Paths.MANIFEST_EXTENSION).isFile &&
            File(rt2Dir, packageId + ModRt2Paths.MODULE_EXTENSION).isFile
}

/**
 * 盘面事件的**静默窗合并**：一包最后一次事件距今 ≥ [windowMs] 才交出，期间反复写只算一次。
 *
 * 为什么不是「收到就重建」：导入 / 解压一次写七八件产物，逐件触发会重建七八次；静默窗把
 * 一次写入批收敛成一次重建。窗口取 [DEFAULT_WINDOW_MS]（900 ms）：比导入链单包写盘
 * 的尾段长、又落在「≤3 s 生效」的体验线内。
 *
 * 线程口径：`onEvent` 来自 `FileObserver` 回调线程，`drain` 来自轮询线程，两者都只经
 * `@Synchronized` 进同一个 map —— 本类自己保证并发安全，不向调用方转移责任。
 */
internal class ModDirChangeTracker(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
) {

    private val lastEventMs = HashMap<String, Long>()

    init {
        require(windowMs >= 0L) { "windowMs 必须非负：$windowMs" }
    }

    /** 记一次事件；返回归到的 packageId（不属于任何包 = null，调用方可只做日志）。 */
    @Synchronized
    fun onEvent(eventName: String?, nowMs: Long): String? {
        val packageId = ModDiskFingerprint.packageIdOf(eventName) ?: return null
        lastEventMs[packageId] = nowMs
        return packageId
    }

    /** 取走「已过静默窗」的包（每个包每轮最多交付一次）。 */
    @Synchronized
    fun drain(nowMs: Long): List<String> {
        if (lastEventMs.isEmpty()) return emptyList()
        val ready = ArrayList<String>(lastEventMs.size)
        val iterator = lastEventMs.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (nowMs - entry.value >= windowMs) {
                ready += entry.key
                iterator.remove()
            }
        }
        return ready
    }

    /** 当前仍在窗内的包（诊断 / 测试面）。 */
    @Synchronized
    fun pending(): Set<String> = lastEventMs.keys.toSet()

    /** 丢弃全部在窗事件（开关关掉 / 宿主收口时调用）。 */
    @Synchronized
    fun clear() {
        lastEventMs.clear()
    }

    companion object {
        /** 缺省静默窗：单包写盘批的尾段之上、体验线 3 s 之内。 */
        const val DEFAULT_WINDOW_MS: Long = 900L
    }
}
