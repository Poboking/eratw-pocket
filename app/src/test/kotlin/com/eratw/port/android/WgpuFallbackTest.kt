package com.eratw.port.android

import android.content.SharedPreferences
import com.eratw.port.android.render.WgpuFallbackActions
import com.eratw.port.android.render.WgpuFallbackReason
import com.eratw.port.android.render.WgpuFallbackRecord
import com.eratw.port.android.render.WgpuFallbackSequence
import com.eratw.port.android.render.WgpuRenderWatchdog
import com.eratw.port.android.render.WgpuVerdict
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * wgpu 运行时防呆与自动降级的定向单测（CONTRACT-CONVERGE-S4 §2 P4-4 / §5.2）。
 *
 * 钉四类事实：
 * 1. 三条阈值的**边界**（2999/3000/3001 ms、连续 3 次、60 s 窗口 5 次与窗口外不计）；
 * 2. 粘滞与重置（同 versionCode 不再重试、升级后记录失效、偏好表往返与坏值作废）；
 * 3. 降级动作的**顺序**（停表 → 摘 sink → 卸会话 → 还呈现权 → 移除 SurfaceView → 落盘 →
 *    上报）且一次性（第二次不进任何步骤）；
 * 4. 接线哨兵：装配层的 blocked 闸、启动粘滞门禁、`onDestroy` 的「先停泵再 releaseSession」
 *    顺序仍在（`WgpuConsoleMount` / `MainActivity` 是 Android 类型，JVM 直接实例化跑不起来）。
 *
 * 状态机与动作序都是纯 Kotlin（无 `android.*`），所以阈值可以逐毫秒复核；偏好表用内存版
 * [FakeSharedPreferences] 直测 `UiPrefs` 的 internal 注入层（口径同
 * `UpdateModPatchRoundTripTest`，不走 Context）。
 */
class WgpuFallbackTest {

    // ---- 阈值 1：首帧超时 ---------------------------------------------------

    @Test
    fun `首帧2999ms未超时不降级`() {
        val watchdog = WgpuRenderWatchdog()
        watchdog.onAttached(1_000L)

        val verdict = watchdog.onFirstFrameDeadline(1_000L + 2_999L)

        assertEquals(WgpuVerdict.Keep, verdict)
        assertFalse(watchdog.isDegraded)
    }

    @Test
    fun `首帧3000ms边界即降级`() {
        val watchdog = WgpuRenderWatchdog()
        watchdog.onAttached(0L)

        val verdict = watchdog.onFirstFrameDeadline(3_000L)

        assertEquals(WgpuVerdict.Degrade(WgpuFallbackReason.FIRST_FRAME_TIMEOUT), verdict)
        assertTrue(watchdog.isDegraded)
        assertEquals(WgpuFallbackReason.FIRST_FRAME_TIMEOUT, watchdog.reason)
    }

    @Test
    fun `首帧3001ms降级而已见首帧后不再降级`() {
        val late = WgpuRenderWatchdog()
        late.onAttached(500L)
        assertEquals(
            WgpuVerdict.Degrade(WgpuFallbackReason.FIRST_FRAME_TIMEOUT),
            late.onFirstFrameDeadline(500L + 3_001L),
        )

        val healthy = WgpuRenderWatchdog()
        healthy.onAttached(500L)
        // 2999 ms 已有一帧成功：窗口作废，3001 ms 再判也不降。
        healthy.onFrameSubmitted()
        assertEquals(WgpuVerdict.Keep, healthy.onFirstFrameDeadline(500L + 3_001L))
        assertFalse(healthy.isDegraded)
        assertNull(healthy.firstFrameDeadlineMillis())
    }

    // ---- 阈值 2：连续 submit 失败 -------------------------------------------

    @Test
    fun `连续三次submit失败才降级且成功一帧清零`() {
        val watchdog = WgpuRenderWatchdog()
        watchdog.onAttached(0L)

        assertEquals(WgpuVerdict.Keep, watchdog.onSubmitFailed())
        assertEquals(WgpuVerdict.Keep, watchdog.onSubmitFailed())
        assertEquals(2, watchdog.consecutiveSubmitFailures)

        // 中间成功一帧 ⇒ 「连续」断掉，计数归零。
        assertEquals(WgpuVerdict.Keep, watchdog.onFrameSubmitted())
        assertEquals(0, watchdog.consecutiveSubmitFailures)
        assertEquals(WgpuVerdict.Keep, watchdog.onSubmitFailed())
        assertEquals(WgpuVerdict.Keep, watchdog.onSubmitFailed())
        assertFalse(watchdog.isDegraded)

        // 第三次连续失败（同一句柄）⇒ 降级。
        assertEquals(
            WgpuVerdict.Degrade(WgpuFallbackReason.SUBMIT_FAILURES),
            watchdog.onSubmitFailed(),
        )
        assertEquals(WgpuFallbackReason.SUBMIT_FAILURES, watchdog.reason)
    }

    // ---- 阈值 3：60 秒窗口内 5 次 attach 失败 -------------------------------

    @Test
    fun `60秒窗口内五次attach失败降级`() {
        val watchdog = WgpuRenderWatchdog()

        listOf(0L, 10_000L, 20_000L, 30_000L).forEach { at ->
            assertEquals(WgpuVerdict.Keep, watchdog.onAttachFailed(at))
        }
        assertEquals(4, watchdog.attachFailuresInWindow(40_000L))

        assertEquals(
            WgpuVerdict.Degrade(WgpuFallbackReason.ATTACH_FAILURES),
            watchdog.onAttachFailed(40_000L),
        )
        assertTrue(watchdog.isDegraded)
    }

    @Test
    fun `窗口外的attach失败不计入熔断`() {
        val watchdog = WgpuRenderWatchdog()

        // 每次间隔 61 s：任何时刻窗口内都只有它自己那一次，永远攒不到 5 次。
        listOf(0L, 61_000L, 122_000L, 183_000L, 244_000L).forEach { at ->
            assertEquals(WgpuVerdict.Keep, watchdog.onAttachFailed(at))
            assertEquals(1, watchdog.attachFailuresInWindow(at))
        }
        assertFalse(watchdog.isDegraded)
    }

    // ---- 粘滞与升级重置 -----------------------------------------------------

    @Test
    fun `同versionCode内降级记录粘滞`() {
        assertTrue(WgpuRenderWatchdog.isStickyFallback(38L, 38L))
        // 老版本记录 / 无记录 / 非法值都不算粘滞（老记录由装配层清掉后重试一次）。
        assertFalse(WgpuRenderWatchdog.isStickyFallback(37L, 38L))
        assertFalse(WgpuRenderWatchdog.isStickyFallback(null, 38L))
        assertFalse(WgpuRenderWatchdog.isStickyFallback(0L, 0L))
        assertFalse(WgpuRenderWatchdog.isStickyFallback(38L, 0L))
    }

    @Test
    fun `versionCode升级后记录失效并可清除`() {
        val prefs = FakeSharedPreferences()
        UiPrefs.writeWgpuFallback(prefs, WgpuFallbackRecord(38L, WgpuFallbackReason.SUBMIT_FAILURES))

        val record = UiPrefs.readWgpuFallback(prefs)
        assertEquals(WgpuFallbackRecord(38L, WgpuFallbackReason.SUBMIT_FAILURES), record)
        // 升级到 39：记录不再粘滞 ⇒ 允许重试一次；装配层随即清掉它。
        assertFalse(WgpuRenderWatchdog.isStickyFallback(record?.versionCode, 39L))
        UiPrefs.clearWgpuFallback(prefs)
        assertNull(UiPrefs.readWgpuFallback(prefs))
    }

    @Test
    fun `降级记录往返保留原因且坏值整条作废`() {
        val prefs = FakeSharedPreferences()

        WgpuFallbackReason.entries.forEach { reason ->
            UiPrefs.writeWgpuFallback(prefs, WgpuFallbackRecord(38L, reason))
            assertEquals(WgpuFallbackRecord(38L, reason), UiPrefs.readWgpuFallback(prefs))
        }

        // 坏值：段数不对 / 非数字 / 枚举不认识 / 非正 versionCode —— 一律当没记录。
        listOf("38", "38|", "x|SUBMIT_FAILURES", "38|NOT_A_REASON", "0|SUBMIT_FAILURES", "38|SUBMIT_FAILURES|x")
            .forEach { raw ->
                prefs.map[UiPrefs.KEY_WGPU_FALLBACK] = raw
                assertNull("坏值应当作废：$raw", UiPrefs.readWgpuFallback(prefs))
            }
    }

    // ---- 降级动作顺序与一次性 ----------------------------------------------

    @Test
    fun `降级动作顺序固定且只执行一次`() {
        val log = mutableListOf<String>()
        val record = WgpuFallbackRecord(38L, WgpuFallbackReason.FIRST_FRAME_TIMEOUT)
        val sequence = WgpuFallbackSequence(recordingActions(log))

        assertTrue(sequence.degrade(record))
        assertEquals(
            listOf(
                "stopTimers",
                "detachFrameSink",
                "unmountSurface",
                "restoreCanvasPresenting",
                "removeSurfaceView",
                "persistFallback:38|FIRST_FRAME_TIMEOUT",
                "reportFallback:38|FIRST_FRAME_TIMEOUT",
            ),
            log,
        )

        // 第二次不碰任何步骤 —— 「降级后不得自动循环重建」在这里钉死。
        assertFalse(sequence.degrade(WgpuFallbackRecord(38L, WgpuFallbackReason.SUBMIT_FAILURES)))
        assertEquals(7, log.size)
        assertTrue(sequence.isExecuted)
    }

    @Test
    fun `降级后状态机不再给出第二次降级`() {
        val watchdog = WgpuRenderWatchdog()
        watchdog.onAttached(0L)
        assertEquals(
            WgpuVerdict.Degrade(WgpuFallbackReason.FIRST_FRAME_TIMEOUT),
            watchdog.onFirstFrameDeadline(3_000L),
        )

        // 熔断之后任何事件都只是 Keep：不重复降级、也不再有计时器截止时刻。
        assertEquals(WgpuVerdict.Keep, watchdog.onSubmitFailed())
        assertEquals(WgpuVerdict.Keep, watchdog.onAttachFailed(10_000L))
        assertEquals(WgpuVerdict.Keep, watchdog.onAttached(11_000L))
        assertEquals(WgpuVerdict.Keep, watchdog.onFirstFrameDeadline(20_000L))
        assertNull(watchdog.firstFrameDeadlineMillis())
        assertEquals(WgpuFallbackReason.FIRST_FRAME_TIMEOUT, watchdog.reason)
    }

    // ---- 接线哨兵 -----------------------------------------------------------

    @Test
    fun `接线哨兵：blocked闸粘滞门禁与onDestroy顺序`() {
        val mount = sourceOf("render/WgpuConsoleMount.kt")
        // 降级后 mount 恒 false（不再自动重建）。
        assertTrue(mount.contains("if (blocked || frameParent == null) return false"))
        // unmount 与降级共用同一份四步实现（顺序即合同）。
        assertTrue(
            mount.contains(
                """
                actions.stopTimers()
                        actions.detachFrameSink()
                        actions.unmountSurface()
                        actions.restoreCanvasPresenting()
                        actions.removeSurfaceView()
                """.trimIndent(),
            ),
        )
        assertTrue(mount.contains("WgpuFallbackSequence"))

        val activity = sourceOf("MainActivity.kt")
        // 启动粘滞门禁在读偏好之后、构造装配器之前。
        val gateAt = activity.indexOf("WgpuRenderWatchdog.isStickyFallback")
        val constructAt = activity.indexOf("WgpuConsoleMount(")
        assertTrue("粘滞门禁必须存在且在构造装配器之前", gateAt >= 0 && gateAt < constructAt)
        // onDestroy：先停 wgpu 泵（unmount），再 releaseSession。
        assertTrue(
            activity.contains(
                "unmountWgpuPresenter()\n        host = null\n        consoleView.releaseSession()",
            ),
        )

        val prefs = sourceOf("UiPrefs.kt")
        assertTrue(prefs.contains("const val KEY_WGPU_FALLBACK: String = \"wgpu_fallback\""))
    }

    private fun recordingActions(log: MutableList<String>) = object : WgpuFallbackActions {
        override fun stopTimers() {
            log += "stopTimers"
        }

        override fun detachFrameSink() {
            log += "detachFrameSink"
        }

        override fun unmountSurface() {
            log += "unmountSurface"
        }

        override fun restoreCanvasPresenting() {
            log += "restoreCanvasPresenting"
        }

        override fun removeSurfaceView() {
            log += "removeSurfaceView"
        }

        override fun persistFallback(record: WgpuFallbackRecord) {
            log += "persistFallback:${record.versionCode}|${record.reason.name}"
        }

        override fun reportFallback(record: WgpuFallbackRecord) {
            log += "reportFallback:${record.versionCode}|${record.reason.name}"
        }
    }

    private fun sourceOf(relative: String): String {
        val candidates = listOf(
            File("src/main/kotlin/com/eratw/port/android/$relative"),
            File("../app/src/main/kotlin/com/eratw/port/android/$relative"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到 $relative（试过 ${candidates.joinToString { it.path }}）")
        return file.readText(Charsets.UTF_8).replace("\r\n", "\n")
    }

    /** 内存版 SharedPreferences：apply()/commit() 同步落进 map，键值可在测试里直接断言。 */
    private class FakeSharedPreferences : SharedPreferences {
        val map = HashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = map

        override fun getString(key: String?, defValue: String?): String? =
            map[key] as? String ?: defValue

        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            @Suppress("UNCHECKED_CAST")
            return map[key] as? MutableSet<String> ?: defValues
        }

        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue

        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            map[key] as? Boolean ?: defValue

        override fun contains(key: String?): Boolean = map.containsKey(key)

        override fun edit(): SharedPreferences.Editor = Editor()

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        private inner class Editor : SharedPreferences.Editor {
            private val pending = HashMap<String?, Any?>()
            private val removals = HashSet<String?>()

            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                pending[key] = value
                return this
            }

            override fun putStringSet(
                key: String?,
                values: MutableSet<String>?,
            ): SharedPreferences.Editor {
                pending[key] = values
                return this
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                pending[key] = value
                return this
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                pending[key] = value
                return this
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                pending[key] = value
                return this
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                pending[key] = value
                return this
            }

            override fun remove(key: String?): SharedPreferences.Editor {
                removals.add(key)
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                pending.clear()
                removals.addAll(map.keys)
                return this
            }

            override fun apply() {
                commit()
            }

            override fun commit(): Boolean {
                removals.forEach { map.remove(it) }
                pending.forEach { (k, v) -> if (k != null) map[k] = v }
                return true
            }
        }
    }
}
