package com.dsh.launcher.pet.dshgo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DshGoStateMachineTest {
    private fun manifest() = DshGoManifestParser.parse(DshGoTestPacks.manifest())

    @Test fun tierDropsAfterFiveSecondsAndRisesImmediately() {
        val m = DshGoPetStateMachine(manifest(), 0L)
        m.updatePersistentNext("working", 1000L, 3)
        assertEquals(3, m.tierAt(1000L))
        assertEquals("working", m.stateAt(1000L))
        m.updatePersistentNext("working", 2000L, 1)
        assertEquals(3, m.tierAt(6999L))
        assertEquals(1, m.tierAt(7000L))
        m.updatePersistentNext("working", 8000L, 4)
        assertEquals(4, m.tierAt(8000L))
        m.updatePersistentNext("idle", 8100L, 1)
        assertEquals("idle", m.stateAt(8100L))
        assertEquals(4, m.tierAt(9000L))
    }

    @Test fun oneShotPriorityAndAutoReturnThenResumePersistent() {
        val m = DshGoPetStateMachine(manifest(), 0L)
        m.updatePersistentNext("working", 1000L, 2)
        assertTrue(m.triggerOneShotNext("error", 1100L))
        assertEquals("error", m.stateAt(1100L))
        assertFalse(m.triggerOneShotNext("attention", 1200L))
        assertEquals("error", m.stateAt(5799L))
        assertEquals("working", m.stateAt(5900L))
        assertTrue(m.triggerOneShotNext("attention", 6000L))
        // 同优先级允许刷新一次性展示，但不允许更低优先级抢占。
        assertTrue(m.triggerOneShotNext("attention", 6500L))
        assertFalse(m.triggerOneShotNext("idle", 6600L))
        assertEquals("attention", m.stateAt(11200L))
        assertEquals("working", m.stateAt(11700L))
    }

    @Test fun passivePollingAndTouchSleepWakeBehavior() {
        val m = DshGoPetStateMachine(manifest(), 0L)
        for (t in 1000L..59000L step 1000L) m.updatePersistentNext("idle", t)
        assertEquals("idle", m.stateAt(59000L))
        assertEquals("sleeping", m.stateAt(60000L))
        assertTrue(m.touch(61000L))
        assertEquals("waking", m.stateAt(61000L))
        assertEquals("idle", m.stateAt(68000L))
        m.updatePersistentNext("working", 70000L, 1)
        assertEquals("working", m.stateAt(70000L))
        assertFalse(m.touch(71000L))
        assertEquals("working", m.stateAt(71000L))
    }

    @Test fun sweepingAndCarryingAutoReturnAndNotificationPersists() {
        val m = DshGoPetStateMachine(manifest(), 0L)
        m.updatePersistentNext("sweeping", 1000L)
        assertEquals("sweeping", m.stateAt(300999L))
        assertEquals("idle", m.stateAt(301000L))
        m.updatePersistentNext("carrying", 400000L)
        assertEquals("carrying", m.stateAt(403199L))
        assertEquals("idle", m.stateAt(403200L))
        m.updatePersistentNext("notification", 500000L)
        assertEquals("notification", m.stateAt(900000L))
        m.updatePersistentNext("idle", 900100L)
        assertEquals("idle", m.stateAt(900100L))
    }
}
