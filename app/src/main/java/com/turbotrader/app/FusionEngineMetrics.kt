package com.turbotrader.app

import java.util.ArrayDeque

/** Bounded local telemetry; no images, prices, identities or network upload.
 * Durations include scheduling latency, not just native computation. */
internal class FusionEngineMetrics(private val capacity: Int = 64) {
    init { require(capacity in 1..1024) }

    enum class Stage {
        LEGACY_SCREENSHOT_CALLBACK, LEGACY_OCR_CALLBACK, LEGACY_ANALYSIS,
        LEGACY_TOTAL, DIAGNOSTIC_TOTAL, DIAGNOSTIC_DRAIN, START_TO_MT5_QUOTE
    }
    data class Stats(val samples: Int, val p50Ms: Long?, val p95Ms: Long?,
                     val maxMs: Long?, val timeouts: Long)
    private val samples = Stage.values().associateWith { ArrayDeque<Long>() }
    private val timeouts = Stage.values().associateWith { 0L }.toMutableMap()

    @Synchronized fun record(stage: Stage, startMs: Long, endMs: Long): Boolean {
        if (startMs < 0 || endMs < startMs) return false
        val buffer = samples.getValue(stage)
        if (buffer.size == capacity) buffer.removeFirst()
        buffer.addLast(endMs - startMs)
        return true
    }

    @Synchronized fun timeout(stage: Stage) {
        val count = timeouts.getValue(stage)
        if (count < Long.MAX_VALUE) timeouts[stage] = count + 1
    }

    @Synchronized fun snapshot(stage: Stage): Stats {
        val sorted = samples.getValue(stage).sorted()
        fun percentile(p: Int): Long? =
            if (sorted.isEmpty()) null else sorted[(p * sorted.size + 99) / 100 - 1]
        return Stats(sorted.size, percentile(50), percentile(95),
            sorted.lastOrNull(), timeouts.getValue(stage))
    }

    fun summary(): String = Stage.values().joinToString(" | ") { stage ->
        val s = snapshot(stage)
        "${stage.name}: n=${s.samples}, p50=${s.p50Ms ?: "-"}, p95=${s.p95Ms ?: "-"}, max=${s.maxMs ?: "-"} ms, timeouts=${s.timeouts}"
    }
}
