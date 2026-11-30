package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class VisionGuardTest {
    @Test fun recognizesActualHeader() {
        assertEquals(VisionGuard.Header("USOILm", "M5"), VisionGuard.header(listOf("USOILm ▼ M5", "Crude Oil"), listOf("M5")))
        assertEquals(VisionGuard.Header("XAUUSDm", "M5"), VisionGuard.header(listOf("XAUUSDm", "Gold vs US Dollar"), listOf("M5")))
    }
    @Test fun rejectsAmbiguousHeader() {
        assertNull(VisionGuard.header(listOf("USOILm", "XAUUSDm"), listOf("M5")))
        assertNull(VisionGuard.header(listOf("Crude Oil"), listOf("M5")))
        assertNull(VisionGuard.header(listOf("USOILm M1"), listOf("M5")))
        assertNull(VisionGuard.header(listOf("USOILm"), emptyList()))
    }
    @Test fun parsesSplitPriceAndRejectsNoise() {
        assertEquals(3647.403, VisionGuard.price("SELL 3647.40 3")!!, 0.000001)
        assertEquals(82.936, VisionGuard.price("BUY 82,93 6")!!, 0.000001)
        assertNull(VisionGuard.price("SELL"))
        assertNull(VisionGuard.price("3647.40 3.2"))
        assertNull(VisionGuard.price("82.9O"))
    }
    @Test fun refusesMissingOrInvalidQuote() {
        assertNotNull(VisionGuard.quote(82.922, 82.936, 0.01))
        assertNull(VisionGuard.quote(0.0, 82.936, 0.01))
        assertNull(VisionGuard.quote(82.936, 82.922, 0.01))
        assertNull(VisionGuard.quote(82.922, 82.936, 0.0))
        assertNull(VisionGuard.quote(82.922, 3655.48, 0.01))
    }
    @Test fun validatesAppFrameAndExecutionLock() {
        assertTrue(VisionGuard.isMt5Package("net.metaquotes.metatrader5"))
        assertFalse(VisionGuard.isMt5Package("com.fake.metatrader5"))
        assertTrue(VisionGuard.frameFresh(1000L, 2000L))
        assertFalse(VisionGuard.frameFresh(1000L, 4000L))
        assertFalse(VisionGuard.frameFresh(2000L, 1000L))
        assertFalse(VisionGuard.AUTOMATED_EXECUTION)
    }
}
