package com.eratw.port.android

import android.content.SharedPreferences
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR-013 S8 总闸翻闸（2026-12-01 主人裁定：缺省 `false` → `true`）的专用哨兵。
 *
 * 与 [ModDexGateTest] 的分工：那边钉判定面（ABI/compat/信任）与总闸读写层的通用语义，本类只钉
 * **翻闸这件事本身** —— 删掉任一条即说明有人把缺省拨回去了，或把两个键串了。
 *
 * 1. 缺省值 = true：常量就是出厂行为，翻闸不许只改注释；
 * 2. 空偏好表下读回 true：`dexLoaderEnabled()` 的纯函数内核 [UiPrefs.readModDexLoader] 直测；
 *    JVM 单测实例化不了 Context，公开入口的「只做接线」另以源码形状钉住；
 * 3. 显式关闭仍生效：玩家关掉后读回 false —— 翻闸不等于拿掉玩家手里的关机按钮；
 * 4. 键名仍是 `"mod.dex.loader"`，且与 `"mod_runtime"` 互不串（两个闸分开拨）。
 */
class ModDexGateFlipTest {

    @Test
    fun `翻闸后缺省值是开`() {
        assertTrue(
            "2026-12-01 主人裁定翻闸：DEFAULT_MOD_DEX_LOADER 必须为 true",
            UiPrefs.DEFAULT_MOD_DEX_LOADER,
        )
    }

    @Test
    fun `空偏好表下读回为开且公开入口只做接线`() {
        val sp = FakeSharedPreferences()

        assertTrue("从来没写过 ⇒ 开（出厂行为）", UiPrefs.readModDexLoader(sp))
        assertFalse(
            "读缺省不许顺手落盘：空表里不许凭空出现键",
            sp.map.containsKey(UiPrefs.KEY_MOD_DEX_LOADER),
        )

        val source = sourceOf("UiPrefs.kt")
        assertTrue(
            "公开入口必须仍经 prefs + readModDexLoader 单路（不许在 Context 版里另判缺省）",
            source.contains(
                "fun modDexLoaderEnabled(context: Context): Boolean = readModDexLoader(prefs(context))",
            ),
        )
        assertTrue(
            "读回必须取 KEY_MOD_DEX_LOADER + DEFAULT_MOD_DEX_LOADER，不许内联布尔字面量",
            source.contains("sp.getBoolean(KEY_MOD_DEX_LOADER, DEFAULT_MOD_DEX_LOADER)"),
        )
    }

    @Test
    fun `显式关闭仍生效`() {
        val sp = FakeSharedPreferences()
        sp.edit().putBoolean(UiPrefs.KEY_MOD_DEX_LOADER, false).apply()

        assertFalse("玩家显式关掉后必须读回 false", UiPrefs.readModDexLoader(sp))
        assertEquals("盘上真的落了这个键", false, sp.map[UiPrefs.KEY_MOD_DEX_LOADER])
    }

    @Test
    fun `键名仍是mod_dex_loader且与mod_runtime互不串`() {
        assertEquals("mod.dex.loader", UiPrefs.KEY_MOD_DEX_LOADER)
        assertEquals("两个闸的缺省同向，但键必须分开", true, UiPrefs.DEFAULT_MOD_RUNTIME)

        val sp = FakeSharedPreferences()
        UiPrefs.writeModDexLoader(sp, false)
        assertTrue("拨 dex 闸不许动 mod_runtime", UiPrefs.readModRuntime(sp))
        assertFalse("mod_runtime 键不许被写出来", sp.map.containsKey(KEY_MOD_RUNTIME))

        UiPrefs.writeModRuntime(sp, false)
        assertFalse("拨 mod_runtime 不许串回 dex 闸", UiPrefs.readModDexLoader(sp))
        assertFalse("dex 闸自己的键不许被改", sp.map[UiPrefs.KEY_MOD_DEX_LOADER] as Boolean)
    }

    /** 与 [ModDexLoaderSwitchWireTest] 同款：从测试工作目录回溯 app 源码树。 */
    private fun sourceOf(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/com/eratw/port/android/$name"),
            File("../app/src/main/kotlin/com/eratw/port/android/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到 $name（试了 ${candidates.joinToString { it.path }}）")
        return file.readText(Charsets.UTF_8).replace("\r\n", "\n")
    }

    /** 与 [ModDexGateTest] / [ModDexLoaderSwitchWireTest] 同款的真落盘偏好桩。 */
    private class FakeSharedPreferences : SharedPreferences {
        val map = HashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = map

        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue

        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues

        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue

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

    private companion object {
        private const val KEY_MOD_RUNTIME = "mod_runtime"
    }
}
