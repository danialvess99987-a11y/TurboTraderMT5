package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionTvTimeframeControlTest {
    @Test fun exactMinuteLabels() {
        assertTrue(FusionTvTimeframeControl.matches("M1",listOf("1m")))
        assertTrue(FusionTvTimeframeControl.matches("M5",listOf("5m","M5")))
        assertTrue(FusionTvTimeframeControl.matches("M15",listOf("15 minutes")))
    }
    @Test fun monthIsNotMinute() {
        assertFalse(FusionTvTimeframeControl.matches("M1",listOf("1M")))
        assertFalse(FusionTvTimeframeControl.matches("M5",listOf("5M")))
    }
    @Test fun conflictingAndUnsupportedLabelsRejected() {
        assertFalse(FusionTvTimeframeControl.matches("M5",listOf("5m","Buy")))
        assertFalse(FusionTvTimeframeControl.matches("M5",listOf("15m")))
        assertFalse(FusionTvTimeframeControl.matches("H1",listOf("1h")))
        assertFalse(FusionTvTimeframeControl.matches("M1",emptyList()))
    }
    @Test fun contextMustExplicitlyReferToIntervals() {
        assertTrue(FusionTvTimeframeControl.isIntervalContext(listOf("Timeframe")))
        assertFalse(FusionTvTimeframeControl.isIntervalContext(listOf("5m","Chart")))
    }
    @Test fun duplicateMatchingControlsRejected() {
        assertNull(FusionTvTimeframeControl.unique("M5",listOf("5m","M5")) { listOf(it) })
        assertEquals("5m",FusionTvTimeframeControl.unique("M5",listOf("1m","5m","15m")) { listOf(it) })
    }
}
