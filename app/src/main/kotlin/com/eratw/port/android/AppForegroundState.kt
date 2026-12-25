package com.eratw.port.android

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 进程级「应用是否在前台」判据：只有**所有本应用 Activity 都停了**才算真的退到后台。
 *
 * ## 为什么前后台必须按进程级计数
 *
 * 设置页（[SettingsActivity]）是盖在游戏上的不透明全屏 Activity，它盖上来时 [MainActivity]
 * 正常走 `onPause → onStop`。任何按单个 Activity 的 onStop 推导「应用已退后台 / 已死亡」的逻辑，
 * 都会在玩家打开设置页时误判（历史上的 `state.txt` 写成 `background`、音频焦点与内存预算错档）。
 *
 * 判据 = **started Activity 计数**：应用可见时至少一个本应用 Activity 处于 started；
 * 计数 0→1 报 [AppForegroundGate.onForeground]，1→0（非配置变更）报 [AppForegroundGate.onBackground]。
 * 本类不往磁盘写任何生命周期状态；只通过回调通知消费者（后台票据兜底位、`ProcessForeground`）。
 *
 * 纯计数、无 Android 依赖，`:app` 的 JVM 单测直接钉（[AppForegroundGateTest]）。
 */
internal class AppForegroundGate(
    private val onForeground: () -> Unit,
    private val onBackground: () -> Unit,
) {

    /** 当前处于 started 态的本应用 Activity 数。 */
    private var started = 0

    /** 已向调用方报过「在前台」（只有跨越前后台边界才回调，配置变更重建不重复报）。 */
    @Volatile
    private var foreground = false

    /** 只读当前前后台位（供诊断与后台预算判据读，不写盘）。 */
    fun isForeground(): Boolean = foreground

    /** 任一 Activity 进入 started：首个进入 = 应用回前台。 */
    fun onActivityStarted() {
        started += 1
        if (!foreground) {
            foreground = true
            onForeground()
        }
    }

    /**
     * 任一 Activity 离开 started：最后一个离开 = 应用退后台。
     *
     * @param changingConfigurations 该 Activity 是否因配置变更重建（重建不算退后台）
     */
    fun onActivityStopped(changingConfigurations: Boolean) {
        if (started <= 0) return
        started -= 1
        if (started == 0 && !changingConfigurations && foreground) {
            foreground = false
            onBackground()
        }
    }

    /**
     * 任一 Activity 销毁：补 [onActivityStopped] 漏掉的「配置变更 + 直接结束」组合。
     *
     * 配置变更那一跳 `onStop(changingConfigurations=true)` 按约定不报后台；若旧实例随后
     * 直接 finish（不再重建），计数已到 0 而 `foreground` 还停在 true —— 应用其实已经
     * 离开前台，不补这一发进程后台位就会卡在 true。
     */
    fun onActivityDestroyed(isFinishing: Boolean) {
        if (!isFinishing || started > 0 || !foreground) return
        foreground = false
        onBackground()
    }
}

/**
 * 进程级前后台真源与监听器分发（纯 JVM，单测直接钉）。
 *
 * [isForeground] 由 [AppForegroundGate] 的跨边界回调更新；`GameHost`（内存预算 `isBackground`、
 * 真退后台 30s 冻结与 `reclaimForBackgroundFootprint`）通过 [Listener] 订阅，设置页覆盖游戏
 * 时不会收到 `onBackground`。[dispatchBackground] / [dispatchForeground] 先把 [isForeground]
 * 翻到新值再回调监听器，保证监听器内读到的前台位与本次事件一致。
 */
internal object ProcessForeground {

    interface Listener {
        fun onForeground()
        fun onBackground()
    }

    @Volatile
    var isForeground: Boolean = false
        private set

    private val listeners = CopyOnWriteArrayList<Listener>()

    fun addListener(listener: Listener) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun dispatchForeground() {
        isForeground = true
        listeners.forEach { listener -> runCatching { listener.onForeground() } }
    }

    fun dispatchBackground() {
        isForeground = false
        listeners.forEach { listener -> runCatching { listener.onBackground() } }
    }
}

/**
 * [AppForegroundGate] 到 `Application.ActivityLifecycleCallbacks` 的薄转接：只数
 * `onActivityStarted` / `onActivityStopped` / `onActivityDestroyed` 三拍。
 */
internal class AppForegroundCallbacks(
    private val gate: AppForegroundGate,
) : Application.ActivityLifecycleCallbacks {

    override fun onActivityStarted(activity: Activity) = gate.onActivityStarted()

    override fun onActivityStopped(activity: Activity) =
        gate.onActivityStopped(activity.isChangingConfigurations)

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityResumed(activity: Activity) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) =
        gate.onActivityDestroyed(activity.isFinishing)
}
