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
        assertTrue(VisionGuard.AUTOMATED_EXECUTION)
    }
    @Test fun screenshot52728RegionalOcr() {
        assertEquals(VisionGuard.Header("XAGUSDm", "M5"), VisionGuard.header(listOf("XAGUSDm ▾ M5\nSilver vs US Dollar"), listOf("M5")))
        assertEquals(43.563, VisionGuard.sidePrice("SELL\n43.56 3", "SELL")!!, 0.000001)
        assertEquals(43.574, VisionGuard.sidePrice("BUY\n43.57 4", "BUY")!!, 0.000001)
        assertEquals(0.01, VisionGuard.lot("⌄ 0.01 ⌃")!!, 0.000001)
        assertNull(VisionGuard.sidePrice("BUY 43.574", "SELL"))
        assertNull(VisionGuard.lot("0.01 0.02"))
        assertEquals(6, VisionGuard.chartRegions.size)
    }
    @Test fun adjacentSymbolAndTimeframe() {
        assertEquals(VisionGuard.Header("XAGUSDm", "M5"), VisionGuard.header(listOf("XAGUSDmM5"), listOf("M5")))
        assertNull(VisionGuard.header(listOf("XAGUSDmM5"), listOf("M15")))
        assertNull(VisionGuard.header(listOf("XAGUSDm", "USOILm"), listOf("M5")))
    }
    @Test fun sameBaseWithMissingOcrSuffix() {
        assertEquals(VisionGuard.Header("XAUUSDm", "M5"),
            VisionGuard.header(listOf("XAUUSD M5", "XAUUSDm"), listOf("M5")))
        assertEquals(VisionGuard.Header("XAGUSDm", "M5"),
            VisionGuard.header(listOf("XAGUSD M5", "XAGUSDm M5"), listOf("M5")))
        assertEquals(VisionGuard.Header("XAUUSD", "M5"),
            VisionGuard.header(listOf("XAUUSD M5"), listOf("M5")))
        assertNull(VisionGuard.header(listOf("XAUUSD M5", "XAGUSDm"), listOf("M5")))
        assertNull(VisionGuard.header(listOf("XAUUSD M5", "XAUUSDm M1"), listOf("M5")))
        assertTrue(VisionGuard.sameInstrument(VisionGuard.Header("XAUUSD", "M5"), VisionGuard.Header("XAUUSDm", "M5")))
        assertFalse(VisionGuard.sameInstrument(VisionGuard.Header("XAGUSD", "M5"), VisionGuard.Header("XAUUSDm", "M5")))
    }
    @Test fun exactAssetNavigation() {
        assertEquals("XAUUSD", VisionGuard.exactBase("XAUUSDm"))
        assertEquals("USOIL", VisionGuard.exactBase("USOIL"))
        assertNull(VisionGuard.exactBase("XAUUSDm extra"))
        assertNull(VisionGuard.exactBase("BTCJPYm"))
    }
    @Test fun fixedBasketLimitAndScreenPriority() {
        assertEquals(6.0, VisionGuard.basketLimit(2.0, 3), 0.0)
        assertEquals(1.5, VisionGuard.basketLimit(0.5, 3), 0.0)
        assertEquals("SL", VisionGuard.threshold(-6.0, 1.5, 6.0))
        assertEquals("TP", VisionGuard.threshold(1.5, 1.5, 6.0))
        assertNull(VisionGuard.threshold(-5.99, 1.5, 6.0))
        assertEquals("QUOTES", VisionGuard.explicitPage("Котировки", "BTCUSDm XAUUSDm USDJPYm"))
        assertEquals("MESSAGES", VisionGuard.explicitPage("KaMol7775 MQID", "Algo Trading"))
        assertEquals("HISTORY", VisionGuard.explicitPage("История", "Прибыль"))
        assertEquals("TRADE", VisionGuard.explicitPage("Торговля", "USDJPYm"))
        assertNull(VisionGuard.explicitPage("M5", "XAUUSDm"))
        assertEquals(-6.23, VisionGuard.accountPnl(listOf("−6.23 USD"))!!, 0.00001)
        assertEquals(-1340.34, VisionGuard.accountPnl(listOf("-1 340.34 USD"))!!, 0.00001)
        assertNull(VisionGuard.accountPnl(listOf("52.22", "USDJPYm")))
        assertNull(VisionGuard.accountPnl(listOf("-6.23 USD", "-6.20 USD")))
        assertTrue(VisionGuard.isCloseAllLabel("Закрыть все позиции"))
        assertFalse(VisionGuard.isCloseAllLabel("Закрыть убыточные позиции"))
    }
    @Test fun screenshot52792FloatingLossAndCloseThreshold() {
        val loss = VisionGuard.strictMoney("−26.41")!!
        assertEquals(-26.41, loss, 0.000001)
        assertEquals(-26.41, VisionGuard.floatingPill(loss, "−26.41", "RED")!!, 0.000001)
        assertEquals("SL", VisionGuard.threshold(loss, 1.5, 6.0))
        assertEquals("SL", VisionGuard.threshold(VisionGuard.accountPnl(listOf("-26.41 USD"))!!, 1.5, 6.0))
        assertNull(VisionGuard.floatingPill(52.22, "52.22", "GRAY"))
        assertNull(VisionGuard.floatingPill(-26.41, "-26.41", "BLUE"))
        assertNull(VisionGuard.strictMoney("0.027727"))
        assertNull(VisionGuard.strictMoney("52.22 26.41"))
    }
}
