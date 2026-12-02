package com.turbotrader.app

/** Session identity only, never broker evidence. STOP/START invalidates
 * queued actions even if running becomes true again before dispatch. */
internal class FusionActionEpoch {
    private var running=false
    private var generation=0L
    @Synchronized fun isRunning()=running
    private var sessionBatch=3
    private var sessionLoss=6.0
    @Synchronized fun batch(configured: Int) = if (running) sessionBatch else configured
    @Synchronized fun loss(configured: Double) = if (running) sessionLoss else configured
    @Synchronized fun setRunning(value: Boolean, batch: Int = 3, loss: Double = 6.0) {
        if (running!=value) {
            if (value) { sessionBatch=batch; sessionLoss=loss }
            generation++
            running=value
        }
    }
    @Synchronized fun invalidate() { generation++ }
    @Synchronized fun snapshot(): Long?=if(running) generation else null
    @Synchronized fun allows(token: Long): Boolean=running && token==generation
}
