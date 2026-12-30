package com.eratw.port.android

import android.content.SharedPreferences
import com.kotera.port.core.update.Artifact
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 官方 mod 修复补丁通道的**成单跨意图/跨冷启往返**定向单测（PATCH-AUTO 收口）。
 *
 * 为什么要这一笔：补丁成单 [DownloadJob.modPatch] 带清单条目（包 ID + 单调版本号 + 产物三件套），
 * 而下载服务经 Intent 把成单交给自己启动的前台服务；旧实现只序列化产物三件套/通道/版本，
 * 条目没跟着过意图 —— 服务侧重建的单子 `modPatch` 恒 null，下载完成后走到应用支被
 * 「缺条目读数，跳过应用」整段跳过：补丁下得到、装不上，单调账也不记，下一拍重下。
 *
 * 本测试钉三件事：
 * 1. 纯还原函数 [UpdateDownloadService.modPatchEntry] 的 fail-closed 闸：包 ID 形状/版本号非正/
 *    非补丁通道都还原不出条目；
 * 2. 失败单落盘（[UiPrefs.readFailedDownload] / [UiPrefs.writeFailedDownload]）带上补丁条目，
 *    缺条目或坏形状的补丁残单整单作废；
 * 3. 源码哨兵：start / retryIntent 把两条补丁专用 extras 写进下载意图，jobFrom 按同名键读回。
 *
 * 口径同 `UiPrefsRolloutTest`（已删）：注入内存版 SharedPreferences 桩，直测 internal 层，
 * 不走 Context 与 Android 实现，纯 JVM 可跑。
 */
class UpdateModPatchRoundTripTest {

    private val artifact = Artifact("modpatch-builtin.chara_list-1.zip", 24_000_000L, "0".repeat(64))

    @Test
    fun `有效补丁条目还原保留包ID与版本号`() {
        val entry = UpdateDownloadService.modPatchEntry(
            kind = UpdateDownloadKind.ModPatch,
            pkg = "builtin.chara_list",
            version = 7L,
            artifact = artifact,
        )
        assertEquals("builtin.chara_list", entry?.packageId)
        assertEquals(7L, entry?.version)
        assertEquals(artifact, entry?.artifact)
    }

    @Test
    fun `空包ID补丁条目作废`() {
        assertNull(
            UpdateDownloadService.modPatchEntry(
                UpdateDownloadKind.ModPatch, "  ", 7L, artifact,
            ),
        )
    }

    @Test
    fun `形状非法包ID补丁条目作废`() {
        assertNull(
            UpdateDownloadService.modPatchEntry(
                UpdateDownloadKind.ModPatch, "evil/../mod", 7L, artifact,
            ),
        )
    }

    @Test
    fun `版本号非正补丁条目作废`() {
        assertNull(
            UpdateDownloadService.modPatchEntry(
                UpdateDownloadKind.ModPatch, "builtin.chara_list", 0L, artifact,
            ),
        )
        assertNull(
            UpdateDownloadService.modPatchEntry(
                UpdateDownloadKind.ModPatch, "builtin.chara_list", -3L, artifact,
            ),
        )
    }

    @Test
    fun `非补丁通道恒不还原条目`() {
        assertNull(
            UpdateDownloadService.modPatchEntry(
                UpdateDownloadKind.Assets, "builtin.chara_list", 7L, artifact,
            ),
        )
        assertNull(
            UpdateDownloadService.modPatchEntry(
                UpdateDownloadKind.Apk, "builtin.chara_list", 7L, artifact,
            ),
        )
    }

    @Test
    fun `失败单落盘还原保留补丁条目`() {
        val prefs = FakeSharedPreferences()
        UiPrefs.writeFailedDownload(
            prefs,
            FailedDownloadRecord(
                fileName = artifact.fileName,
                sizeBytes = artifact.sizeBytes,
                sha256Hex = artifact.sha256Hex,
                kind = UpdateDownloadKind.ModPatch,
                assetsVersion = 0L,
                modPackageId = "builtin.chara_list",
                modPatchVersion = 7L,
            ),
        )
        val record = UiPrefs.readFailedDownload(prefs)
        assertEquals("builtin.chara_list", record?.modPackageId)
        assertEquals(7L, record?.modPatchVersion)
    }

    @Test
    fun `缺补丁条目的补丁残单整单作废`() {
        val prefs = FakeSharedPreferences()
        UiPrefs.writeFailedDownload(
            prefs,
            FailedDownloadRecord(
                fileName = artifact.fileName,
                sizeBytes = artifact.sizeBytes,
                sha256Hex = artifact.sha256Hex,
                kind = UpdateDownloadKind.ModPatch,
                assetsVersion = 0L,
                modPackageId = null,
                modPatchVersion = 0L,
            ),
        )
        assertNull(UiPrefs.readFailedDownload(prefs))
    }

    @Test
    fun `数据包失败单不带补丁条目还原为空条目`() {
        val prefs = FakeSharedPreferences()
        UiPrefs.writeFailedDownload(
            prefs,
            FailedDownloadRecord(
                fileName = "assets-full-1.zip",
                sizeBytes = 12L,
                sha256Hex = "f".repeat(64),
                kind = UpdateDownloadKind.Assets,
                assetsVersion = 3L,
            ),
        )
        val record = UiPrefs.readFailedDownload(prefs)
        assertEquals(UpdateDownloadKind.Assets, record?.kind)
        assertNull(record?.modPackageId)
        assertEquals(0L, record?.modPatchVersion)
    }

    @Test
    fun `意图两侧接线补丁专用extras都在`() {
        val source = sourceOf("UpdateDownloadService.kt")
        // 写出侧：start / retryIntent 经同源 applyDownloadExtras 带上包 ID 与版本号。
        assertTrue(source.contains("EXTRA_MOD_PKG") && source.contains("EXTRA_MOD_VERSION"))
        assertTrue(source.contains("putExtra(EXTRA_MOD_PKG, entry.packageId)"))
        assertTrue(source.contains("putExtra(EXTRA_MOD_VERSION, entry.version)"))
        // 读回侧：jobFrom 按同名键还原，缺条目补丁单整单作废。
        assertTrue(source.contains("getStringExtra(EXTRA_MOD_PKG)"))
        assertTrue(source.contains("getLongExtra(EXTRA_MOD_VERSION, 0L)"))
        assertTrue(source.contains("kind == UpdateDownloadKind.ModPatch && modPatch == null"))
    }

    private fun sourceOf(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/com/eratw/port/android/$name"),
            File("../app/src/main/kotlin/com/eratw/port/android/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到 $name（试过 ${candidates.joinToString { it.path }}）")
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
