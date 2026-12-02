package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionMt5RowGeometryTest {
    private data class Row(val label: String, val bounds: FusionScreenRect)
    private fun row(label: String, y: Int, h: Int = 12) =
        Row(label, FusionScreenRect(10,y,110,y+h))
    private fun select(vararg rows: Row) =
        FusionMt5RowGeometry.select("XAUUSDm", rows.toList(), { it.label }, { it.bounds })

    @Test fun nearbyDistinctRowsRemainIndependent() {
        val target = row("XAUUSDm", 101)
        assertEquals(target, select(row("EURUSDm", 115), target))
    }

    @Test fun overlappingSameLabelObservationsChooseSmallerRectangle() {
        val target = row("XAUUSDm", 102)
        assertEquals(target, select(row("XAUUSDm",100,20),target))
    }

    @Test fun separatedDuplicateTargetsRemainAmbiguous() {
        assertNull(select(row("XAUUSDm",100),row("XAUUSDm",115)))
    }

    @Test fun conflictingOverlappingLabelCannotBeDiscarded() {
        assertNull(select(row("XAUUSDm",100),row("EURUSDm",105)))
    }

    @Test fun similarTickerAndMissingTargetAreNotSelected() {
        assertNull(select(row("XAUUSD",100),row("XAUUSDM",120)))
    }

    @Test fun invalidTargetGeometryIsRejected() {
        assertNull(select(row("XAUUSDm",100,0)))
    }
}
