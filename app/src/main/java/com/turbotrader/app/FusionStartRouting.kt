package com.turbotrader.app

internal object FusionStartRouting {
    const val TRADING_VIEW = "com.tradingview.tradingviewapp"

    enum class Action { STOP_TRADING, STOP_PREFLIGHT, SERVICE_REQUIRED, WAIT_FOR_AUDIT, START_OANDA }

    fun action(
        serviceAvailable: Boolean, trading: Boolean, preflight: Boolean, audit: Boolean
    ): Action = when {
        trading -> Action.STOP_TRADING
        preflight -> Action.STOP_PREFLIGHT
        !serviceAvailable -> Action.SERVICE_REQUIRED
        audit -> Action.WAIT_FOR_AUDIT
        else -> Action.START_OANDA
    }
}
