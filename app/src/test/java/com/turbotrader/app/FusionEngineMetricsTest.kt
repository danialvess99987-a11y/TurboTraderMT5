package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.concurrent.thread

class FusionEngineMetricsTest {
    private val stage = FusionEngineMetrics.Stage.LEGACY_TOTAL

    @Test fun emptySamplesDoNotFabricateTimings() {
        val s = FusionEngineMetrics().snapshot(stage)
        assertEquals(0, s.samples)
        assertNull(s.p50Ms)
        assertNull(s.p95Ms)
        assertNull(s.maxMs)
    }

    @Test fun computesNearestRankPercentiles() {
        val m = FusionEngineMetrics()
        for (i in 1L..20L) assertTrue(m.record(stage, 100L, 100L + i))
        assertEquals(FusionEngineMetrics.Stats(20, 10L, 19L, 20L, 0L), m.snapshot(stage))
    }

    @Test fun boundedWindowDropsOldestAndSeparatesTimeouts() {
        val m = FusionEngineMetrics(3)
        for (i in listOf(999L, 1L, 2L, 3L)) m.record(stage, 0L, i)
        m.timeout(stage)
        assertEquals(FusionEngineMetrics.Stats(3, 2L, 3L, 3L, 1L), m.snapshot(stage))
        assertEquals(0L, m.snapshot(FusionEngineMetrics.Stage.DIAGNOSTIC_TOTAL).timeouts)
    }

    @Test fun invalidClockDoesNotPolluteMeasurements() {
        val m = FusionEngineMetrics()
        assertFalse(m.record(stage, 10L, 9L))
        assertFalse(m.record(stage, -1L, 10L))
        assertEquals(0, m.snapshot(stage).samples)
    }

    @Test fun concurrentRecordAndTimeoutRemainBounded() {
        val m = FusionEngineMetrics(16)
        val workers = List(4) {
            thread {
                repeat(100) { m.record(stage, 0L, 1L); m.timeout(stage) }
            }
        }
        workers.forEach { it.join() }
        assertEquals(FusionEngineMetrics.Stats(16, 1L, 1L, 1L, 400L), m.snapshot(stage))
    }
}
