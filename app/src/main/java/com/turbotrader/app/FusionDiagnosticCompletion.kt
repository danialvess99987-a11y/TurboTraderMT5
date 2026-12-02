package com.turbotrader.app

/** Separate the caller's deadline from the physical resource's lifetime.
 * A timeout rejects further evidence without declaring the resource drained. */
internal class FusionDiagnosticCompletion(
    private val startedAtMs: Long = 0L,
    private val timeoutMs: Long = 5_000L
) {
    private enum class State { WAITING, TIMED_OUT, DRAINED }
    private var state = State.WAITING

    /** Reject expired evidence even if the main-thread watchdog is delayed. */
    @Synchronized fun isAccepting(nowMs: Long = startedAtMs): Boolean =
        state == State.WAITING && nowMs >= startedAtMs && timeoutMs > 0 &&
            nowMs - startedAtMs < timeoutMs

    /** True exactly once if failure must be reported to the caller. */
    @Synchronized fun timeout(): Boolean {
        if (state != State.WAITING) return false
        state = State.TIMED_OUT
        return true
    }

    /** True only if completion is the first terminal report. */
    @Synchronized fun drained(): Boolean {
        val notify = state == State.WAITING
        state = State.DRAINED
        return notify
    }
}
