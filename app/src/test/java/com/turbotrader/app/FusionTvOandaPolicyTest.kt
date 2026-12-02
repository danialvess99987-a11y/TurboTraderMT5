package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionTvOandaPolicyTest {
    private fun row(provider: String, symbol: String = "XAUUSD", key: String = provider) =
        FusionTvSearchRow(key, provider, symbol, true, true, isRowClickable = true)

    @Test fun screenshotGoldSearchChoosesOnlyOandaNotIceVantageForexcom() {
        val screenshotRows = listOf(
            row("ICE", key="row-1"),
            row("OKX", "XAUUSDT.P", "row-2"),
            row("Bybit", "XAUUSDT.P", "row-3"),
            row("Vantage", key="row-4"),
            row("FOREXCOM", key="row-5"),
            row("OANDA", key="row-6"),
            row("Capital.com", key="row-7"),
            row("FXCM", key="row-8"),
            row("IC", key="row-9")
        )
        val choice = FusionTvOandaPolicy.selectUniqueRow("XAUUSD", screenshotRows)
        assertEquals(FusionTvSourceStatus.MATCH, choice.status)
        assertEquals("row-6", choice.row?.rowKey)
        assertEquals("OANDA:XAUUSD", FusionTvOandaPolicy.requiredChartTicker("XAUUSD"))
    }

    @Test fun anotherProviderNeverActsAsFallback() {
        val choice = FusionTvOandaPolicy.selectUniqueRow(
            "XAUUSD", listOf(row("ICE"), row("FOREXCOM"), row("Vantage"))
        )
        assertEquals(FusionTvSourceStatus.NOT_IN_VISIBLE_RESULTS, choice.status)
        assertNull(choice.row)
    }

    @Test fun partialSearchStringAndCryptoPerpetualNeverMatchGold() {
        val rows = listOf(row("OANDA", "XAUU", "partial"),
            row("OANDA", "XAUUSDT.P", "perpetual"))
        assertEquals(FusionTvSourceStatus.NOT_IN_VISIBLE_RESULTS,
            FusionTvOandaPolicy.selectUniqueRow("XAUUSD", rows).status)
    }

    @Test fun multipleOandaRowsAreAmbiguous() {
        val choice = FusionTvOandaPolicy.selectUniqueRow(
            "XAUUSD", listOf(row("OANDA", key="a"), row("OANDA", key="b"))
        )
        assertEquals(FusionTvSourceStatus.AMBIGUOUS_ROWS, choice.status)
    }

    @Test fun competingProviderInsideSameRowIsNotSafeToTap() {
        val mixed = row("OANDA").copy(hasCompetingProviderInSameRow = true)
        assertEquals(FusionTvSourceStatus.AMBIGUOUS_ROWS,
            FusionTvOandaPolicy.selectUniqueRow("XAUUSD", listOf(mixed)).status)
    }

    @Test fun invisibleOrDisabledRowCannotBeSelected() {
        val invisible = row("OANDA").copy(isVisible = false)
        assertEquals(FusionTvSourceStatus.NOT_ACTIONABLE,
            FusionTvOandaPolicy.selectUniqueRow("XAUUSD", listOf(invisible)).status)
    }

    @Test fun exactOandaProviderTokenRequired() {
        assertFalse(FusionTvOandaPolicy.verifiedSearchRow("XAUUSD", "OANDA FX", "XAUUSD"))
        assertFalse(FusionTvOandaPolicy.verifiedSearchRow("XAUUSD", "OANDA-Demo", "XAUUSD"))
        assertFalse(FusionTvOandaPolicy.verifiedSearchRow("XAUUSD", "OAND", "XAUUSD"))
        assertTrue(FusionTvOandaPolicy.verifiedSearchRow("XAUUSD", " OANDA ", "xauusd"))
    }

    @Test fun chartProofRejectsUnqualifiedOrWrongSourceTicker() {
        for (chart in listOf("XAUUSD", "ICE:XAUUSD", "FOREXCOM:XAUUSD",
            "OANDA:XAGUSD", "OANDA:XAUUSDT.P")) {
            assertFalse(FusionTvOandaPolicy.verifiedChartTicker("XAUUSD", chart))
        }
        assertTrue(FusionTvOandaPolicy.verifiedChartTicker("XAUUSD", "oanda:xauusd"))
    }

    @Test fun chartProofMustBeConfirmedAndFresh() {
        val p = FusionTvChartSourceProof.fromObservedChartLabels(
            "OANDA", "XAUUSD", frameId=41L, windowId=7,
            observedAtMs=1000, screenConfirmed=true
        )!!
        assertTrue(p.matches("XAUUSD",41L,2400))
        assertFalse(p.matches("XAUUSD",41L,2600))
        assertFalse(p.matches("EURUSD",41L,1100))
        assertFalse(FusionTvChartSourceProof.fromObservedChartLabels(
            "OANDA","XAUUSD",41L,7,1000,false
        )!!.matches("XAUUSD",41L,1100))
    }

    @Test fun customUserSymbolCanOnlyBeUsedIfOandaReallyHasRow() {
        assertEquals("OANDA:CUSTOMUSD", FusionTvOandaPolicy.requiredChartTicker("CUSTOMUSD"))
        assertEquals(FusionTvSourceStatus.NOT_IN_VISIBLE_RESULTS,
            FusionTvOandaPolicy.selectUniqueRow("CUSTOMUSD", emptyList()).status)
    }

    @Test fun trueOandaMissingRequiresProvenExhaustedResultList() {
        val missing = FusionTvOandaPolicy.selectUniqueRow(
            "XAUUSD", listOf(row("ICE"), row("Vantage")), resultListExhausted = true
        )
        assertEquals(FusionTvSourceStatus.OANDA_MISSING, missing.status)
    }

    @Test fun oandaRowWithOnlyPlusChildClickableIsNotActionable() {
        val plusOnly = row("OANDA").copy(isRowClickable = false)
        assertEquals(FusionTvSourceStatus.NOT_ACTIONABLE,
            FusionTvOandaPolicy.selectUniqueRow("XAUUSD", listOf(plusOnly)).status)
    }

    @Test fun missingOandaBelowFoldIsNotMisreportedAsMissingBrokerInstrument() {
        val scannedPortion = listOf(row("ICE"), row("FOREXCOM"))
        assertEquals(FusionTvSourceStatus.NOT_IN_VISIBLE_RESULTS,
            FusionTvOandaPolicy.selectUniqueRow("XAUUSD", scannedPortion).status)
    }

    @Test fun chartProofCannotBeCreatedFromBareOrOtherBrokerTicker() {
        assertNull(FusionTvChartSourceProof.fromObservedChartLabels(
            "", "XAUUSD", 41L, 7, 1000L, true))
        assertNull(FusionTvChartSourceProof.fromObservedChartLabels(
            "ICE", "XAUUSD", 41L, 7, 1000L, true))
        assertNull(FusionTvChartSourceProof.fromObservedChartLabels(
            "OANDA", "OANDA:XAUUSD", 41L, 7, 1000L, true))
    }

    @Test fun sourceProofOnlyMatchesItsOwnObservationFrame() {
        val p = FusionTvChartSourceProof.fromObservedChartLabels(
            "OANDA","XAUUSD",41L,7,1000L,true)!!
        assertFalse(p.matches("XAUUSD",null,1100L))
        assertFalse(p.matches("XAUUSD",42L,1100L))
        assertTrue(p.matches("XAUUSD",41L,1100L))
    }
}
