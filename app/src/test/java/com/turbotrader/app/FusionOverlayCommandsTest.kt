package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionOverlayCommandsTest {
    @Test fun reversedQueueOrderCannotRestoreOldVisibility() {
        val state = FusionOverlayCommands()
        val hide = state.request(true)
        val show = state.request(false)
        val rendered = mutableListOf<Boolean>()
        assertTrue(state.applyIfCurrent(show) { rendered.add(it) })
        assertFalse(state.applyIfCurrent(hide) { rendered.add(it) })
        assertEquals(listOf(false), rendered)
        assertFalse(state.hidden())
    }

    @Test fun repeatedIdenticalRequestsStillHaveDistinctIdentity() {
        val state = FusionOverlayCommands()
        val old = state.request(true)
        val latest = state.request(true)
        assertFalse(state.applyIfCurrent(old) { fail("stale request") })
        assertTrue(state.applyIfCurrent(latest) { assertTrue(it) })
    }

    @Test fun resetInvalidatesQueuedWorkAndRestoresVisibleDefault() {
        val state = FusionOverlayCommands()
        val old = state.request(true)
        state.reset()
        assertFalse(state.applyIfCurrent(old) { fail("stale request") })
        state.applyLatest { assertFalse(it) }
        assertFalse(state.hidden())
    }

    @Test fun initialRenderUsesLatestDesiredState() {
        val state = FusionOverlayCommands()
        state.request(true)
        state.applyLatest { assertTrue(it) }
    }
}
