package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionIndicatorAuditTextTest {
    @Test fun preservesObservedPeriodsWithoutInventingSettings() {
        val rows=FusionIndicatorAuditText.read(listOf("EMA 9 104.25","EMA 21 100.1",
            "RSI (14): 60.5","ADX 14 30.0","ATR 14 2.5"))
        assertEquals(5,rows.size)
        assertEquals(listOf(9,21),rows.filter { it.name=="EMA" }.map { it.period })
    }
    @Test fun rejectsDuplicateInvalidAndUnlabeledText() {
        val rows=FusionIndicatorAuditText.read(listOf("EMA 9 104.25","EMA 9 105",
            "RSI 14 101","ATR 14 0","2.50","ADX 14 30"))
        assertEquals(listOf(FusionIndicatorAuditRow("ADX",14,30.0)),rows)
    }
    @Test fun observationCannotBeRelabeledOrReused() {
        val audit=FusionTimeframeAudit(listOf("XAUUSD"))
        val t=FusionScanTarget("XAUUSD","M15")
        val observation=FusionAuditChartObservation(t,1L,100L,
            FusionIndicatorAuditText.read(listOf("RSI 14 60")))
        assertFalse(audit.recordObservation(t,observation,1700L))
        assertTrue(audit.recordObservation(t,observation,101L))
        val next=FusionScanTarget("XAUUSD","M5")
        assertFalse(audit.recordObservation(next,observation,102L))
        assertFalse(audit.recordObservation(next,observation.copy(target=next),102L))
        assertTrue(audit.summary().contains("indikator matni: 1"))
    }
}
