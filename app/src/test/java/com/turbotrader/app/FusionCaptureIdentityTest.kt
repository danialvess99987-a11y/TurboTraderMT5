package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionCaptureIdentityTest {
    private val requested = FusionCaptureIdentity("com.tradingview.tradingviewapp",
        7,FusionScreenRect(0,0,720,1600))
    private fun check(current: FusionCaptureIdentity?, received: Long = 1200L) =
        FusionCaptureIdentityPolicy.matches(requested,current,1000L,received,3000L)

    @Test fun stableForegroundAccepted() { assertTrue(check(requested)) }
    @Test fun lostOrChangedWindowRejected() {
        assertFalse(check(null))
        assertFalse(check(requested.copy(windowId=8)))
        assertFalse(check(requested.copy(packageName="net.metaquotes.metatrader5")))
    }
    @Test fun movedOrResizedWindowRejected() {
        assertFalse(check(requested.copy(bounds=FusionScreenRect(0,20,720,1600))))
    }
    @Test fun delayedOrReversedTimestampRejected() {
        assertFalse(check(requested,4001L))
        assertFalse(check(requested,999L))
    }
}
