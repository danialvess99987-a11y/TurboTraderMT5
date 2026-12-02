package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionMarketRankingTest {
    private val bases = listOf("BTCUSD","ETHBTC","XAUUSD","USOIL",
        "XAGUSD","EURUSD","USDJPY","GBPUSD")
    private val now = 100_000L

    private fun frame(
        tf: String,
        fast: Double = 104.0,
        slow: Double = 100.0,
        atr: Double = 2.0,
        asOf: Long = now
    ) = FusionIndicatorSnapshot(tf, asOf, fast, slow, 62.0, 32.0, atr)

    private fun reading(
        base: String,
        quotedAt: Long = now,
        ask: Double = 101.2,
        bid: Double = 101.0,
        slippage: Double = 0.05,
        commission: Double = 0.01,
        frames: List<FusionIndicatorSnapshot> =
            listOf(frame("M1"), frame("M5"), frame("M15"))
    ) = FusionMarketReading(
        baseSymbol = base, mt5Symbol = base + "m",
        quoteAsOfMs = quotedAt, bid = bid, ask = ask,
        estimatedSlippagePrice = slippage,
        commissionPriceEquivalent = commission,
        frames = frames, sourceLabel = "test-fixture"
    )

    private fun rank(
        inputs: List<FusionMarketReading>,
        symbols: List<String> = bases,
        available: Set<String> = bases.map { it + "m" }.toSet()
    ) = FusionMarketRanking.evaluate(inputs, symbols, available, now)

    @Test fun evaluatesAllEightConfiguredAssetsWithoutHiddenWhitelist() {
        val all = rank(bases.map(::reading))
        assertEquals(8, all.size)
        assertTrue(all.all { it.hasUsableEvidence })
        assertEquals(bases.toSet(), all.map { it.baseSymbol }.toSet())
    }

    @Test fun customUserConfiguredSymbolIsNotSecretlyBlocked() {
        val x = rank(listOf(reading("CUSTOMUSD")), listOf("CUSTOMUSD"), setOf("CUSTOMUSDm"))
        assertEquals(FusionDataStatus.READY, x.single().status)
    }

    @Test fun staleQuoteCannotBeReportedAsFresh() {
        val a = rank(listOf(reading("XAUUSD", quotedAt = now - 15_000))).first { it.baseSymbol == "XAUUSD" }
        assertEquals(FusionDataStatus.QUOTE_STALE, a.status)
    }

    @Test fun unknownBrokerInstrumentNeverGetsTradeReadyRank() {
        val a = rank(listOf(reading("XAUUSD")), listOf("XAUUSD"), setOf("GOLD"))
        assertEquals(FusionDataStatus.BROKER_SYMBOL_UNKNOWN, a.single().status)
    }

    @Test fun negativeSpreadAndBadPricesAreRejected() {
        val a = rank(listOf(reading("XAUUSD", ask = 99.0, bid = 101.0)), listOf("XAUUSD"))
        assertEquals(FusionDataStatus.BAD_QUOTE, a.single().status)
    }

    @Test fun missingM1IsReportedNotGuessed() {
        val a = rank(listOf(reading("XAUUSD",
            frames = listOf(frame("M5"), frame("M15")))), listOf("XAUUSD"))
        assertEquals(FusionDataStatus.MISSING_TIMEFRAME, a.single().status)
    }

    @Test fun missingOrDuplicateTimeframeFailsClosed() {
        val a = rank(listOf(reading("XAUUSD",
            frames = listOf(frame("M1"), frame("M5"), frame("M5"), frame("M15")))),
            listOf("XAUUSD"))
        assertEquals(FusionDataStatus.MISSING_TIMEFRAME, a.single().status)
    }

    @Test fun indicatorTimestampMustBeCurrent() {
        val a = rank(listOf(reading("XAUUSD", frames = listOf(
            frame("M1"), frame("M5", asOf = now - 70_000), frame("M15")))),
            listOf("XAUUSD"))
        assertEquals(FusionDataStatus.INDICATORS_STALE, a.single().status)
    }

    @Test fun oppositeM15AndM5TrendsYieldNoAlignedSignal() {
        val a = rank(listOf(reading("XAUUSD", frames = listOf(
            frame("M1"), frame("M5", fast = 99.0, slow = 100.0),
            frame("M15")))), listOf("XAUUSD"))
        assertEquals(FusionDataStatus.NO_ALIGNED_TREND, a.single().status)
        assertEquals(FusionTradeSide.NONE, a.single().side)
    }

    @Test fun lowCostScoresBetterThanHighCostWithSameMarketEvidence() {
        val cheap = reading("XAUUSD", ask = 101.1, bid = 101.0)
        val expensive = reading("EURUSD", ask = 101.9, bid = 101.0)
        val a = rank(listOf(cheap, expensive), listOf("XAUUSD","EURUSD"))
        assertEquals("XAUUSD", a.first().baseSymbol)
        assertTrue(a.first().score > a.last().score)
    }

    @Test fun noQuoteForConfiguredAssetIsExplicitMissingData() {
        val a = rank(emptyList(), listOf("XAUUSD"))
        assertEquals(FusionDataStatus.NO_MARKET_READING, a.single().status)
        assertFalse(a.single().hasUsableEvidence)
    }

    @Test fun unrelatedExtraSymbolsDoNotCreateNewTradeCandidates() {
        val a = rank(listOf(reading("XAUUSD"),reading("OTHERUSD")), listOf("XAUUSD"),
            setOf("XAUUSDm","OTHERUSDm"))
        assertEquals(listOf("XAUUSD"), a.map { it.baseSymbol })
    }

    @Test fun scoreIsRelativeNotProbabilityOrTradeCommand() {
        val result = rank(listOf(reading("XAUUSD")), listOf("XAUUSD")).single()
        assertTrue(result.score in 0..100)
        assertEquals(FusionDataStatus.READY, result.status)
        assertEquals("relative-opportunity-score-not-trade-authorization", result.reason)
    }

    @Test fun settingsAreExplicitAndDoNotRestrictTradeCountOrAccountType() {
        val opts = FusionScannerSettings(quoteMaxAgeMs = 20000, indicatorMaxAgeMs = 80000)
        val result = FusionMarketRanking.evaluate(
            listOf(reading("XAUUSD", quotedAt = now - 15000)),
            listOf("XAUUSD"), setOf("XAUUSDm"), now, opts
        )
        assertEquals(FusionDataStatus.READY, result.single().status)
    }

    @Test fun duplicateReadingsFromDifferentSourcesAreNotSilentlyUsed() {
        val normal=reading("XAUUSD")
        val conflicting=reading("XAUUSD",quotedAt=now-1000,ask=101.9)
            .copy(sourceLabel="other-provider")
        val ranked=rank(listOf(normal,conflicting),listOf("XAUUSD"))
        assertEquals(FusionDataStatus.AMBIGUOUS_READINGS,ranked.single().status)
        assertEquals(FusionTradeSide.NONE,ranked.single().side)
    }
}
