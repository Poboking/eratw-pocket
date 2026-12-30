package com.eratw.port.android

import com.kotera.port.core.host.CBG_SLOT
import com.kotera.port.core.host.CbgPool
import com.kotera.port.core.host.GRAPHICS_SLOT
import com.kotera.port.core.host.GraphicsBuffer
import com.kotera.port.core.host.GraphicsPool
import com.kotera.port.core.host.MemoryGovernor as CoreMemoryGovernor
import com.kotera.port.core.host.RuntimeAux
import com.kotera.port.core.host.SPRITE_SLOT
import com.kotera.port.core.host.SpriteEvictScratch
import com.kotera.port.core.host.SpritePool
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DecodeShedTest {

    @After
    fun cleanProcessHooks() {
        CoreMemoryGovernor.registerShedHook(null)
        CoreMemoryGovernor.guardedGids().forEach { CoreMemoryGovernor.noteGuardedGid(it, false) }
        CoreMemoryGovernor.ledger.enabled = false
    }

    @Test
    fun hostLedgerSwitchDefaultsOffAndAcceptsExplicitTrue() {
        assertFalse(DecodeShed.parseLedgerEnabled(null))
        assertFalse(DecodeShed.parseLedgerEnabled(""))
        assertFalse(DecodeShed.parseLedgerEnabled("0"))
        assertFalse(DecodeShed.parseLedgerEnabled("false"))
        assertFalse(DecodeShed.parseLedgerEnabled("off"))
        assertFalse(DecodeShed.parseLedgerEnabled("no"))
        assertTrue(DecodeShed.parseLedgerEnabled("1"))
        assertTrue(DecodeShed.parseLedgerEnabled("true"))
        assertTrue(DecodeShed.parseLedgerEnabled(" TRUE "))
        assertTrue(DecodeShed.parseLedgerEnabled("on"))
        assertTrue(DecodeShed.parseLedgerEnabled("yes"))
        assertEquals("eratw.memory.ledger", DecodeShed.LEDGER_SWITCH_PROPERTY)
    }

    @Test
    fun offScreenUnguardedBufferIsReleasedWhileSpriteGuardSurvives() {
        val fixture = Fixture()
        val keep = fixture.create(1, 16, 16)
        val victim = fixture.create(2, 16, 16)
        val sprites = fixture.aux.slot(SPRITE_SLOT) { SpritePool() }
        sprites.put(SpritePool.Sprite("KEEP", 16, 16, buffer = keep))

        val freed = DecodeShed.shed(fixture.aux, fixture.gfx, fixture.guardFace, 1024L) { _, _ -> }

        assertEquals(1024L, freed)
        assertTrue(keep.isCreated)
        assertFalse(victim.isCreated)
        assertTrue(fixture.guardFace.containsGuard(keep))
        assertTrue(CoreMemoryGovernor.isGuarded(keep.id))
        fixture.guardFace.clear()
    }

    @Test
    fun coreGuardedGidsMirrorAlsoSkipsRelease() {
        val fixture = Fixture()
        val mirrorGuarded = fixture.create(1, 16, 16)
        val victim = fixture.create(2, 16, 16)
        CoreMemoryGovernor.noteGuardedGid(mirrorGuarded.id, true)

        val freed = DecodeShed.shed(fixture.aux, fixture.gfx, fixture.guardFace, Long.MAX_VALUE) { _, _ -> }

        assertEquals(1024L, freed)
        assertTrue(mirrorGuarded.isCreated)
        assertFalse(victim.isCreated)
        CoreMemoryGovernor.noteGuardedGid(mirrorGuarded.id, false)
        fixture.guardFace.clear()
    }

    @Test
    fun cbgOnScreenLayerIsGuardedAndButtonMapToo() {
        val fixture = Fixture()
        val layerBuffer = fixture.create(1, 16, 16)
        val buttonBuffer = fixture.create(2, 16, 16)
        val victim = fixture.create(3, 16, 16)
        val cbg = fixture.aux.slot(CBG_SLOT) { CbgPool() }
        cbg.add(CbgPool.Layer(depth = 1, gid = layerBuffer.id))
        cbg.buttonMapGid = buttonBuffer.id

        val freed = DecodeShed.shed(fixture.aux, fixture.gfx, fixture.guardFace, Long.MAX_VALUE) { _, _ -> }

        assertEquals(1024L, freed)
        assertTrue(layerBuffer.isCreated)
        assertTrue(buttonBuffer.isCreated)
        assertFalse(victim.isCreated)
        fixture.guardFace.clear()
    }

    @Test
    fun heldGraphicsPoolLockOnlyEvictsDeferredAndNeverDisposesProtectLikeBuffer() {
        val fixture = Fixture()
        val one = fixture.create(1, 16, 16)
        val two = fixture.create(2, 16, 16)

        val freed = synchronized(fixture.gfx) {
            DecodeShed.shed(fixture.aux, fixture.gfx, fixture.guardFace, Long.MAX_VALUE) { _, _ -> }
        }

        assertEquals(0L, freed)
        assertTrue(one.isCreated)
        assertTrue(two.isCreated)
        assertEquals(2048L, fixture.gfx.residentBytes())
        fixture.guardFace.clear()
    }

    @Test
    fun releasedAmountIsActualResidentDeltaNotRequestedAmount() {
        val fixture = Fixture()
        val victim = fixture.create(1, 16, 16)
        val sprites = fixture.aux.slot(SPRITE_SLOT) { SpritePool() }
        sprites.put(SpritePool.Sprite("GUARD", 16, 16, buffer = fixture.create(2, 16, 16)))

        val freed = DecodeShed.shed(fixture.aux, fixture.gfx, fixture.guardFace, 10_000L) { _, _ -> }

        assertEquals(1024L, freed)
        assertFalse(victim.isCreated)
        fixture.guardFace.clear()
    }

    @Test
    fun shedReturnsZeroWhenNothingResidentAndDoesNotCreateBuffers() {
        val fixture = Fixture()
        val freed = DecodeShed.shed(fixture.aux, fixture.gfx, fixture.guardFace, 1024L) { _, _ -> }
        assertEquals(0L, freed)
        assertNotNull(fixture.aux.peek<GraphicsPool>(GRAPHICS_SLOT))
        assertTrue(CoreMemoryGovernor.guardedGids().isEmpty())
        fixture.guardFace.clear()
    }

    private class Fixture {
        val aux = RuntimeAux()
        val gfx = aux.slot(GRAPHICS_SLOT) { GraphicsPool() }
        val guardFace = SpriteEvictScratch(CoreMemoryGovernor::noteGuardedGid)

        fun create(gid: Int, width: Int, height: Int): GraphicsBuffer =
            gfx.get(gid).also { it.create(width, height) }
    }
}
