package com.eratw.port.android

import com.eratw.port.core.plugin.AiChatConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 傻瓜化配置面的纯 JVM 契约（无 Android / 无 Compose）：
 *
 * 1. [AiChatPresets.match] 的选中态回显 —— UI 靠它决定哪个 chip 亮；
 * 2. [AiChatPresets] 预填值的形状（自定义档必须全空，否则会覆盖玩家手填内容）；
 * 3. [AiChatRuntimeConfig] 的发布/读取（热生效的存储层）。
 */
class AiChatPresetsTest {

    @Test
    fun `预设端点回显选中态 忽略大小写与首尾空白`() {
        assertEquals(AiChatPresets.DEEPSEEK, AiChatPresets.match(AiChatPresets.DEEPSEEK.endpoint))
        assertEquals(
            AiChatPresets.OPENAI,
            AiChatPresets.match("  " + AiChatPresets.OPENAI.endpoint.uppercase() + " "),
        )
    }

    @Test
    fun `空端点与未知端点落自定义档`() {
        assertEquals(AiChatPresets.CUSTOM, AiChatPresets.match(""))
        assertEquals(AiChatPresets.CUSTOM, AiChatPresets.match("   "))
        assertEquals(AiChatPresets.CUSTOM, AiChatPresets.match("https://my-own.example/v1/chat/completions"))
    }

    @Test
    fun `自定义档不预填任何值 预设有完整端点与模型`() {
        assertTrue(AiChatPresets.CUSTOM.custom)
        assertTrue(AiChatPresets.CUSTOM.endpoint.isEmpty())
        assertTrue(AiChatPresets.CUSTOM.model.isEmpty())
        AiChatPresets.ALL.filter { !it.custom }.forEach { preset ->
            assertTrue("${preset.id} 端点必须是 https", preset.endpoint.startsWith("https://"))
            assertTrue("${preset.id} 模型名不得为空", preset.model.isNotBlank())
            assertTrue("${preset.id} 品牌名不得为空", preset.label.isNotBlank())
        }
        assertEquals("自定义档必须排最后", AiChatPresets.CUSTOM, AiChatPresets.ALL.last())
    }

    @Test
    fun `运行期快照发布后立即读到新值`() {
        val first = AiChatConfig("https://a.example/v1", "sk-a", "m-a")
        AiChatRuntimeConfig.publish(first)
        assertEquals(first, AiChatRuntimeConfig.current())

        val second = AiChatConfig("https://b.example/v1", "sk-b", "m-b")
        AiChatRuntimeConfig.publish(second)
        assertEquals("热生效：下一次读取必须是新配置", second, AiChatRuntimeConfig.current())
        assertFalse(AiChatRuntimeConfig.current().endpoint.contains("a.example"))

        // 复位，避免影响同 JVM 里其它用例（全局 object）。
        AiChatRuntimeConfig.publish(AiChatConfig.EMPTY)
    }
}
