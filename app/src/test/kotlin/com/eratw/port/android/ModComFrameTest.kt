package com.eratw.port.android

import com.kotera.port.core.diag.RuntimeDiagnostics
import com.kotera.port.core.mod.InteractionApiAdapter
import com.kotera.port.core.mod.InteractionPipeline
import com.kotera.port.core.mod.ModDeclarationAdapter
import com.kotera.port.core.patch.DeclarationRegistry
import com.kotera.port.modapi.InteractionContext
import com.kotera.port.modapi.InteractionHookContext
import com.kotera.port.modapi.InteractionHookDecl
import com.kotera.port.modapi.InteractionPhase
import com.kotera.port.modapi.InteractionResult
import com.kotera.port.modapi.ModManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M4 COM 级交互触发（FAMILY-READY 批次 3）：`@USERCOM` 入口 → 交互管线。
 *
 * 钉四件事：① COM 触发键集归一命中（USERCOM / usercom 同键）；② runComFrame 有 handler
 * 时真触发、id = host.com 且 witness metadata 原样透传；③ 无 handler 零成本旁路
 * （contextProvider 不被调用）；④ handler 异常隔离不抛回调用点。
 */
class ModComFrameTest {

    private val hits = mutableListOf<String>()
    private val logs = mutableListOf<String>()
    private var seen: InteractionContext? = null
    private var providerCalls = 0

    private fun newPipeline(pkg: String): InteractionPipeline {
        val registry = DeclarationRegistry()
        registry.addPackage(
            ModDeclarationAdapter.toDescriptor(
                ModManifest(
                    packageId = pkg,
                    interactionHooks = listOf(InteractionHookDecl(InteractionPhase.PRE)),
                ),
            ),
        )
        return InteractionPipeline.of(registry.freeze().interactionHookDeclarations)
    }

    private fun register(pipeline: InteractionPipeline, pkg: String) {
        InteractionApiAdapter(pipeline, pkg)
            .registerHook(InteractionPhase.PRE) { context: InteractionHookContext ->
                hits += pkg
                seen = context.interaction
                InteractionResult.CONTINUE
            }
    }

    private fun wire(pipeline: InteractionPipeline): ModInteractionWire =
        ModInteractionWire(pipeline, diagnostics = RuntimeDiagnostics(), logSink = { logs += it })

    private fun comContext(): InteractionContext {
        providerCalls += 1
        return InteractionContext(
            interactionId = ModInteractionWire.COM_INTERACTION_ID,
            actor = com.kotera.port.modapi.EntityId.NULL,
            targets = emptyList(),
            primaryTarget = null,
            metadata = mapOf(
                ModInteractionWire.WITNESS_KEY to "3,7",
                ModInteractionWire.WITNESS_COUNT_KEY to "2",
                ModInteractionWire.TARGET_KEY to "16",
            ),
        )
    }

    @Test
    fun `触发键集归一命中`() {
        val wire = wire(newPipeline("mod.a"))
        val trigger = wire.comTrigger { comContext() }
        assertTrue(trigger.matches("USERCOM"))
        assertTrue("键归一后大小写不敏感", trigger.matches("usercom"))
        assertFalse(trigger.matches("COMF301"))
    }

    @Test
    fun `runComFrame 真触发并透传 witness 帧`() {
        val pipeline = newPipeline("mod.a")
        register(pipeline, "mod.a")
        val wire = wire(pipeline)
        val trigger = wire.comTrigger { comContext() }

        trigger.onComDispatch("USERCOM")

        assertEquals("COM 级触发必须落到已注册 handler", listOf("mod.a"), hits)
        val context = seen!!
        assertEquals(ModInteractionWire.COM_INTERACTION_ID, context.interactionId)
        assertEquals("3,7", context.metadata[ModInteractionWire.WITNESS_KEY])
        assertEquals("2", context.metadata[ModInteractionWire.WITNESS_COUNT_KEY])
        assertEquals(1, providerCalls)
    }

    @Test
    fun `无 handler 零成本旁路 contextProvider 不被调用`() {
        val wire = wire(newPipeline("mod.a")) // 声明在，但没有 registerHook
        val trigger = wire.comTrigger { comContext() }

        trigger.onComDispatch("USERCOM")

        assertTrue(hits.isEmpty())
        assertEquals("先闸后建：无注册 handler 时连 witness 读数都不发生", 0, providerCalls)
    }

    @Test
    fun `handler 异常隔离不抛回调用点`() {
        val pipeline = newPipeline("mod.a")
        InteractionApiAdapter(pipeline, "mod.a")
            .registerHook(InteractionPhase.PRE) { error("com-handler-boom") }
        val wire = wire(pipeline)
        val trigger = wire.comTrigger { comContext() }

        trigger.onComDispatch("USERCOM") // 不抛

        assertTrue("失败留痕要点名 COM 帧，实为：$logs", logs.any { it.contains("host.com") })
    }
}
