package com.eratw.port.android

import com.kotera.port.core.code.ResolverPolicy
import com.kotera.port.core.code.SymbolCandidate
import com.kotera.port.core.code.SymbolCatalog
import com.kotera.port.core.fn.NativeMethodRegistry
import com.kotera.port.core.mod.FunctionHookWiring
import com.kotera.port.core.mod.ModRuntimeHost
import com.kotera.port.core.patch.HookDeclaration
import com.kotera.port.core.patch.ManifestCodec
import com.kotera.port.core.patch.ModuleDescriptor
import com.kotera.port.core.patch.HookPhase as EngineHookPhase
import com.kotera.port.core.proc.FuncMeta
import com.kotera.port.core.vars.VariableStore
import com.kotera.port.modapi.EraMod
import com.kotera.port.modapi.HookPhase as ModHookPhase
import com.kotera.port.modapi.HookResult
import com.kotera.port.modapi.ModContext
import com.kotera.port.modapi.ModValue
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 断言面用的包名（manifest 与 modProviders 同一个）。 */
private const val SEL_PACKAGE_ID: String = "hookmod"

/** 作者写的 selector 原文：`_` 是普通字符，只由 `*` 决定匹配面。 */
private const val SEL_TARGET: String = "M_KOJO_K1_*"

/** 目录里唯一命中 selector 的键。 */
private const val SEL_HIT: String = "M_KOJO_K1_A"

/** 目录里的近似键：`M_KOJO_K12_B` 与 `M_KOJO_K1_*` 只差一个 `_`，不得命中（下划线边界）。 */
private const val SEL_NEIGHBOR: String = "M_KOJO_K12_B"

/**
 * HOOKGLOB1 S1/S9/S11 的**真装配**回归护栏：`ModRuntimeHost.hookPipeline` 的 lazy 首取必须在
 * `knownFunctionKeys` 灌入之后。
 *
 * 为什么这条只能是端到端用例：`ModRuntimeAssembly.attach` 里 selector 展开发生在首取 lazy 那一
 * 瞬间，universe 若是空集，S9 判据在装配期抛 [com.kotera.port.core.mod.HookDeclarationException]；
 * 那个抛点不在 `install` 的逐 mod try/catch 内，所以整局装配中断，而非单个 mod 失效。精确键声明
 * 不消费 universe，这也是该装配序 bug 此前被全绿测试掩盖的原因。
 *
 * 断言四件事：① 装配不抛、包 active=true；② 命中键有槽、近似键无槽（S1 只认 `*`/`?`，`_` 不是
 * 通配）；③ `declaredTargetKey` 是作者原文（S11），`registrations()` 同步投影；④ 派发真的经 hook
 * 短路（`Replace` 直接出返回值、原函数不跑）。
 */
class ModRuntimeAssemblySelectorTest {
    @get:Rule
    val tmp: TemporaryFolder = TemporaryFolder()

    @Test
    fun `selector 装配不中断、命中键有槽、下划线边界不放行、派发经 hook`() {
        val root = tmp.newFolder("gameRoot")
        val fixture = SelectorFixture(root)
        val registrar = HookRegistrar()
        val logs = mutableListOf<String>()
        val session = attachSelectorSession(root, fixture, registrar, logs)
        try {
            assertNotNull("selector 装配不应中断（首取 hookPipeline 前必须已灌 knownFunctionKeys）", session)
            assertInstallSucceeded(logs)
            assertSlotsAndProjection(session!!.host)
            assertDispatchThroughHook(fixture.store, registrar)
        } finally {
            session?.shutdown()
        }
    }

    /** 按生产参数真装配：manifest 声明 selector，store 的链接目录槽给函数键宇宙。 */
    private fun attachSelectorSession(
        root: File,
        fixture: SelectorFixture,
        registrar: HookRegistrar,
        logs: MutableList<String>,
    ): ModRuntimeSession? = ModRuntimeAssembly.attach(
        gameRoot = root,
        store = fixture.store,
        nativeRegistry = NativeMethodRegistry(),
        onVmThread = { true },
        enabled = true,
        logSink = { line -> logs += line },
        modProviders = listOf(SEL_PACKAGE_ID to registrar),
    )

    /** 装配不中断 = 本包进生命周期；S9 的抛点在 install 之外，落红时这里看不到 active=false。 */
    private fun assertInstallSucceeded(logs: List<String>) {
        assertTrue(
            "日志应记下本包装配成功：${logs.filter { it.contains("mod.install") }}",
            logs.any { it.contains("mod.install pkg=$SEL_PACKAGE_ID active=true") },
        )
        assertFalse("本包不应落 active=false：$logs", logs.any { it.contains("active=false") })
    }

    /** 槽面：命中键有槽、近似键无槽（S1 只认通配符），原文投影 = declaredTargetKey（S11）。 */
    private fun assertSlotsAndProjection(host: ModRuntimeHost) {
        assertTrue("命中键 $SEL_HIT 应有槽", host.hookPipeline.hasHooks(SEL_HIT))
        assertFalse("近似键 $SEL_NEIGHBOR 不应有槽（下划线不是通配符）", host.hookPipeline.hasHooks(SEL_NEIGHBOR))
        assertEquals(
            "declaredTargetKey 必须是作者原文（S11）",
            SEL_TARGET,
            host.hookPipeline.declaredTargetKeyOf(SEL_HIT, EngineHookPhase.PREFIX, SEL_PACKAGE_ID),
        )
        assertNull(
            "无槽的近似键没有槽，投影应为 null",
            host.hookPipeline.declaredTargetKeyOf(SEL_NEIGHBOR, EngineHookPhase.PREFIX, SEL_PACKAGE_ID),
        )

        val context = host.contextOf(SEL_PACKAGE_ID)
        assertNotNull("装配成功后应能按包名取回 context", context)
        val registrations = context!!.hooks.registrations()
        assertEquals("一条 selector 声明对一个命中键 = 一行投影", 1, registrations.size)
        assertEquals(SEL_HIT, registrations.single().functionKey)
        assertEquals(SEL_TARGET, registrations.single().declaredTargetKey)
        assertEquals(ModHookPhase.PREFIX, registrations.single().kind)
        assertEquals(SEL_PACKAGE_ID, registrations.single().packageId)
    }

    /** 派发面：命中键经 hook 短路原函数，近似键原样执行。 */
    private fun assertDispatchThroughHook(store: VariableStore, registrar: HookRegistrar) {
        assertEquals("onLoad 注册应绑到共享槽表", 1, registrar.binds)
        val hitValue = FunctionHookWiring.dispatchCall(
            store,
            SEL_HIT,
            longArrayOf(),
            arrayOf<String>(),
            strRet = false,
        ) { _, _ -> ModValue.IntValue(ORIGINAL_VALUE) }
        assertEquals("PREFIX 的 Replace 应短路原函数", ModValue.IntValue(REPLACED_VALUE), hitValue)
        assertEquals("处理器应恰好被派发一次", 1, registrar.hits)

        val neighborValue = FunctionHookWiring.dispatchCall(
            store,
            SEL_NEIGHBOR,
            longArrayOf(),
            arrayOf<String>(),
            strRet = false,
        ) { _, _ -> ModValue.IntValue(ORIGINAL_VALUE) }
        assertEquals("无槽的近似键应原样执行原函数", ModValue.IntValue(ORIGINAL_VALUE), neighborValue)
        assertEquals("近似键不应触发 hook", 1, registrar.hits)
    }

    /** 最小真装配夹具：盘上 manifest 声明 selector，store 的链接目录槽给出函数键宇宙。 */
    private class SelectorFixture(root: File) {
        val store: VariableStore = VariableStore()

        init {
            val rt2 = File(root, "mods/rt2")
            check(rt2.mkdirs()) { "建不出 manifest 目录：$rt2" }
            val descriptor = ModuleDescriptor(
                packageId = SEL_PACKAGE_ID,
                hookDeclarations = listOf(
                    HookDeclaration(targetKey = SEL_TARGET, phase = EngineHookPhase.PREFIX),
                ),
            )
            File(rt2, "$SEL_PACKAGE_ID.manifest").writeBytes(ManifestCodec.encode(descriptor))
            // 链接期符号目录就是宿主 knownFunctionKeys 的真源（ModRuntimeAssembly:524-527 的
            // bindings.keys 并集）；attach 不写该槽，测试自己按链接产物口径灌进去。
            val catalog = SymbolCatalog.build(
                candidates = listOf(
                    SymbolCandidate(meta = FuncMeta(index = 0, key = SEL_HIT)),
                    SymbolCandidate(meta = FuncMeta(index = 1, key = SEL_NEIGHBOR)),
                ),
                policy = ResolverPolicy.LEGACY_LAST_WINS,
            )
            store.aux.slot(MOD_LINK_CATALOG_SLOT) { catalog }
        }
    }

    /** 生产接线载体：`onLoad` 里按 manifest 声明面把命中键的 PREFIX 槽绑上短路处理器。 */
    private class HookRegistrar : EraMod {
        var hits: Int = 0
        var binds: Int = 0

        override fun onLoad(context: ModContext) {
            context.hooks.register(SEL_HIT, ModHookPhase.PREFIX) {
                hits += 1
                HookResult.Replace(ModValue.IntValue(REPLACED_VALUE))
            }
            binds += 1
        }

        override fun onEnable() = Unit

        override fun onDisable() = Unit

        override fun onUnload() = Unit
    }

    private companion object {
        const val ORIGINAL_VALUE: Long = 7L
        const val REPLACED_VALUE: Long = 42L
    }
}
