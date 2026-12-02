package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionDeviceAuditReportTest {
    @Test fun reportDistinguishesObservedFailedAndUntestedTargets() {
        val a=FusionTimeframeAudit(listOf("XAUUSD","EURUSD"))
        val target=FusionScanTarget("XAUUSD","M15")
        assertTrue(a.recordObservation(target,FusionAuditChartObservation(target,9L,100L,
            listOf(FusionIndicatorAuditRow("RSI",14,55.0))),120L))
        assertTrue(a.record(FusionScanTarget("XAUUSD","M5"),false,"interval timeout"))
        val report=a.detailedReport()
        assertTrue(report.contains("XAUUSD M15 | TEXT_MATCH"))
        assertTrue(report.contains("capture_to_accept_ms=20"))
        assertTrue(report.contains("RSI(14)=55.0"))
        assertTrue(report.contains("XAUUSD M5 | UNVERIFIED | interval timeout"))
        assertTrue(report.contains("EURUSD M1 | NOT_TESTED"))
        assertTrue(report.contains("geometry_candidate").not())
        assertEquals(6,report.lines().count { it.startsWith("XAUUSD ") || it.startsWith("EURUSD ") })
    }
    @Test fun missingSourceIsNotAConfirmedMatch() {
        val a=FusionTimeframeAudit(listOf("USOIL"))
        a.markRemaining("USOIL","source unavailable")
        val report=a.detailedReport()
        assertEquals(3,report.lines().count { it.contains("UNVERIFIED | source unavailable") })
        assertFalse(report.contains("TEXT_MATCH"))
    }
}
