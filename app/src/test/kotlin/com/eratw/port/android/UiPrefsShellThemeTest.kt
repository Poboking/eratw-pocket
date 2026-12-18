package com.eratw.port.android

import android.content.SharedPreferences
import com.eratw.port.android.ui.design.ShellThemeId
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `UiPrefs` 壳层主题键（`shell_theme`）的读写与回落。
 *
 * 只测 internal 注入层（内存 SharedPreferences 桩，口径同 `UiPrefsRolloutTest` 已删/`WgpuFallbackTest`）：
 * - 缺省 = CLASSIC；
 * - 三档往返保留；
 * - 坏值 / 空串 / 未知名一律回落 CLASSIC，不抛。
 */
class UiPrefsShellThemeTest {

    @Test
    fun missingKeyDefaultsToClassic() {
        val prefs = FakeSharedPreferences()
        assertEquals(ShellThemeId.CLASSIC, UiPrefs.readShellTheme(prefs))
    }

    @Test
    fun writeThenReadRoundTripsAllThree() {
        val prefs = FakeSharedPreferences()
        ShellThemeId.entries.forEach { id ->
            UiPrefs.writeShellTheme(prefs, id)
            assertEquals(id, UiPrefs.readShellTheme(prefs))
        }
        // 落盘值与枚举名同源。
        assertEquals(
            ShellThemeId.TOUHOU.name,
            prefs.map[UiPrefs.KEY_SHELL_THEME],
        )
    }

    @Test
    fun malformedStoredValueFallsBackToClassic() {
        listOf(null, "", "  ", "not-a-theme", "TOUHOU_OLD", "classic-modern").forEach { raw ->
            val prefs = FakeSharedPreferences()
            if (raw != null) prefs.map[UiPrefs.KEY_SHELL_THEME] = raw
            assertEquals(
                "坏值应回落 CLASSIC：$raw",
                ShellThemeId.CLASSIC,
                UiPrefs.readShellTheme(prefs),
            )
        }
        // 大小写/引号/空白按 shellThemeIdOf 归一（与 mod 声明同一条翻译点）。
        val prefs = FakeSharedPreferences()
        prefs.map[UiPrefs.KEY_SHELL_THEME] = " \"ToUhOu\" "
        assertEquals(ShellThemeId.TOUHOU, UiPrefs.readShellTheme(prefs))
    }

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
