package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionOandaChartAuditTest {
    @Test fun distinguishesSearchRowFromPostNavigationText() {
        val a=FusionOandaSourceAudit(listOf("XAUUSD","GBPUSD","USOIL"))
        assertTrue(a.record("XAUUSD",FusionOandaSourceAudit.Result.CHART_TEXT_FOUND))
        assertTrue(a.record("GBPUSD",FusionOandaSourceAudit.Result.CHART_TEXT_UNVERIFIED))
        assertTrue(a.record("USOIL",FusionOandaSourceAudit.Result.UNVERIFIED))
        assertTrue(a.complete)
        assertTrue(a.summary().contains("qator bor: 2; grafik OCR mos: 1"))
        assertTrue(a.summary().contains("GBPUSD: qator bor, grafik OCR noaniq"))
    }
}
