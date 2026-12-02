package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class FusionResourceHandoffTest {
    @Test fun cancellationBeforeStartDisposesOnce() {
        var disposed = 0
        val handoff = FusionResourceHandoff { disposed++ }
        assertTrue(handoff.disposeIfUnclaimed())
        assertFalse(handoff.claim())
        assertFalse(handoff.disposeIfUnclaimed())
        assertEquals(1, disposed)
    }

    @Test fun claimedWorkerKeepsOwnership() {
        var disposed = 0
        val handoff = FusionResourceHandoff { disposed++ }
        assertTrue(handoff.claim())
        assertFalse(handoff.claim())
        assertFalse(handoff.disposeIfUnclaimed())
        assertEquals(0, disposed)
    }

    @Test fun workerAndCancellationRaceHasOneWinner() {
        repeat(100) {
            val disposed = AtomicInteger()
            val claimed = AtomicInteger()
            val start = CountDownLatch(1)
            val handoff = FusionResourceHandoff { disposed.incrementAndGet() }
            val a = thread { start.await(); if (handoff.claim()) claimed.incrementAndGet() }
            val b = thread { start.await(); handoff.disposeIfUnclaimed() }
            start.countDown()
            a.join()
            b.join()
            assertEquals(1, claimed.get() + disposed.get())
            assertFalse(handoff.disposeIfUnclaimed())
        }
    }
}
