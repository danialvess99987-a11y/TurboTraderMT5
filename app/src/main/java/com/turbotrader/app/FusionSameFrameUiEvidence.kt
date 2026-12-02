package com.turbotrader.app

/** A screenshot may not inherit a frame ID from an unrelated UI observation.
 * Require an independently confirmed earlier chart and classify actual text
 * extracted from this screenshot before assigning its frame identity.
 */
internal object FusionSameFrameUiEvidence {
    fun confirm(previous: FusionState, screenshot: FusionEvidence,
                target: FusionScanTarget, frameId: Long, capturedAtMs: Long,
                nowMs: Long, knownSymbols: Set<String>): FusionState? {
        if (frameId <= 0 || previous.observedAtMs < 0 ||
            capturedAtMs < previous.observedAtMs || nowMs < capturedAtMs ||
            capturedAtMs - previous.observedAtMs > 1500L ||
            nowMs - capturedAtMs > 1500L || !previous.confirmed ||
            previous.reading.app != FusionApp.TRADING_VIEW ||
            previous.reading.screen != FusionScreen.CHART ||
            previous.reading.symbol != target.baseSymbol) return null
        val observed = FusionScreenClassifier.classify(screenshot, knownSymbols)
        if (observed.app != FusionApp.TRADING_VIEW ||
            observed.screen != FusionScreen.CHART ||
            observed.symbol != target.baseSymbol || observed.confidence < 80) return null
        return FusionState(observed,true,capturedAtMs,previous.consecutiveMatches,
            previous.streakStartedAtMs,frameId)
    }
}
