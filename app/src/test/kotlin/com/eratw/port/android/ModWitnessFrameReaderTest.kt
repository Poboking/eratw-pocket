package com.eratw.port.android

import com.kotera.port.core.entity.ICharaSlotProjector
import com.kotera.port.core.mod.WitnessLayout
import com.kotera.port.core.vars.VariableStore
import com.kotera.port.modapi.EntityId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回合级 / COM 级交互的 witness 帧装配（ModDX-4 M4 判据 1；L8 起读数语义归 core
 * `WitnessFrameReader`，本类只验装配口径）。
 *
 * 判据对应：
 * - 有帧：metadata = core `WitnessFrame.metadata()` 原样透传（witness / witnessCount / target /
 *   targetPos / day / time + 布局关系序），TARGET 本身不入 witness；
 * - 无帧（TARGET 无效 -1 / 越界 / 关态布局）：metadata 空、不发明 -1 哨兵，也不伪造主目标；
 * - 布局 = 装配策略面：缺省 `eraTwWitnessLayout()` 读 `CFLAG 300`，关系槽可注入；
 * - core reader 每 store 一份：同 store 第二次装配复用首个布局（`store.aux` 槽）。
 */
class ModWitnessFrameReaderTest {

    @Test
    fun `同位置的其他角色入选且不含 TARGET 本身`() {
        val store = VariableStore()
        repeat(3) { store.characters.addBare() }
        // 位置：0 号与 1 号同在 1 号房，2 号在别处；TARGET = 0。
        store.writeInt("CFLAG", longArrayOf(0, POSITION), 1L)
        store.writeInt("CFLAG", longArrayOf(1, POSITION), 1L)
        store.writeInt("CFLAG", longArrayOf(2, POSITION), 2L)
        store.writeInt("TARGET", longArrayOf(0), 0L)
        store.writeInt("DAY", longArrayOf(0), 5L)
        store.writeInt("TIME", longArrayOf(0), 12L)

        val context = ModWitnessFrameReader(store).readContext()

        assertEquals(ModInteractionWire.TURN_INTERACTION_ID, context.interactionId)
        assertEquals(
            "metadata 必须与 core 帧逐键一致（含 day / time）",
            mapOf(
                ModInteractionWire.WITNESS_KEY to "1",
                ModInteractionWire.WITNESS_COUNT_KEY to "1",
                ModInteractionWire.TARGET_KEY to "0",
                ModInteractionWire.TARGET_POS_KEY to "1",
                ModInteractionWire.DAY_KEY to "5",
                ModInteractionWire.TIME_KEY to "12",
            ),
            context.metadata,
        )
        assertEquals(EntityId.NULL, context.actor)
    }

    @Test
    fun `TARGET 无效时不产帧且 metadata 为空`() {
        val store = VariableStore()
        store.characters.addBare()
        store.writeInt("CFLAG", longArrayOf(0, POSITION), 1L)
        store.writeInt("TARGET", longArrayOf(0), -1L)

        val context = ModWitnessFrameReader(store).readContext()

        assertTrue("无帧 ⇒ 不塞 metadata（不发明 -1 哨兵）", context.metadata.isEmpty())
        assertNull("无效 TARGET 不得伪造主目标实体", context.primaryTarget)
        assertTrue(context.targets.isEmpty())
        assertEquals(EntityId.NULL, context.actor)
    }

    @Test
    fun `TARGET 越界时不产帧且 metadata 为空`() {
        val store = VariableStore()
        store.characters.addBare()
        store.writeInt("TARGET", longArrayOf(0), 9L)

        val context = ModWitnessFrameReader(store).readContext()

        assertTrue("越界 TARGET = 无锚点 ⇒ 无帧", context.metadata.isEmpty())
        assertTrue(context.targets.isEmpty())
    }

    @Test
    fun `关态布局零读数且 metadata 为空`() {
        val store = VariableStore()
        repeat(2) { store.characters.addBare() }
        store.writeInt("CFLAG", longArrayOf(0, POSITION), 1L)
        store.writeInt("CFLAG", longArrayOf(1, POSITION), 1L)
        store.writeInt("TARGET", longArrayOf(0), 0L)

        val context =
            ModWitnessFrameReader(store, WitnessLayout.DISABLED)
                .readContext(ModInteractionWire.COM_INTERACTION_ID)

        assertEquals(ModInteractionWire.COM_INTERACTION_ID, context.interactionId)
        assertTrue("关态布局 = core 恒 null ⇒ 空 metadata（判据 ③）", context.metadata.isEmpty())
    }

    @Test
    fun `关系槽由装配布局注入时按槽出键`() {
        val store = VariableStore()
        repeat(2) { store.characters.addBare() }
        store.writeInt("CFLAG", longArrayOf(0, POSITION), 3L)
        store.writeInt("CFLAG", longArrayOf(1, POSITION), 3L)
        store.writeInt("CFLAG", longArrayOf(1, DATING), 12L)
        store.writeInt("TARGET", longArrayOf(0), 0L)

        val layout = ModWitnessFrameReader.eraTwWitnessLayout(mapOf("dating" to DATING))
        val context = ModWitnessFrameReader(store, layout).readContext()

        assertEquals(
            "关系槽键 = witness.<槽名>，值为在场者读数（引擎不解释 0 / 12）",
            "1:12",
            context.metadata["witness.dating"],
        )
        assertEquals("1", context.metadata[ModInteractionWire.WITNESS_KEY])
    }

    @Test
    fun `同 store 第二次装配复用首个布局`() {
        val store = VariableStore()
        repeat(2) { store.characters.addBare() }
        val custom = ModWitnessFrameReader.eraTwWitnessLayout(mapOf("dating" to DATING))
        val first = ModWitnessFrameReader(store, custom)
        val second = ModWitnessFrameReader(store)

        assertEquals("首个布局生效", custom, first.layout)
        assertSame("core reader 每 store 一份（store.aux 槽）", first.layout, second.layout)
        assertEquals(mapOf("dating" to DATING), second.layout.relationSlots)
    }

    @Test
    fun `已投射实体进入 targets 与 primaryTarget`() {
        val store = VariableStore()
        val kernel = RecordingProjectorKernel()
        store.charaSlotProjector = kernel.projector
        repeat(2) { store.characters.addBare() }
        store.writeInt("CFLAG", longArrayOf(0, POSITION), 3L)
        store.writeInt("CFLAG", longArrayOf(1, POSITION), 3L)
        store.writeInt("TARGET", longArrayOf(0), 0L)
        kernel.project(0)
        kernel.project(1)

        val context = ModWitnessFrameReader(store).readContext()

        assertEquals("投影后的 TARGET 与在场者实体身份进 context", 1, context.targets.size)
        assertEquals(kernel.entityIdOf(0), context.primaryTarget)
        assertEquals(kernel.entityIdOf(1), context.targets.single())
    }

    private companion object {
        /** `CFLAG` 的 `現在位置` 元素号（语料锚 `Headers/AutoConst_CFLAG.ERH:83`）。 */
        const val POSITION = 300L

        /** `CFLAG` 的 `约会中` 元素号（同文件 `:23`；本类只为验证「关系槽注入」链路）。 */
        const val DATING = 12L
    }
}

/** 测试替身：真 [RealCharaSlotProjector] 需要宿主装配全家桶，这里用最小内存投影记录。 */
private class RecordingProjectorKernel {
    private val entityToChara = mutableMapOf<Long, Int>()
    private var nextRaw = 1L

    val projector = object : ICharaSlotProjector {
        override val rosterGeneration: Long = 0L
        override fun project(entityId: Long): Int = TODO("测试不走进场投射")
        override fun unproject(entityId: Long): Boolean = TODO("测试不退场")
        override fun charIndexOf(entityId: Long): Int = entityToChara[entityId] ?: -1
        override fun charIndexOfChecked(entityId: Long, expectedGeneration: Long): Int =
            charIndexOf(entityId)
        override fun entityAt(charIndex: Int): Long =
            entityToChara.entries.firstOrNull { it.value == charIndex }?.key ?: 0L
        override fun projectedEntities(): LongArray = entityToChara.keys.toLongArray()
        override fun syncFromCharaSlot(entityId: Long) = Unit
        override fun onCharacterRowsPermuted(oldToNewIndexMap: IntArray) = Unit
        override fun onCharacterRowDeleted(deletedIndex: Int) = Unit
        override fun onWorldReset() = Unit
    }

    fun project(chara: Int): Long {
        val raw = nextRaw++
        entityToChara[raw] = chara
        return raw
    }

    fun entityIdOf(chara: Int): EntityId = EntityId(projector.entityAt(chara))
}
