package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class FusionDiagnosticCompletionTest {
    @Test fun timeoutRejectsEvidenceAndLateCompletionDoesNotReportTwice() {
        val completion = FusionDiagnosticCompletion()
        assertTrue(completion.isAccepting())
        assertTrue(completion.timeout())
        assertFalse(completion.isAccepting())
        assertFalse(completion.timeout())
        assertFalse(completion.drained())
    }

    @Test fun normalCompletionPreventsLaterTimeout() {
        val completion = FusionDiagnosticCompletion()
        assertTrue(completion.drained())
        assertFalse(completion.timeout())
        assertFalse(completion.drained())
        assertFalse(completion.isAccepting())
    }

    @Test fun timeoutDoesNotReleaseSharedCaptureUntilActualDrain() {
        val lease = FusionCaptureLease()
        assertTrue(lease.beginDiagnosticMode())
        val token = lease.begin(100L, FusionCaptureLease.Owner.DIAGNOSTIC)!!
        val completion = FusionDiagnosticCompletion()
        assertTrue(completion.timeout())
        lease.endDiagnosticMode()
        assertNull(lease.begin(5100L))
        assertFalse(completion.drained())
        assertTrue(lease.finish(token))
        assertNotNull(lease.begin(5101L))
    }

    @Test fun competingTimeoutAndCompletionReportExactlyOnce() {
        repeat(100) {
            val completion = FusionDiagnosticCompletion()
            val start = CountDownLatch(1)
            val reports = AtomicInteger()
            val a = thread { start.await(); if (completion.timeout()) reports.incrementAndGet() }
            val b = thread { start.await(); if (completion.drained()) reports.incrementAndGet() }
            start.countDown()
            a.join()
            b.join()
            assertEquals(1, reports.get())
            assertFalse(completion.isAccepting())
        }
    }
    @Test fun deadlineRejectsEvidenceEvenBeforeWatchdogRuns() {
        val completion = FusionDiagnosticCompletion(100L, 5000L)
        assertTrue(completion.isAccepting(5099L))
        assertFalse(completion.isAccepting(5100L))
        assertFalse(completion.isAccepting(7000L))
        assertTrue(completion.drained())
        assertFalse(completion.timeout())
    }

    @Test fun invalidClockOrDurationDoesNotAcceptEvidence() {
        assertFalse(FusionDiagnosticCompletion(100L, 5000L).isAccepting(99L))
        assertFalse(FusionDiagnosticCompletion(100L, 0L).isAccepting(100L))
    }
    @Test fun chartAuditDeadlineRejectsLateEvidenceUntilPhysicalDrain() {
        val deadline = FusionOandaSourceAuditRunner.CHART_READ_TIMEOUT_MS
        val completion = FusionDiagnosticCompletion(100L,deadline)
        assertTrue(completion.isAccepting(100L + deadline - 1))
        assertFalse(completion.isAccepting(100L + deadline))
        assertTrue(completion.timeout())
        assertFalse(completion.drained())
        assertFalse(completion.isAccepting(100L))
    }
}
