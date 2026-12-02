package com.turbotrader.app

import java.util.concurrent.atomic.AtomicBoolean

/** Exactly one party takes responsibility: the worker or pre-start cleanup.
 * Once claimed, the worker must release or transfer its resource itself. */
internal class FusionResourceHandoff(private val dispose: () -> Unit) {
    private val taken = AtomicBoolean(false)

    fun claim(): Boolean = taken.compareAndSet(false, true)

    fun disposeIfUnclaimed(): Boolean {
        if (!taken.compareAndSet(false, true)) return false
        dispose()
        return true
    }
}
