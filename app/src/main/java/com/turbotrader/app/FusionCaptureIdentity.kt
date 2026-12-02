package com.turbotrader.app

internal data class FusionCaptureIdentity(
    val packageName: String,
    val windowId: Int,
    val bounds: FusionScreenRect
)

/** The screenshot request and callback must refer to the same foreground
 * window. Request time is a conservative lower bound on screenshot freshness.
 */
internal object FusionCaptureIdentityPolicy {
    fun matches(request: FusionCaptureIdentity, current: FusionCaptureIdentity?,
                requestedAtMs: Long, receivedAtMs: Long, maxAgeMs: Long): Boolean =
        current != null && request == current && request.bounds.valid &&
            request.windowId >= 0 && requestedAtMs >= 0 && maxAgeMs > 0 &&
            receivedAtMs >= requestedAtMs && receivedAtMs - requestedAtMs <= maxAgeMs
}
