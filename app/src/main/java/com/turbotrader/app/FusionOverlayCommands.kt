package com.turbotrader.app

/** Last-request-wins ordering across background callers and the main UI queue.
 * Only the latest generation may render; reset invalidates queued work. */
internal class FusionOverlayCommands {
    internal class Request(val hidden: Boolean)
    private var latest = Request(false)

    @Synchronized fun hidden(): Boolean = latest.hidden

    @Synchronized fun request(hidden: Boolean): Request {
        return Request(hidden).also { latest = it }
    }

    @Synchronized fun applyIfCurrent(request: Request, apply: (Boolean) -> Unit): Boolean {
        if (latest !== request) return false
        apply(request.hidden)
        return true
    }

    @Synchronized fun applyLatest(apply: (Boolean) -> Unit) {
        apply(latest.hidden)
    }

    @Synchronized fun reset() {
        latest = Request(false)
    }
}
