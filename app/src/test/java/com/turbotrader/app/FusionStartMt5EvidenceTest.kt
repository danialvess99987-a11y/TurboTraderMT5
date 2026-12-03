package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionStartMt5EvidenceTest {
    private val quote = FusionStartMt5Evidence.Quote(2321.12, 2321.15)

    private fun frame(symbol: String, interval: String, time: Long, id: Long) =
        FusionAuditChartObservation(FusionScanTarget(symbol, interval), id, time, emptyList())

    @Test fun bothSidesRequireUniqueExplicitPrice() {
        assertEquals(quote, FusionStartMt5Evidence.quote(
            listOf("SELL", "2321.12"), listOf("BUY 2321.15")))
        assertNull(FusionStartMt5Evidence.quote(listOf("SELL 2321.12"), listOf("BUY")))
        assertNull(FusionStartMt5Evidence.quote(listOf("2321.12"), listOf("BUY 2321.15")))
        assertNull(FusionStartMt5Evidence.quote(listOf("SELL", "2321.12", "2321.13"), listOf("BUY 2321.15")))
        assertNull(FusionStartMt5Evidence.quote(listOf("SELL 2321.16"), listOf("BUY 2321.15")))
        assertNull(FusionStartMt5Evidence.quote(listOf("SELL 0"), listOf("BUY 2321.15")))
        assertNull(FusionStartMt5Evidence.quote(listOf("SELL 97,123"), listOf("BUY 97,125")))
        assertNull(FusionStartMt5Evidence.quote(listOf("SELL 2321.1"), listOf("BUY 2321.15")))
        assertNull(FusionStartMt5Evidence.quote(listOf("SELL 2321"), listOf("BUY 2322")))
    }

    @Test fun matchesExactChartAndKeepsEightAssetTimeframesSeparate() {
        val symbols = listOf("BTCUSD", "ETHBTC", "XAUUSD", "USOIL", "XAGUSD", "EURUSD", "USDJPY", "GBPUSD")
        val observations = symbols.flatMapIndexed { index, symbol ->
            listOf("M15", "M5", "M1").mapIndexed { interval, name ->
                val id = index * 3L + interval + 1
                frame(symbol, name, 10_000L + id, id)
            }
        }
        val handoff = FusionStartMt5Evidence(9_000L, 25_000L, observations)
        for (symbol in symbols) {
            val match = requireNotNull(handoff.match(symbol, quote, 25_100L, 25_300L))
            assertEquals(symbol, match.symbol)
            assertEquals(setOf("M1", "M5", "M15"), match.freshTimeframes)
            assertEquals(16_300L, match.elapsedMs)
        }
        assertNull(handoff.match("XAUUSDm", quote, 25_100L, 25_300L))
        assertNull(handoff.match("xauusd", quote, 25_100L, 25_300L))
        assertNull(handoff.match("XAUUSD", quote, 24_999L, 25_300L))
        assertNull(handoff.match("XAUUSD", quote, 25_000L, 27_001L))
        assertNull(handoff.match("XAUUSD", quote, 25_101L, 25_100L))
    }

    @Test fun configuredBrokerTickerUsesOnlyItsOandaAssetAndExactCase() {
        val aliases = mapOf("XAUUSD" to "XAUUSDm", "USOIL" to "WTI.cash")
        val brokerMapping = requireNotNull(FusionBrokerMapping.startMapping(aliases))
        val observations = listOf(
            frame("XAUUSD", "M15", 10_000L, 1), frame("USOIL", "M5", 10_050L, 2),
            frame("EURUSD", "M1", 10_100L, 3))
        val handoff = FusionStartMt5Evidence(9_000L, 10_200L, observations, brokerMapping = brokerMapping)
        val oil = requireNotNull(handoff.match("WTI.cash", quote, 10_300L, 10_400L))
        assertEquals("USOIL", oil.oandaSymbol)
        assertEquals(setOf("M5"), oil.freshTimeframes)
        assertEquals("WTI.cash", oil.symbol)
        assertTrue(handoff.recognizes("WTI.cash"))
        assertFalse(handoff.recognizes("WTI.CASH"))
        assertNull(handoff.match("XAUUSD", quote, 10_300L, 10_400L))
        assertNull(handoff.match("XAUUSDM", quote, 10_300L, 10_400L))
        assertNotNull(handoff.match("EURUSD", quote, 10_300L, 10_400L))
    }

    @Test fun tickerSettingsRejectCollisionsIncludingSameNameDefaults() {
        val defaults = requireNotNull(FusionBrokerMapping.startMapping(emptyMap()))
        assertEquals(FusionScreenClassifier.DEFAULT_SYMBOLS, defaults.keys)
        assertTrue(defaults.all { (base, broker) -> base == broker })
        assertNull(FusionBrokerMapping.startMapping(mapOf("XAUUSD" to "EURUSD")))
        assertNull(FusionBrokerMapping.startMapping(mapOf("XAUUSD" to "gold-m", "XAGUSD" to "gold-m")))
        assertNull(FusionBrokerMapping.startMapping(mapOf("AUDUSD" to "AUDUSDm")))
        for (invalid in listOf("", "WTI cash", "OANDA:XAUUSD", "---")) {
            assertNull(FusionBrokerMapping.startMapping(mapOf("USOIL" to invalid)))
        }
    }

    @Test fun oldOrAmbiguousFramesStayUnverified() {
        val observations = listOf(frame("XAUUSD", "M15", 1_000L, 1),
            frame("XAUUSD", "M5", 25_005L, 2), frame("XAUUSD", "M5", 25_006L, 3),
            frame("XAUUSD", "M1", 25_010L, 4))
        val handoff = FusionStartMt5Evidence(0L, 26_000L, observations)
        val match = requireNotNull(handoff.match("XAUUSD", quote, 26_100L, 26_200L))
        assertEquals(setOf("M1"), match.freshTimeframes)
        assertFalse(handoff.expired(50_010L))
        assertTrue(handoff.expired(50_011L))
        assertNull(handoff.match("XAUUSD", quote, 50_011L, 50_011L))
    }

    @Test fun aFreshChartForAnotherAssetCannotValidateTheActiveMt5Ticker() {
        val observations = listOf(frame("XAUUSD", "M5", 1_000L, 1),
            frame("USOIL", "M5", 25_500L, 2))
        val handoff = FusionStartMt5Evidence(0L, 26_000L, observations)
        assertFalse(handoff.expired(26_200L))
        assertNull(handoff.match("XAUUSD", quote, 26_100L, 26_200L))
        assertNotNull(handoff.match("USOIL", quote, 26_100L, 26_200L))
    }

    @Test fun onlyAnUnambiguousFrameWithAConfiguredTickerKeepsTheHandoffOpen() {
        val observations = listOf(frame("XAUUSD", "M5", 25_500L, 1),
            frame("XAUUSD", "M5", 25_550L, 2), frame("AUDUSD", "M5", 25_600L, 3))
        val handoff = FusionStartMt5Evidence(0L, 26_000L, observations)
        assertTrue(handoff.expired(26_000L))
    }
}
