package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

/** Sanitized manually transcribed UI evidence from owner screenshots,
 * 691x1536; not live OCR or device interaction tests. */
class FusionMt5OwnerScreenFixtureTest {
    private fun line(s: String,l: Int,t: Int,r: Int,b: Int)=
        FusionLocatedText(s,FusionScreenRect(l,t,r,b))
    private val title=line("Групповые операции",194,1144,497,1174)
    private val all=line("Закрыть все позиции",30,1256,341,1288)
    private val losses=line("Закрыть убыточные позиции",30,1359,452,1390)
    @Test fun ownerTradeHeaderAndAmounts() {
        assertTrue(FusionCloseEvidence.isTradeTitle("Торговля"))
        assertTrue(FusionCloseEvidence.isPositionsTitle("Позиции"))
        assertEquals(-0.86,FusionCloseEvidence.usdTotal("-0.86 USD","RED")!!,0.0)
        assertEquals(-0.41,FusionCloseEvidence.usdTotal("-0.41 USD","RED")!!,0.0)
    }
    @Test fun ownerBulkMenuOnlySelectsAllPositions() {
        assertEquals(all.bounds,FusionCloseEvidence.closeAllBounds(listOf(title,all,losses),691,1536))
        assertNull(FusionCloseEvidence.closeAllBounds(listOf(title,losses),691,1536))
        assertNull(FusionCloseEvidence.closeAllBounds(listOf(all,losses),691,1536))
        assertNull(FusionCloseEvidence.closeAllBounds(listOf(title,all,all,losses),691,1536))
        assertNull(FusionCloseEvidence.closeAllBounds(listOf(title,all,losses.copy(bounds=all.bounds)),691,1536))
    }
    @Test fun fiveOrderLossOnReportedScreens() {
        for (count in 0..30) {
            val limit=FusionCloseEvidence.lossTarget(5)
            assertEquals(5.0,limit,0.0)
            assertTrue(-7.17<=-limit)
            assertTrue(-40.0<=-limit)
            assertTrue(-5.82<=-limit)
            assertFalse(-4.99<=-limit)
        }
    }
}
