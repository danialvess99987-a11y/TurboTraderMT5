package com.turbotrader.app

/**
 * Ephemeral screenshot provenance. This registry is populated by
 * FusionWindowCapture ONLY after Android successfully captured a target app
 * window. It is NOT a substitute for real chart-header OCR or device tests.
 *
 * Unknown/expired/mismatched frames must not become TradingView indicators.
 * No network, account, trade, storage or artificial quota logic.
 */
internal data class FusionCapturedFrame(
    val frameId: Long,
    val packageName: String,
    val windowId: Int,
    val capturedAtMs: Long
)

internal class FusionWindowFrameRegistry(
    private val maxFrames: Int = 16,
    private val maxAgeMs: Long = 2_000L
) {
    init {
        require(maxFrames > 0)
        require(maxAgeMs > 0L)
    }
    private val frames = LinkedHashMap<Long, FusionCapturedFrame>()

    /** Called only from the actual successful Android window screenshot path. */
    @Synchronized
    fun register(frame: FusionCapturedFrame): Boolean {
        if (frame.frameId <= 0L || frame.windowId < 0 || frame.capturedAtMs < 0L ||
            frame.packageName !in setOf(
                "com.tradingview.tradingviewapp",
                "net.metaquotes.metatrader5"
            ) || frames.containsKey(frame.frameId)) return false
        frames[frame.frameId] = frame
        while (frames.size > maxFrames) frames.remove(frames.keys.first())
        return true
    }

    @Synchronized
    fun invalidateAll() {
        frames.clear()
    }

    @Synchronized
    fun matchesCapture(frame: FusionCapturedFrame, nowMs: Long): Boolean =
        frames[frame.frameId] == frame && nowMs >= frame.capturedAtMs &&
            nowMs-frame.capturedAtMs <= maxAgeMs

    @Synchronized
    fun checkTvScan(
        baseSymbol: String,
        proof: FusionTvChartSourceProof?,
        ui: FusionState,
        indicator: FusionIndicatorSnapshot,
        nowMs: Long
    ): Boolean {
        val id = ui.frameId ?: return false
        val record = frames[id] ?: return false
        if (nowMs < record.capturedAtMs ||
            nowMs - record.capturedAtMs > maxAgeMs ||
            record.packageName != "com.tradingview.tradingviewapp" ||
            ui.reading.app != FusionApp.TRADING_VIEW ||
            ui.reading.screen != FusionScreen.CHART ||
            ui.reading.symbol != baseSymbol ||
            !ui.confirmed ||
            proof == null ||
            proof.frameId != record.frameId ||
            proof.windowId != record.windowId ||
            !proof.matches(baseSymbol,record.frameId,record.capturedAtMs) ||
            ui.frameId != record.frameId ||
            indicator.frameId != record.frameId ||
            ui.observedAtMs != record.capturedAtMs ||
            indicator.asOfMs != record.capturedAtMs ||
            proof.observedAtMs != record.capturedAtMs ||
            indicator.timeframe !in setOf("M1","M5","M15") ||
            indicator.asOfMs > nowMs) return false
        return true
    }
}
