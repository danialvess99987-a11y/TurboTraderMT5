package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionCaptureLeaseTest {
    @Test fun onlyOneCurrentCapture() {
        val lease = FusionCaptureLease()
        val first = lease.begin(100L)!!
        assertNull(lease.begin(101L))
        assertTrue(lease.finish(first))
        assertNotNull(lease.begin(102L))
    }

    @Test fun expiredCallbackCannotReleaseNewCapture() {
        val lease = FusionCaptureLease()
        val first = lease.begin(100L)!!
        assertTrue(lease.expire(3601L,3500L))
        val next = lease.begin(3602L)!!
        assertFalse(lease.finish(first))
        assertTrue(lease.isCurrent(next))
    }

    @Test fun delayedResultCannotPublishAfterTimeout() {
        val lease = FusionCaptureLease()
        val first = lease.begin(100L)!!
        lease.expire(3601L,3500L)
        val next = lease.begin(3602L)!!
        var published = 0
        assertFalse(lease.publishIfCurrent(first) { published++ })
        assertTrue(lease.publishIfCurrent(next) { published++ })
        assertEquals(1,published)
    }

    @Test fun invalidateRejectsLateCallback() {
        val lease = FusionCaptureLease()
        val first = lease.begin(100L)!!
        lease.invalidate()
        assertFalse(lease.isCurrent(first))
        assertFalse(lease.finish(first))
    }

    @Test fun monotonicTimeoutDoesNotExpireFreshRequest() {
        val lease = FusionCaptureLease()
        val first = lease.begin(100L)!!
        assertFalse(lease.expire(99L,3500L))
        assertFalse(lease.expire(3600L,3500L))
        assertTrue(lease.isCurrent(first))
    }
    @Test fun staleFailureCannotMutateOrReleaseNewGeneration() {
        val lease = FusionCaptureLease()
        val old = lease.begin(100L)!!
        assertTrue(lease.expire(3601L,3500L))
        val next = lease.begin(3602L)!!
        var updates = 0
        assertFalse(lease.finishWith(old) { updates++ })
        assertTrue(lease.isCurrent(next))
        assertEquals(0, updates)
        assertTrue(lease.finishWith(next) { updates++ })
        assertEquals(1, updates)
        assertFalse(lease.isCurrent(next))
    }

    @Test fun failingFinalMutationStillReleasesOwner() {
        val lease = FusionCaptureLease()
        val token = lease.begin(100L)!!
        try {
            lease.finishWith(token) { throw IllegalStateException("test") }
            fail("expected exception")
        } catch (_: IllegalStateException) {}
        assertNotNull(lease.begin(101L))
    }

    @Test fun duplicateFinalCallbackCannotMutateTwice() {
        val lease = FusionCaptureLease()
        val token = lease.begin(100L)!!
        var updates = 0
        assertTrue(lease.finishWith(token) { updates++ })
        assertFalse(lease.finishWith(token) { updates++ })
        assertEquals(1, updates)
    }
    @Test fun diagnosticReservationRequiresIdleAndExcludesLegacy() {
        val lease = FusionCaptureLease()
        val old = lease.begin(100L)!!
        assertFalse(lease.beginDiagnosticMode())
        assertTrue(lease.finish(old))
        assertTrue(lease.beginDiagnosticMode())
        assertFalse(lease.beginDiagnosticMode())
        assertNull(lease.begin(101L))
        val diagnostic = lease.begin(102L, FusionCaptureLease.Owner.DIAGNOSTIC)!!
        assertNull(lease.begin(103L, FusionCaptureLease.Owner.DIAGNOSTIC))
        assertFalse(lease.expire(10000L,3500L))
        assertTrue(lease.isCurrent(diagnostic))
    }

    @Test fun modeHandoffWaitsForDiagnosticCompletion() {
        val lease = FusionCaptureLease()
        assertTrue(lease.beginDiagnosticMode())
        val diagnostic = lease.begin(100L, FusionCaptureLease.Owner.DIAGNOSTIC)!!
        lease.endDiagnosticMode()
        assertNull(lease.begin(101L))
        assertTrue(lease.finish(diagnostic))
        assertNull(lease.begin(102L, FusionCaptureLease.Owner.DIAGNOSTIC))
        val legacy = lease.begin(103L)!!
        assertFalse(lease.finish(diagnostic))
        assertTrue(lease.isCurrent(legacy))
    }

    @Test fun destructionInvalidatesDiagnosticReservation() {
        val lease = FusionCaptureLease()
        assertTrue(lease.beginDiagnosticMode())
        val diagnostic = lease.begin(100L, FusionCaptureLease.Owner.DIAGNOSTIC)!!
        lease.invalidate()
        assertFalse(lease.finish(diagnostic))
        assertNotNull(lease.begin(101L))
    }

    @Test fun completedDiagnosticFrameDoesNotEndSession() {
        val lease = FusionCaptureLease()
        assertTrue(lease.beginDiagnosticMode())
        val diagnostic = lease.begin(100L, FusionCaptureLease.Owner.DIAGNOSTIC)!!
        assertTrue(lease.finish(diagnostic))
        assertNull(lease.begin(101L))
        assertNotNull(lease.begin(102L, FusionCaptureLease.Owner.DIAGNOSTIC))
    }
}
