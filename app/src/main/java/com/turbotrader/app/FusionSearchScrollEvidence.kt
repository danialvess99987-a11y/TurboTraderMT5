package com.turbotrader.app

/** Bounded per-search evidence, not a proof of actual scroll movement or
 * exhaustion. Identical observed results cannot authorize repeated scrolls. */
internal class FusionSearchScrollEvidence {
    private data class Page(val windowId: Int, val query: String, val signature: List<String>)
    private var last: Page? = null

    fun mayDispatch(windowId: Int, query: String, signature: List<String>): Boolean {
        if (windowId < 0 || query.isBlank() || signature.isEmpty()) return false
        val previous = last ?: return true
        return previous.windowId == windowId && previous.query == query &&
            previous.signature != signature.distinct().sorted()
    }

    fun dispatched(windowId: Int, query: String, signature: List<String>) {
        if (mayDispatch(windowId,query,signature))
            last = Page(windowId,query,signature.distinct().sorted())
    }

    fun reset() { last = null }
}
