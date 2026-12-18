/** C 档：java.util.concurrent.atomic.AtomicReference + 本模块 ModHostLog（jvmMain）。 */
package com.eratw.port.android

import com.eratw.port.modhost.ModHostLog
import java.util.concurrent.atomic.AtomicReference

/**
 * `mods/rt2/` 写权限的单飞闸（A-4）：一个进程内同一时刻只许一条导入链动手。
 *
 * 为什么要有这一层：补丁导入（`SettingsActivity.runModImport`）与市场「装进游戏」
 * （[com.eratw.port.android.market.MarketGameBridge.importInstalled]）是两条互不相识的
 * 入口，各自的单飞闸分属不同的 owner（Activity 私有 `AtomicBoolean` / 市场覆盖层的 UI
 * 状态），而两条链最终汇到同一个无锁的 [ModArtifactTransaction.commit]（`commit` 全文
 * 没有 `synchronized` / `ReentrantLock` / `AtomicReference`）。
 *
 * 闸放在这里而不是 Activity 字段：导入线程跨 Activity 实例存活时，实例字段的闸会随
 * 实例一起失效（`AndroidManifest.xml:154-155` 自述 SAF 全屏界面会让设置页走
 * stopped/销毁），只有进程级单例拦得住后来者。
 *
 * 语义（确定性、可单测，不依赖线程时序）：
 * - 空闸上 [tryEnter] 成功；闸被占时**立刻返回 false**，不排队 —— 一次导入是十几秒
 *   编译，排队等于让玩家对着不动的界面等第二轮。
 * - 同一 owner 重入也返回 false（CAS 换不掉已被占的值）；调用方必须成对 release。
 * - [release] 只对持有者生效；非持有者调用是 no-op，绝不把别人的闸清掉。
 */
class ModRt2WriteGate {

    /** 闸的占用者。新增入口先在此登记，避免用字符串 owner 拼错。 */
    enum class Writer {
        /** 设置页 SAF 补丁导入（`SettingsActivity.runModImport`）。 */
        SAF_IMPORT,

        /** 市场「装进游戏」（`MarketGameBridge.importInstalled`）。 */
        MARKET_BRIDGE,

        /** 设置页「重新编译」原位替换（`ModRecompiler.recompile` → `replaceArtifacts`）。 */
        RECOMPILE,

        /** 显式卸载（`ModManageUninstall.uninstall`：删 rt2 成员 + 回收台账；Mod 列表与口上卡同链）。 */
        UNINSTALL,

        /** 官方补丁自动应用（`PatchModsApplier.apply`：下载线程落成品包三件套 + 热换装）。 */
        PATCH_APPLY,
    }

    private val holder = AtomicReference<Writer?>(null)

    /** 当前占用者；null = 空闲。诊断/上屏用。 */
    fun owner(): Writer? = holder.get()

    /** 闸是否被占（与 [owner] 同一份真源，不另存一份布尔）。 */
    val isBusy: Boolean
        get() = holder.get() != null

    /** 尝试占用；成功 true。被占（含同一 owner 重入）时 false，不等待。 */
    fun tryEnter(owner: Writer): Boolean = holder.compareAndSet(null, owner)

    /** 释放；只有当前持有者调用才生效，其余一律 no-op。 */
    fun release(owner: Writer) {
        holder.compareAndSet(owner, null)
    }

    /**
     * 把**整段写相位**包在闸里：抢到闸才跑 [block]，抢不到跑 [onBusy] 并原样返回它的结果。
     *
     * 为什么不让调用点自己成对 `tryEnter`/`release`：一次导入的写盘不止四件套 `commit`
     * 一处（还有 `saveArtifact` 的 chara / 侧车、`finalizeCodeArtifact`、`stagedAssets.commit`），
     * 调用点漏一次 release 就是闸永久占用，漏一次 tryEnter 就是两条链交叉写同一批正式名。
     * 包成助手后「进闸 → 干活 → 出闸」只有一个形状，异常也由 finally 兜住。
     *
     * [onBusy] 负责给出口一个**可辨结果**（导入失败面 / 桥的忙态句 / 重编的 Skipped），
     * 本函数不替调用方编文案、不改盘面。
     */
    inline fun <T> withWriter(owner: Writer, onBusy: () -> T, block: () -> T): T {
        if (!tryEnter(owner)) return onBusy()
        try {
            return block()
        } finally {
            release(owner)
        }
    }

    /**
     * 异步版 [withWriter]（设置页两条导入入口都是裸 `Thread` + 回 UI 线程，不阻塞点击）：
     * 抢到闸后先跑 [beforeLaunch]（仍在调用线程 = UI 线程，用于置「导入中」状态），再起
     * [threadName] 线程跑 [block]；线程退出（正常或异常）由 finally 归还闸。抢不到闸跑
     * [onBusy] 并返回 false —— 此时 [beforeLaunch] 与 [block] 一次都不跑，界面上不留半截状态。
     *
     * **线程体异常必须留痕**：线程里没有 catch 时，`block` 抛出的异常只会交给线程默认
     * 处理器（Android 上 = 直接崩进程），诊断面什么都看不到——玩家只看到闪退，取证只能靠
     * 猜。这里在交回默认处理器之前先落一条 [ModHostLog] ERROR（带完整栈），崩溃语义保持
     * 原样（不吞异常：吞掉会让「导入失败」变成「界面永远停在导入中」）。
     * 两条调用链（[com.eratw.port.android.SettingsActivity.runModImport] /
     * `marketBridgeImportWork`）各自已在 `block` 内把业务失败折成导入失败面，
     * 走到这里的只会是它们没接住的意外异常。
     *
     * `TooGenericExceptionCaught`：这里是**线程的最后一层兜底**，目的就是「任何东西都先留痕」，
     * 没有更窄的可捕类型；不吞（记完照原样抛）以保持崩溃语义。
     */
    @Suppress("TooGenericExceptionCaught")
    inline fun withWriterAsync(
        owner: Writer,
        threadName: String,
        onBusy: () -> Unit,
        crossinline beforeLaunch: () -> Unit = {},
        crossinline block: () -> Unit,
    ): Boolean {
        if (!tryEnter(owner)) {
            onBusy()
            return false
        }
        // 起跑前一步若自己炸了，闸不能留在「已占」态：收回闸再把异常原样抛出。
        runCatching(beforeLaunch).onFailure { release(owner) }.getOrThrow()
        Thread({
            try {
                block()
            } catch (t: Throwable) {
                ModHostLog.e(MOD_RT2_WRITE_GATE_TAG, "后台写相位未捕获异常（thread=$threadName）", t)
                throw t
            } finally {
                release(owner)
            }
        }, threadName).start()
        return true
    }
}

/**
 * 写闸的诊断标签。`@PublishedApi internal`：被公开 `inline` 函数
 * [ModRt2WriteGate.withWriterAsync] 的线程体引用，普通 `private` 会让内联失败。
 */
@PublishedApi
internal const val MOD_RT2_WRITE_GATE_TAG: String = "ModRt2WriteGate"

/**
 * 生产用的进程级单例：`:app` 与 `:mod-runtime` 在同一个 Android 进程、同一个
 * ClassLoader 里，两条入口拿到的是同一个对象。
 *
 * 测试里不要用这个单例（用例之间会串），直接 `ModRt2WriteGate()` 新建。
 */
val RT2_WRITE_GATE: ModRt2WriteGate = ModRt2WriteGate()
