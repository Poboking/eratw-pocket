package com.eratw.port.android

import com.kotera.port.core.config.ConfigKey
import com.kotera.port.core.config.ConfigStore
import com.kotera.port.core.config.EmueraConfigWriter
import com.kotera.port.core.config.SettingsModel
import com.kotera.port.core.config.SettingsSetResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 第四阶段：`HotConfigChannel` 热更落地同步回调与认主卸载（Kotlin/Rust 共用通道）。 */
class HotConfigChannelTest {

    private val owner = Any()

    @After
    fun tearDown() {
        HotConfigChannel.uninstall(owner)
    }

    @Test
    fun pushDeliversUppercaseLabelAndValueToListenerAndTarget() {
        val model = SettingsModel()
        val target = ConfigStore()
        val received = ArrayList<List<Pair<String, String>>>()
        HotConfigChannel.install(owner, { target }, { pairs -> received += pairs })

        val spec = model.store.itemOf(ConfigKey.SkipFrame).spec
        assertTrue(model.set(spec.enLabel, 42) is SettingsSetResult.Applied)

        val applied = HotConfigChannel.push(model)
        assertTrue(ConfigKey.SkipFrame in applied)
        assertEquals(1, received.size)
        assertEquals(listOf("SKIP FRAMES" to "42"), received.single())
        assertEquals("42", writtenText(target, ConfigKey.SkipFrame))

        HotConfigChannel.uninstall(Any())
        assertEquals("other owner uninstall must not tear down wiring", 1, received.size)
        model.set(spec.enLabel, 55)
        HotConfigChannel.push(model)
        assertEquals(2, received.size)

        HotConfigChannel.uninstall(owner)
        assertTrue(HotConfigChannel.push(model).isEmpty())
        assertEquals(2, received.size)
    }

    @Test
    fun pushWithDefaultNullListenerKeepsOldBehavior() {
        val model = SettingsModel()
        val target = ConfigStore()
        HotConfigChannel.install(owner, { target })
        val spec = model.store.itemOf(ConfigKey.SkipFrame).spec
        model.set(spec.enLabel, 33)
        val applied = HotConfigChannel.push(model)
        assertTrue(ConfigKey.SkipFrame in applied)
        assertEquals("33", writtenText(target, ConfigKey.SkipFrame))
    }

    private fun writtenText(store: ConfigStore, key: ConfigKey): String =
        EmueraConfigWriter.valueToString(store.itemOf(key))
}
