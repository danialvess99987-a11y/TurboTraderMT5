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

    @Test fun showRequestsCannotInterruptAnOwnedBurst() {
        val state = FusionOverlayCommands()
        val owner = Any()
        val acquired = state.holdForBurst(owner)!!
        val show = state.request(false)
        assertNull(state.holdForBurst(Any()))
        assertNull(state.releaseBurst(Any()))
        assertFalse(state.applyIfCurrent(acquired) { fail("stale request") })
        assertTrue(state.applyIfCurrent(show) { assertTrue(it) })
        assertTrue(state.hidden())
        val released = state.releaseBurst(owner)!!
        assertTrue(state.applyIfCurrent(released) { assertFalse(it) })
    }

    @Test fun releasingBurstPreservesOtherHideRequests() {
        val state = FusionOverlayCommands()
        val owner = Any()
        state.holdForBurst(owner)
        state.request(true)
        state.releaseBurst(owner)
        assertTrue(state.hidden())
        state.reset()
        assertNull(state.releaseBurst(owner))
        assertFalse(state.hidden())
    }

    @Test fun cancelledWaiterCannotReleaseOverlayBeforeAndroidFinishes() {
        var releases = 0
        val lifetime = FusionBurstOverlayLifetime { releases++ }
        lifetime.beginGesture()
        lifetime.endBurst()
        assertEquals(0,releases)
        lifetime.endGesture()
        lifetime.endBurst()
        assertEquals(1,releases)
    }

    @Test fun completedIntermediateGesturesCannotReleaseTheOverlay() {
        var releases = 0
        val lifetime = FusionBurstOverlayLifetime { releases++ }
        repeat(5) {
            lifetime.beginGesture()
            lifetime.endGesture()
        }
        assertEquals(0,releases)
        lifetime.endBurst()
        assertEquals(1,releases)
    }

    @Test fun initialRenderUsesLatestDesiredState() {
        val state = FusionOverlayCommands()
        state.request(true)
        state.applyLatest { assertTrue(it) }
    }
}
