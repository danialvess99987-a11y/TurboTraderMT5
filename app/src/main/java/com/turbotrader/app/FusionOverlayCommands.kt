package com.turbotrader.app

/** Last-request-wins ordering across background callers and the main UI queue.
 * Only the latest generation may render; reset invalidates queued work. */
internal class FusionOverlayCommands {
    internal class Request(val hidden: Boolean)
    private var requestedHidden = false
    private var burstOwner: Any? = null
    private var latest = Request(false)

    @Synchronized fun hidden(): Boolean = latest.hidden

    @Synchronized fun request(hidden: Boolean): Request {
        requestedHidden = hidden
        return publish()
    }

    @Synchronized fun holdForBurst(owner: Any): Request? {
        if (burstOwner != null) return null
        burstOwner = owner
        return publish()
    }

    @Synchronized fun releaseBurst(owner: Any): Request? {
        if (burstOwner !== owner) return null
        burstOwner = null
        return publish()
    }

    private fun publish(): Request = Request(requestedHidden || burstOwner != null).also { latest = it }

    @Synchronized fun applyIfCurrent(request: Request, apply: (Boolean) -> Unit): Boolean {
        if (latest !== request) return false
        apply(request.hidden)
        return true
    }

    @Synchronized fun applyLatest(apply: (Boolean) -> Unit) {
        apply(latest.hidden)
    }

    @Synchronized fun reset() {
        burstOwner = null
        requestedHidden = false
        publish()
    }
}

/** Main-thread lifetime shared by the coroutine and Android's terminal callback. */
internal class FusionBurstOverlayLifetime(private val release: () -> Unit) {
    private var burstEnded = false
    private var gesturePending = false
    private var released = false

    fun beginGesture() {
        gesturePending = true
    }

    fun endGesture() {
        gesturePending = false
        releaseIfFinished()
    }

    fun endBurst() {
        burstEnded = true
        releaseIfFinished()
    }

    private fun releaseIfFinished() {
        if (burstEnded && !gesturePending && !released) {
            released = true
            release()
        }
    }
}
