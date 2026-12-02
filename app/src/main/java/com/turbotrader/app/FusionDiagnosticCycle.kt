package com.turbotrader.app

/** Read-only scan orchestration; no order actions. One target advances only
 * after the pipeline has accepted verified same-frame evidence. */
internal class FusionDiagnosticCycle(private val timeoutMs: Long = 12_000L) {
    enum class Phase { SEARCH, ENTER, OPEN_ROW, WAIT_CHART, INTERVAL, WAIT_INTERVAL, CAPTURE, WAIT_CAPTURE, COMPLETE, FAILED }
    private var target: FusionScanTarget? = null
    var phase = Phase.SEARCH
        private set
    var reason = ""
        private set
    private var phaseSince = -1L
    private var actionAt = -1L

    fun sync(current: FusionScanTarget?, now: Long) {
        if (phase == Phase.FAILED || phase == Phase.COMPLETE) return
        if (current == null) { phase = Phase.COMPLETE; return }
        if (current != target) {
            val sameAsset = target?.baseSymbol == current.baseSymbol && phase == Phase.WAIT_CAPTURE
            target = current
            move(if (sameAsset) Phase.INTERVAL else Phase.SEARCH,now)
        }
        if (phaseSince < 0) phaseSince = now
        if (now < phaseSince || now-phaseSince > timeoutMs) fail("timeout-${phase.name.lowercase()}")
    }

    private fun move(next: Phase, now: Long) { phase=next; phaseSince=now }
    fun fail(why: String) { phase=Phase.FAILED; reason=why }
    fun searchArrived(now: Long) { if (phase==Phase.SEARCH) move(Phase.ENTER,now) }
    fun querySet(now: Long) {
        if (phase==Phase.ENTER) { actionAt=now; move(Phase.OPEN_ROW,now) }
    }
    fun freshAfterAction(state: FusionState?, now: Long): Boolean =
        state != null && state.confirmed && state.observedAtMs > actionAt &&
            state.observedAtMs <= now && now-state.observedAtMs <= 1500L
    fun rowSent(now: Long) {
        if (phase==Phase.OPEN_ROW) { actionAt=now; move(Phase.WAIT_CHART,now) }
    }
    fun chartObserved(state: FusionState?, now: Long) {
        if (phase==Phase.WAIT_CHART && freshAfterAction(state,now) &&
            state?.reading?.app==FusionApp.TRADING_VIEW &&
            state.reading.screen==FusionScreen.CHART &&
            state.reading.symbol==target?.baseSymbol) move(Phase.INTERVAL,now)
    }
    fun intervalSent(now: Long) {
        if (phase==Phase.INTERVAL) { actionAt=now; move(Phase.WAIT_INTERVAL,now) }
    }
    fun intervalAlreadySelected(now: Long) {
        if (phase==Phase.INTERVAL) move(Phase.CAPTURE,now)
    }
    fun intervalObserved(state: FusionState?, now: Long) {
        // Actual interval is verified by subsequent OCR, not Accessibility click.
        if (phase==Phase.WAIT_INTERVAL && freshAfterAction(state,now) &&
            state?.reading?.app==FusionApp.TRADING_VIEW &&
            state.reading.screen==FusionScreen.CHART &&
            state.reading.symbol==target?.baseSymbol) move(Phase.CAPTURE,now)
    }
    fun captureStarted(now: Long) { if (phase==Phase.CAPTURE) move(Phase.WAIT_CAPTURE,now) }
    fun captureFinished(ok: Boolean) {
        if (phase==Phase.WAIT_CAPTURE && !ok) fail("same-frame-chart-evidence-unavailable")
    }
}
