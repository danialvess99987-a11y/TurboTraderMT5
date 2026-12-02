package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionTimeframeAuditTest {
    @Test fun recordsThreeExactIntervalsAndDoesNotReuseResults() {
        val a=FusionTimeframeAudit(listOf("XAUUSD","EURUSD"))
        val first=FusionScanTarget("XAUUSD","M15")
        assertEquals(first,a.next("XAUUSD"))
        assertFalse(a.record(FusionScanTarget("XAUUSD","M1"),true,"wrong"))
        assertTrue(a.record(first,true,"OCR mos"))
        assertFalse(a.record(first,true,"duplicate"))
        assertTrue(a.record(FusionScanTarget("XAUUSD","M5"),false,"unverified"))
        assertTrue(a.record(FusionScanTarget("XAUUSD","M1"),true,"OCR mos"))
        assertFalse(a.allMatched("XAUUSD"))
        assertTrue(a.summary().contains("3/6; OCR mos: 2"))
    }
    @Test fun missingSourceMarksOnlyRemainingFramesOfThatAsset() {
        val a=FusionTimeframeAudit(listOf("USOIL","ETHBTC"))
        a.markRemaining("USOIL","source unavailable")
        assertNull(a.next("USOIL"))
        assertEquals(FusionScanTarget("ETHBTC","M15"),a.next("ETHBTC"))
        assertFalse(a.allMatched("USOIL"))
    }
}
