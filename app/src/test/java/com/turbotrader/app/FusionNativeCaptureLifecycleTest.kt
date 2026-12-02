package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionNativeCaptureLifecycleTest {
    @Test fun timeoutDoesNotConsumePhysicalCompletion() {
        val r=FusionNativeCaptureLifecycle(100L,3000L)
        assertTrue(r.timeout())
        assertFalse(r.timeout())
        assertFalse(r.accepting(101L))
        assertEquals(FusionNativeCaptureLifecycle.Outcome.EXPIRED,r.complete(4000L))
        assertEquals(FusionNativeCaptureLifecycle.Outcome.DUPLICATE,r.complete(4001L))
    }
    @Test fun validPhysicalCallbackCompletesOnce() {
        val r=FusionNativeCaptureLifecycle(100L,3000L)
        assertTrue(r.accepting(3099L))
        assertEquals(FusionNativeCaptureLifecycle.Outcome.ACCEPT,r.complete(3099L))
        assertFalse(r.timeout())
        assertEquals(FusionNativeCaptureLifecycle.Outcome.DUPLICATE,r.complete(3100L))
    }
    @Test fun deadlineEnforcedEvenWithoutWatchdog() {
        assertEquals(FusionNativeCaptureLifecycle.Outcome.EXPIRED,
            FusionNativeCaptureLifecycle(100L,3000L).complete(3100L))
        assertEquals(FusionNativeCaptureLifecycle.Outcome.EXPIRED,
            FusionNativeCaptureLifecycle(100L,3000L).complete(99L))
    }
}
