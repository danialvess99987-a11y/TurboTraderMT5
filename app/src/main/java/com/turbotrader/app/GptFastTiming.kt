package com.turbotrader.app

/** Local scheduling targets, not a network latency guarantee. */
object GptFastTiming {
    const val LOOP_MS=1500L
    const val AUTO_MS=30000L
    const val REQUEST_MS=6000L
    const val STATUS_MS=6000L
    const val RENEW_MS=90000L
}
