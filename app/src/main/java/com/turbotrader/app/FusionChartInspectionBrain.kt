package com.turbotrader.app

/** Read-only TradingView inspection policy, based on documented mobile
 * long-press-to-inspect and tap-to-exit interaction. MT5 needs an independently
 * verified adapter; do not apply TradingView gestures to it.
 * Coordinates are WINDOW-LOCAL measured plot coordinates, never display taps.
 */
internal data class FusionChartInspectionFrame(
    val app: FusionApp,
    val symbol: String,
    val timeframe: String,
    val windowId: Int,
    val frameId: Long,
    val capturedAtMs: Long,
    val plot: FusionScreenRect,
    val chartConfirmed: Boolean,
    val clearPlot: Boolean,
    val inspectionVisible: Boolean?,
    val candlePoint: FusionTouchPoint?,
    val sourceProof: FusionTvChartSourceProof?,
    val obstructed: List<FusionScreenRect> = emptyList()
)

internal data class FusionChartInspectionCommand(
    val id: Long,
    val action: Action,
    val windowId: Int,
    val frameId: Long,
    val point: FusionTouchPoint
) {
    enum class Action { LONG_PRESS_CANDLE, TAP_TO_EXIT }
}

internal class FusionChartInspectionBrain {
    enum class Status { IDLE, PROPOSED, WAITING, CONFIRMED, FAILED }
    private var sequence = 0L
    private var proposal: FusionChartInspectionCommand? = null
    private var original: FusionChartInspectionFrame? = null
    private var sentAt = -1L
    var status = Status.IDLE
        private set

    private fun valid(f: FusionChartInspectionFrame, now: Long): Boolean =
        f.app == FusionApp.TRADING_VIEW && f.chartConfirmed && f.clearPlot &&
            f.symbol.isNotBlank() && f.timeframe in setOf("M1","M5","M15") &&
            f.windowId >= 0 && f.frameId > 0 && f.capturedAtMs >= 0 &&
            now >= f.capturedAtMs && now-f.capturedAtMs <= 1500L &&
            f.plot.valid && f.plot.width >= 120 && f.plot.height >= 100 &&
            f.sourceProof?.windowId == f.windowId &&
            f.sourceProof.matches(f.symbol,f.frameId,f.capturedAtMs)

    private fun clearPoint(f: FusionChartInspectionFrame, p: FusionTouchPoint): Boolean {
        val margin = 12
        if (p.x < f.plot.left+margin || p.x >= f.plot.right-margin ||
            p.y < f.plot.top+margin || p.y >= f.plot.bottom-margin) return false
        return f.obstructed.all { r ->
            r.valid && (p.x+margin < r.left || p.x-margin >= r.right ||
                p.y+margin < r.top || p.y-margin >= r.bottom)
        }
    }

    fun propose(f: FusionChartInspectionFrame, now: Long,
                action: FusionChartInspectionCommand.Action): FusionChartInspectionCommand? {
        if (status == Status.WAITING || status == Status.PROPOSED ||
            status == Status.FAILED || !valid(f,now)) return null
        if (f.inspectionVisible != (action == FusionChartInspectionCommand.Action.TAP_TO_EXIT))
            return null
        val point = f.candlePoint ?: return null
        if (!clearPoint(f,point)) return null
        val cmd = FusionChartInspectionCommand(++sequence,action,f.windowId,f.frameId,point)
        original = f
        proposal = cmd
        status = Status.PROPOSED
        return cmd
    }

    /** Reserve before dispatch. A dispatch result is never proof of success. */
    fun beginDispatch(cmd: FusionChartInspectionCommand,
                      fresh: FusionChartInspectionFrame, now: Long): Boolean {
        val prior = original ?: return false
        if (status != Status.PROPOSED || proposal != cmd) return false
        if (!valid(fresh,now) || !sameChart(prior,fresh) ||
            fresh.frameId != cmd.frameId || fresh.candlePoint != cmd.point ||
            fresh.inspectionVisible != prior.inspectionVisible ||
            !clearPoint(fresh,cmd.point)) {
            status = Status.FAILED
            return false
        }
        sentAt = now
        status = Status.WAITING
        return true
    }

    private fun sameChart(a: FusionChartInspectionFrame,b: FusionChartInspectionFrame): Boolean =
        a.app == b.app && a.windowId == b.windowId && a.symbol == b.symbol &&
            a.timeframe == b.timeframe && a.plot == b.plot

    fun observe(f: FusionChartInspectionFrame, now: Long): Status {
        if (status != Status.WAITING) return status
        val prior = original ?: return fail()
        val cmd = proposal ?: return fail()
        if (now < sentAt || now-sentAt > 5000L || !sameChart(prior,f)) return fail()
        if (!valid(f,now) || f.frameId <= cmd.frameId || f.capturedAtMs <= sentAt)
            return status
        val expected = cmd.action == FusionChartInspectionCommand.Action.LONG_PRESS_CANDLE
        if (f.inspectionVisible == expected) status = Status.CONFIRMED
        return status
    }

    fun tick(now: Long): Status {
        if (status == Status.WAITING && (now < sentAt || now-sentAt > 5000L)) fail()
        return status
    }

    /** A late cancellation must not invalidate another command. */
    fun dispatchRejected(cmd: FusionChartInspectionCommand): Boolean {
        if (status != Status.WAITING || proposal != cmd) return false
        fail()
        return true
    }

    fun fail(): Status { status=Status.FAILED; return status }
    fun reset() { proposal=null; original=null; sentAt=-1L; status=Status.IDLE }
}
