package com.turbotrader.app

/** A delayed screenshot/OCR callback cannot finish or publish a newer request. */
internal class FusionCaptureLease {
    enum class Owner { LEGACY, DIAGNOSTIC }
    data class Token(val id: Long, val startedAtMs: Long, val owner: Owner = Owner.LEGACY)
    private var sequence = 0L
    private var active: Token? = null
    private var diagnosticMode = false

    /** Reserve diagnostic mode only after the prior logical capture has drained. */
    @Synchronized fun beginDiagnosticMode(): Boolean {
        if (diagnosticMode || active != null) return false
        diagnosticMode = true
        return true
    }

    /** An in-flight diagnostic token still owns resources until completion. */
    @Synchronized fun endDiagnosticMode() { diagnosticMode = false }

    @Synchronized fun begin(nowMs: Long, owner: Owner = Owner.LEGACY): Token? {
        if (nowMs < 0 || active != null || diagnosticMode != (owner == Owner.DIAGNOSTIC)) return null
        return Token(++sequence,nowMs,owner).also { active=it }
    }

    @Synchronized fun isCurrent(token: Token): Boolean = active == token

    @Synchronized fun finish(token: Token): Boolean {
        if (active != token) return false
        active = null
        return true
    }

    /** Final mutation and release are indivisible with respect to a new generation. */
    @Synchronized fun finishWith(token: Token, action: () -> Unit): Boolean {
        if (active != token) return false
        try { action() } finally { active = null }
        return true
    }

    @Synchronized fun expire(nowMs: Long, timeoutMs: Long): Boolean {
        val token = active ?: return false
        // Legacy watchdog must never release a diagnostic OCR operation.
        if (token.owner != Owner.LEGACY || timeoutMs <= 0 || nowMs < token.startedAtMs ||
            nowMs-token.startedAtMs <= timeoutMs) return false
        active = null
        return true
    }

    @Synchronized fun invalidate() { active=null; diagnosticMode=false }

    @Synchronized fun publishIfCurrent(token: Token, action: () -> Unit): Boolean {
        if (active != token) return false
        action()
        return true
    }
}
