package com.turbotrader.app

/** One read-only inspection: open -> physically drain -> verify -> read ->
 * close -> physically drain -> verify. The result is not published until exit.
 * All calls must be serialized on the main thread by the Android adapter.
 */
internal class FusionInspectionSequence(
    private val brain: FusionChartInspectionBrain,
    private val totalTimeoutMs: Long = 12_000L
) {
    enum class Phase { IDLE, OPENING, READING, CLOSING, COMPLETE, FAILED }
    var phase = Phase.IDLE
        private set
    var reason = ""
        private set
    private var original: FusionChartInspectionFrame? = null
    private var pending: FusionChartInspectionCommand? = null
    private var drainedAt = -1L
    private var startedAt = -1L
    private var lastFrameId = -1L
    private var candidate: FusionInspectedOhlc? = null

    val physicalPending: Boolean get() = pending != null
    val result: FusionInspectedOhlc? get() = if (phase == Phase.COMPLETE) candidate else null

    fun start(frame: FusionChartInspectionFrame, now: Long,
              send: (FusionChartInspectionCommand) -> Boolean): Boolean {
        if (phase != Phase.IDLE || physicalPending) return false
        val command = brain.propose(frame,now,FusionChartInspectionCommand.Action.LONG_PRESS_CANDLE)
            ?: return false
        original=frame; startedAt=now; lastFrameId=frame.frameId
        phase=Phase.OPENING
        return dispatch(command,send)
    }

    private fun dispatch(cmd: FusionChartInspectionCommand,
                         send: (FusionChartInspectionCommand) -> Boolean): Boolean {
        pending=cmd; drainedAt=-1L
        val sent = try { send(cmd) } catch (_: RuntimeException) { false }
        if (!sent) {
            pending=null
            fail("gesture-dispatch-rejected")
        }
        return sent
    }

    fun gestureFinished(cmd: FusionChartInspectionCommand, ok: Boolean, now: Long) {
        if (pending != cmd) return
        pending=null
        drainedAt=now
        if (!ok && phase != Phase.FAILED) fail("gesture-cancelled")
    }

    fun observe(frame: FusionChartInspectionFrame, ohlcLabels: List<String>, now: Long,
                send: (FusionChartInspectionCommand) -> Boolean) {
        tick(now)
        if (phase !in setOf(Phase.OPENING,Phase.READING,Phase.CLOSING) ||
            physicalPending || drainedAt < 0 || frame.capturedAtMs <= drainedAt ||
            frame.frameId <= lastFrameId || frame.capturedAtMs > now) return
        val initial = original ?: run { fail("missing-original"); return }
        if (frame.app != initial.app || frame.windowId != initial.windowId ||
            frame.symbol != initial.symbol || frame.timeframe != initial.timeframe ||
            frame.plot != initial.plot) {
            fail("chart-changed"); return
        }
        lastFrameId=frame.frameId
        if (phase == Phase.OPENING || phase == Phase.CLOSING) {
            when (brain.observe(frame,now)) {
                FusionChartInspectionBrain.Status.FAILED -> { fail("inspection-not-confirmed"); return }
                FusionChartInspectionBrain.Status.CONFIRMED -> {
                    if (phase == Phase.CLOSING) { phase=Phase.COMPLETE; return }
                    phase=Phase.READING
                }
                else -> return
            }
        }
        if (phase != Phase.READING) return
        val read = FusionOhlcInspectionParser.parse(frame,ohlcLabels,now) ?: return
        val exit = brain.propose(frame,now,FusionChartInspectionCommand.Action.TAP_TO_EXIT)
            ?: run { fail("exit-not-authorized"); return }
        candidate=read
        phase=Phase.CLOSING
        dispatch(exit,send)
    }

    fun tick(now: Long) {
        if (phase !in setOf(Phase.OPENING,Phase.READING,Phase.CLOSING)) return
        if (now < startedAt || now-startedAt > totalTimeoutMs ||
            brain.tick(now) == FusionChartInspectionBrain.Status.FAILED)
            fail("inspection-timeout")
    }

    fun fail(why: String) {
        phase=Phase.FAILED; reason=why; candidate=null
        brain.fail()
        // A logical timeout must not declare an Android gesture drained.
    }

    fun reset(): Boolean {
        if (physicalPending || phase in setOf(Phase.OPENING,Phase.READING,Phase.CLOSING))
            return false
        brain.reset()
        phase=Phase.IDLE; reason=""; original=null; candidate=null
        drainedAt=-1L; startedAt=-1L; lastFrameId=-1L
        return true
    }
}
