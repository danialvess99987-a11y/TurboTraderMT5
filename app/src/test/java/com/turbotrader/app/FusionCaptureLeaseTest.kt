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
}
