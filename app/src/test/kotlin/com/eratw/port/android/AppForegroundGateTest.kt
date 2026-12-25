package com.eratw.port.android

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 进程级前后台判据（[AppForegroundGate] 与 [ProcessForeground]）真值表。
 *
 * 钉两条不变量：
 * 1. 设置页盖住游戏（MainActivity onStop + SettingsActivity onStart）**不是**退后台 ——
 *    不得触发 `onBackground`、内存前台位保持 true；
 * 2. 所有本应用 Activity 都停了才算退后台；配置变更重建那一跳不算。
 */
class AppForegroundGateTest {

    private class Recorder {
        var foreground = 0
        var background = 0
        val gate = AppForegroundGate(
            onForeground = { foreground += 1 },
            onBackground = { background += 1 },
        )
    }

    @Test
    fun `首个 Activity 进入 started 才算回前台`() {
        val r = Recorder()
        assertEquals(0, r.foreground)
        r.gate.onActivityStarted()
        assertEquals(1, r.foreground)
        assertEquals(0, r.background)
    }

    @Test
    fun `设置页盖住游戏时不写 background`() {
        val r = Recorder()
        r.gate.onActivityStarted() // MainActivity
        r.gate.onActivityStarted() // SettingsActivity 先 started
        r.gate.onActivityStopped(changingConfigurations = false) // MainActivity 随后 stopped
        assertEquals(1, r.foreground)
        assertEquals(0, r.background)
        // 从设置页返回游戏：MainActivity started，SettingsActivity stopped —— 计数仍不跨 0
        r.gate.onActivityStarted()
        r.gate.onActivityStopped(changingConfigurations = false)
        assertEquals(0, r.background)
        // 真正退后台：最后一个 Activity stopped
        r.gate.onActivityStopped(changingConfigurations = false)
        assertEquals(1, r.background)
    }

    @Test
    fun `配置变更重建不算退后台且不重复报前台`() {
        val r = Recorder()
        r.gate.onActivityStarted()
        r.gate.onActivityStopped(changingConfigurations = true)
        assertEquals(0, r.background)
        r.gate.onActivityStarted()
        assertEquals(1, r.foreground)
        assertEquals(0, r.background)
        // 重建后真的退后台：仍能正常报一次
        r.gate.onActivityStopped(changingConfigurations = false)
        assertEquals(1, r.background)
    }

    @Test
    fun `从未 started 时 stopped 不越界`() {
        val r = Recorder()
        r.gate.onActivityStopped(changingConfigurations = false)
        assertEquals(0, r.background)
    }

    @Test
    fun `配置变更后旧实例直接结束仍能报退后台`() {
        val r = Recorder()
        r.gate.onActivityStarted()
        r.gate.onActivityStopped(changingConfigurations = true)
        r.gate.onActivityDestroyed(isFinishing = true)
        assertEquals(1, r.background)
    }

    @Test
    fun `正常 finish 后 onDestroy 不重复报退后台`() {
        val r = Recorder()
        r.gate.onActivityStarted()
        r.gate.onActivityStopped(changingConfigurations = false)
        r.gate.onActivityDestroyed(isFinishing = true)
        assertEquals(1, r.background)
    }

    @Test
    fun `isForeground 内存读数跟随跨边界变化且不受设置页覆盖影响`() {
        val r = Recorder()
        org.junit.Assert.assertFalse(r.gate.isForeground())
        r.gate.onActivityStarted()
        org.junit.Assert.assertTrue(r.gate.isForeground())
        r.gate.onActivityStarted() // 设置页
        r.gate.onActivityStopped(changingConfigurations = false) // MainActivity onStop
        org.junit.Assert.assertTrue(r.gate.isForeground())
        r.gate.onActivityStopped(changingConfigurations = false) // 全部不可见
        org.junit.Assert.assertFalse(r.gate.isForeground())
    }

    @Test
    fun `ProcessForeground 分发先更新内存真值再回调且支持摘除`() {
        val seenDuringCallback = ArrayList<Boolean>()
        val listener = object : ProcessForeground.Listener {
            override fun onForeground() {
                seenDuringCallback.add(ProcessForeground.isForeground)
            }

            override fun onBackground() {
                seenDuringCallback.add(ProcessForeground.isForeground)
            }
        }
        ProcessForeground.addListener(listener)
        try {
            ProcessForeground.dispatchForeground()
            ProcessForeground.dispatchBackground()
            ProcessForeground.removeListener(listener)
            ProcessForeground.dispatchForeground()
            assertEquals(listOf(true, false), seenDuringCallback)
        } finally {
            ProcessForeground.removeListener(listener)
            ProcessForeground.dispatchBackground()
        }
    }

    @Test
    fun `ProcessForeground 单个监听器抛异常不阻断其余监听器`() {
        var called = 0
        val bad = object : ProcessForeground.Listener {
            override fun onForeground() {
                error("boom")
            }

            override fun onBackground() {
                error("boom")
            }
        }
        val good = object : ProcessForeground.Listener {
            override fun onForeground() {
                called += 1
            }

            override fun onBackground() = Unit
        }
        ProcessForeground.addListener(bad)
        ProcessForeground.addListener(good)
        try {
            ProcessForeground.dispatchForeground()
            assertEquals(1, called)
        } finally {
            ProcessForeground.removeListener(bad)
            ProcessForeground.removeListener(good)
            ProcessForeground.dispatchBackground()
        }
    }
}
