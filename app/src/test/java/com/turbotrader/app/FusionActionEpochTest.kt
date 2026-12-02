package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionActionEpochTest {
    @Test fun stopStartDoesNotReviveOldActions() {
        val e=FusionActionEpoch()
        assertNull(e.snapshot())
        e.setRunning(true)
        val old=e.snapshot()!!
        assertTrue(e.allows(old))
        e.setRunning(false)
        assertFalse(e.allows(old))
        e.setRunning(true)
        assertFalse(e.allows(old))
        assertTrue(e.allows(e.snapshot()!!))
    }
    @Test fun interruptionInvalidatesQueueWithoutChangingSetting() {
        val e=FusionActionEpoch()
        e.setRunning(true)
        val old=e.snapshot()!!
        e.invalidate()
        assertTrue(e.isRunning())
        assertFalse(e.allows(old))
        assertTrue(e.allows(e.snapshot()!!))
    }
    @Test fun unchangedSettingDoesNotRestartSession() {
        val e=FusionActionEpoch()
        e.setRunning(true)
        val old=e.snapshot()!!
        repeat(10) { e.setRunning(true); assertTrue(e.allows(old)) }
    }
}
