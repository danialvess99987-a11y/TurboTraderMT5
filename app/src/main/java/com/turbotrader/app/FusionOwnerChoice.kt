package com.turbotrader.app

/** Read-only mapping of current value to owner-visible choices.
 * No callback, fallback assignment, or mutation during initialization. */
internal class FusionOwnerChoice<T : Any>(
    labels: List<String>, values: List<T>
) {
    private val labels=labels.toList()
    private val values=values.toList()
    init {
        require(this.labels.size==this.values.size && this.values.isNotEmpty())
        require(this.values.distinct().size==this.values.size)
    }
    fun selectedIndex(current: T): Int=values.indexOf(current)
    fun display(current: T): String=labels.getOrNull(selectedIndex(current))
        ?: "Joriy qiymat: $current"
    fun explicitValue(index: Int): T?=values.getOrNull(index)
}
