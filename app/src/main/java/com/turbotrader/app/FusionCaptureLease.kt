package com.turbotrader.app

/** A delayed screenshot/OCR callback cannot finish or publish a newer request. */
internal class FusionCaptureLease {
    data class Token(val id: Long, val startedAtMs: Long)
    private var sequence = 0L
    private var active: Token? = null

    @Synchronized fun begin(nowMs: Long): Token? {
        if (nowMs < 0 || active != null) return null
        return Token(++sequence,nowMs).also { active=it }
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
        if (timeoutMs <= 0 || nowMs < token.startedAtMs ||
            nowMs-token.startedAtMs <= timeoutMs) return false
        active = null
        return true
    }

    @Synchronized fun invalidate() { active=null }

    @Synchronized fun publishIfCurrent(token: Token, action: () -> Unit): Boolean {
        if (active != token) return false
        action()
        return true
    }
}
