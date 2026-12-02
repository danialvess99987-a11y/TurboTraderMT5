package com.turbotrader.app

/** Logical deadline is independent from physical completion. A single
 * request may time out once and drain once; old callbacks are duplicates. */
internal class FusionNativeCaptureLifecycle(
    private val startedAt: Long,
    private val timeoutMs: Long
) {
    enum class Outcome { ACCEPT, EXPIRED, DUPLICATE }
    private var expired = false
    private var drained = false

    @Synchronized fun accepting(now: Long): Boolean =
        !expired && !drained && startedAt >= 0 && timeoutMs > 0 &&
            now >= startedAt && now-startedAt < timeoutMs

    @Synchronized fun timeout(): Boolean {
        if (drained || expired) return false
        expired=true
        return true
    }

    @Synchronized fun complete(now: Long): Outcome {
        if (drained) return Outcome.DUPLICATE
        val valid = accepting(now)
        drained=true
        return if (valid) Outcome.ACCEPT else Outcome.EXPIRED
    }
}
