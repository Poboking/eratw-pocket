package com.eratw.port.android

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 声明式渲染「逐包关闭名册」的偏好钉子（RENDER-OPEN，2026-11-29）。
 *
 * ## 钉住的是什么
 * 名册是**收窄授权**用的开关：缺省空集 = 全部已接管包都开；写进去的包回落到自己的绘制路径。
 * 所以读数方向与总闸相反 —— 总闸读坏按关（整条通道不建），名册读坏按**空集**（一个都不关）：
 * 脏写不该让某个包永久消失，也不该因为一次读坏把玩家关掉的包又打开。两条方向都在这份测试里。
 *
 * 口径照 CommandEndWaitPrefTest：注入内存版 SharedPreferences 直测 internal 层，公开函数只是
 * prefs(context) 的一行接线（本机单测无 Robolectric，Context 造不出来）。
 *
 * 与既有桩的差别：这里 getStringSet 会**真的抛** ClassCastException —— 真机
 * SharedPreferencesImpl 就是这么干的（存成 String 再当 StringSet 读），既有桩直接返回缺省值，
 * 测不出 fail-safe 到底兜没兜。
 */
class RenderOpenPrefsTest {

    private class FakeSharedPreferences : SharedPreferences {
        val map = HashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = map

        override fun getString(key: String?, defValue: String?): String? =
            map[key] as? String ?: defValue

        /** 与真机同口径：键在而值不是集合时抛 ClassCastException。 */
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            when (val raw = map[key]) {
                null -> defValues
                is Set<*> -> raw.map { it.toString() }.toMutableSet()
                else -> throw ClassCastException("名册存的不是字符串集合")
            }

        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            map[key] as? Boolean ?: defValue

        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = FakeEditor()

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        private inner class FakeEditor : SharedPreferences.Editor {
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
                removals.clear()
                map.clear()
                return this
            }

            override fun commit(): Boolean {
                flush()
                return true
            }

            override fun apply() = flush()

            private fun flush() {
                for (k in removals) if (k != null) map.remove(k)
                for ((k, v) in pending) if (k != null) map[k] = v
                pending.clear()
                removals.clear()
            }
        }
    }

    private val key = "render_open_disabled_pkgs"

    @Test
    fun `缺省是空集 等于全部已接管包都开`() {
        val sp = FakeSharedPreferences()
        assertTrue(UiPrefs.readRenderOpenDisabledPackages(sp).isEmpty())
        assertFalse(sp.map.containsKey(key))
    }

    @Test
    fun `关掉两个包后读回 且按包名升序`() {
        val sp = FakeSharedPreferences()
        UiPrefs.setRenderOpenPackageEnabled(sp, "com.example.b", false)
        UiPrefs.setRenderOpenPackageEnabled(sp, "com.example.a", false)
        val read = UiPrefs.readRenderOpenDisabledPackages(sp)
        assertEquals(setOf("com.example.a", "com.example.b"), read)
        assertEquals(
            "落盘顺序稳定（升序），两台设备文件字节可对拍",
            listOf("com.example.a", "com.example.b"),
            read.toList(),
        )
    }

    @Test
    fun `重新打开某个包会把它从名册里摘掉`() {
        val sp = FakeSharedPreferences()
        UiPrefs.setRenderOpenPackageEnabled(sp, "a", false)
        UiPrefs.setRenderOpenPackageEnabled(sp, "b", false)
        UiPrefs.setRenderOpenPackageEnabled(sp, "a", true)
        assertEquals(setOf("b"), UiPrefs.readRenderOpenDisabledPackages(sp))
    }

    @Test
    fun `键名逐字是 render_open_disabled_pkgs`() {
        val sp = FakeSharedPreferences()
        UiPrefs.setRenderOpenPackageEnabled(sp, "a", false)
        assertEquals(setOf(key), sp.map.keys)
    }

    @Test
    fun `名册读坏时 fail-safe 回空集而不是炸`() {
        val sp = FakeSharedPreferences()
        sp.map[key] = "一个不是集合的脏值"
        assertTrue("读坏按「一个都不关」处理", UiPrefs.readRenderOpenDisabledPackages(sp).isEmpty())
        UiPrefs.setRenderOpenPackageEnabled(sp, "a", false)
        assertEquals("写回会把脏值覆盖成真正的集合", setOf("a"), UiPrefs.readRenderOpenDisabledPackages(sp))
    }

    @Test
    fun `脏值统一 trim 去空去重`() {
        val sp = FakeSharedPreferences()
        sp.map[key] = mutableSetOf(" b ", "", "   ", "a", "a ")
        assertEquals(setOf("a", "b"), UiPrefs.readRenderOpenDisabledPackages(sp))
    }

    @Test
    fun `空白包名是空操作 不落盘`() {
        val sp = FakeSharedPreferences()
        UiPrefs.setRenderOpenPackageEnabled(sp, "   ", false)
        assertFalse(sp.map.containsKey(key))
        UiPrefs.setRenderOpenPackageEnabled(sp, "", true)
        assertFalse(sp.map.containsKey(key))
    }

    @Test
    fun `名册没变时不重复写`() {
        val sp = FakeSharedPreferences()
        UiPrefs.setRenderOpenPackageEnabled(sp, "a", false)
        val before = sp.map[key]
        UiPrefs.setRenderOpenPackageEnabled(sp, "a", false)
        assertEquals("同档重复拨不产生新写", before, sp.map[key])
        assertEquals(setOf("a"), UiPrefs.readRenderOpenDisabledPackages(sp))
    }

    @Test
    fun `写名册不动既有偏好`() {
        val sp = FakeSharedPreferences()
        sp.map["font_columns"] = 90
        sp.map["screen_fit"] = false
        sp.map["hybrid_ui_enabled"] = true
        val before = HashMap(sp.map)

        UiPrefs.setRenderOpenPackageEnabled(sp, "a", false)
        assertEquals("既有键一字不变", before, sp.map - key)
        assertEquals(setOf("a"), UiPrefs.readRenderOpenDisabledPackages(sp))
        assertEquals(true, sp.map["hybrid_ui_enabled"])
        assertEquals(90, sp.map["font_columns"])
    }

    @Test
    fun `恢复默认设置的整表 clear 把名册带回全开`() {
        val sp = FakeSharedPreferences()
        UiPrefs.setRenderOpenPackageEnabled(sp, "a", false)
        UiPrefs.setRenderOpenPackageEnabled(sp, "b", false)
        assertEquals(2, UiPrefs.readRenderOpenDisabledPackages(sp).size)

        UiPrefs.resetAll(sp)
        assertTrue("clear 后名册必须回缺省空集（全开）", UiPrefs.readRenderOpenDisabledPackages(sp).isEmpty())
    }
}
