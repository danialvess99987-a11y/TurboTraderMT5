package com.turbotrader.app

/** Session identity only, never broker evidence. STOP/START invalidates
 * queued actions even if running becomes true again before dispatch. */
internal class FusionActionEpoch {
    private var running=false
    private var generation=0L
    @Synchronized fun isRunning()=running
    @Synchronized fun setRunning(value: Boolean) {
        if (running!=value) {
            generation++
            running=value
        }
    }
    @Synchronized fun invalidate() { generation++ }
    @Synchronized fun snapshot(): Long?=if(running) generation else null
    @Synchronized fun allows(token: Long): Boolean=running && token==generation
}
