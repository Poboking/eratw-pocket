package com.eratw.port.android

import android.os.FileObserver
import android.os.SystemClock
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 盘面热更新（MODHOT-1）的**装配层**：盯 `mods/rt2/`，静默窗后自动把「已装载的包换过盘面」
 * 翻译成一条既有热变更请求（[ModHotChangeRequests.Request.Update]）。
 *
 * ## 它补的是哪一段
 *
 * 现有热换装链（[HotChangePipeline] + [GameHost.drainHotChangeRequests]）只由**动作**触发：
 * 市场启用 / 更新 / 卸载、设置页换版本。作者用 adb / 文件管理器把 `<pkg>.erbm` 拷进
 * `mods/rt2/` 时没有动作方，必须杀进程重进 —— 这就是本类要消的摩擦。
 *
 * ## 三条纪律（与既有队列/管线同一套，不另立）
 *
 * - **只入队，不重建**：本类不碰 VM、不读 `GameSession`、不装链；它只调
 *   [ModHotChangeRequests.submit]。重建仍在页边界、仍走后台管线、仍守尾段帧与声明面闸。
 * - **只认「已装载」的包**：盘面新增的包没有运行期实例，热追加要给 `Add`（两件产物 +
 *   启用状态），归导入链/市场链负责；本类只处理换版本（盘面已在该包里跑着）。
 * - **指纹去重**：请求带盘面指纹（[ModDiskFingerprint]）；市场更新链自己写盘并自提交
 *   `Update`，随后到达的盘面事件指纹必然相同，由 [ModHotChangeRequests] 的 `applied`
 *   读数直接拒收 —— 一次更新只重建一次。
 *
 * ## 开关
 *
 * 缺省只在 debuggable 构建里开（[GameHost] 判定），release 需要工作目录里有
 * `mod-watch.on` 标记文件（与本仓 `flat-statements.on` 同一族的口子）。理由：玩家侧盘面
 * 变更的合法入口是市场/导入链（那条已经热生效），常驻观察者只对作者有收益，不值得让每个
 * 玩家进程多背一个 inotify 与一条轮询线程。
 *
 * 线程口径：[start]/[close] 在 UI 线程；`onEvent` 在 `FileObserver` 回调线程（只写
 * [ModDirChangeTracker]）；轮询在自有 daemon 线程；[ModHotChangeRequests] 本身并发安全。
 */
internal class ModDirWatch(
    private val rt2Dir: File,
    private val isEnabled: () -> Boolean,
    private val isLoadedPackage: (String) -> Boolean,
    private val submit: (ModHotChangeRequests.Request.Update) -> Boolean,
    private val logSink: (String) -> Unit,
    windowMs: Long = ModDirChangeTracker.DEFAULT_WINDOW_MS,
) {

    private val tracker = ModDirChangeTracker(windowMs)
    private val running = AtomicBoolean(false)

    private var worker: Thread? = null

    /** 非递归：全部包成员（manifest / 容器 / 覆盖侧车 / 设置 / 资源目录）都直挂在 `mods/rt2/`。 */
    private val observer = object : FileObserver(rt2Dir.absolutePath, MASK) {
        override fun onEvent(event: Int, path: String?) {
            if (!running.get()) return
            val packageId = tracker.onEvent(path, SystemClock.elapsedRealtime()) ?: return
            logSink("mod.watch event=$event pkg=$packageId")
        }
    }

    /** 幂等启动；目录不存在（无 mod）时不建线程。 */
    fun start() {
        if (!rt2Dir.isDirectory) return
        if (!running.compareAndSet(false, true)) return
        runCatching { observer.startWatching() }
            .onFailure { logSink("mod.watch observer failed: ${it.message}") }
        worker = Thread(::loop, THREAD_NAME).apply {
            isDaemon = true
            start()
        }
        logSink("mod.watch started dir=${rt2Dir.absolutePath}")
    }

    /** 幂等收口：观察者、轮询线程、在窗事件一并清。 */
    fun close() {
        if (!running.compareAndSet(true, false)) return
        runCatching { observer.stopWatching() }
        worker?.interrupt()
        worker = null
        tracker.clear()
        logSink("mod.watch stopped")
    }

    /** 一轮落定判定（单测不覆盖：依赖 `SystemClock`；判定本身在 [ModDirChangeTracker]）。 */
    internal fun pollOnce() {
        if (!isEnabled()) {
            tracker.clear()
            return
        }
        val now = SystemClock.elapsedRealtime()
        for (packageId in tracker.drain(now)) {
            val skipReason = when {
                !isLoadedPackage(packageId) -> "not-loaded"
                !ModDiskFingerprint.isComplete(rt2Dir, packageId) -> "incomplete"
                else -> null
            }
            if (skipReason != null) {
                logSink("mod.watch skip pkg=$packageId reason=$skipReason")
                continue
            }
            val accepted = submit(
                ModHotChangeRequests.Request.Update(
                    packageId = packageId,
                    fingerprint = ModDiskFingerprint.of(rt2Dir, packageId),
                ),
            )
            logSink("mod.watch submit pkg=$packageId accepted=$accepted")
        }
    }

    private fun loop() {
        while (running.get()) {
            try {
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (_: InterruptedException) {
                return
            }
            runCatching { pollOnce() }
                .onFailure { logSink("mod.watch poll failed: ${it.message ?: it.javaClass.simpleName}") }
        }
    }

    private companion object {
        const val THREAD_NAME = "mod-dir-watch"

        /** 轮询间隔：静默窗 900 ms 之下的采样粒度（延迟上限 ≈ 窗 + 一拍）。 */
        const val POLL_INTERVAL_MS = 250L

        const val MASK = FileObserver.CREATE or
            FileObserver.DELETE or
            FileObserver.MODIFY or
            FileObserver.MOVED_FROM or
            FileObserver.MOVED_TO or
            FileObserver.CLOSE_WRITE or
            FileObserver.ATTRIB
    }
}
