package com.turbotrader.app

/** Separate screen observations can describe the same row. Never merge
 * adjacent rows just because their centers fall into a fixed pixel bucket. */
internal object FusionMt5RowGeometry {
    private fun overlaps(a: FusionScreenRect, b: FusionScreenRect): Boolean {
        if (!a.valid || !b.valid) return false
        val left = maxOf(a.left, b.left)
        val right = minOf(a.right, b.right)
        val top = maxOf(a.top, b.top)
        val bottom = minOf(a.bottom, b.bottom)
        return right > left && bottom > top
    }

    fun <T> select(expected: String, observations: List<T>,
                   label: (T) -> String, bounds: (T) -> FusionScreenRect): T? {
        if (expected.isBlank()) return null
        val exact = observations.filter { label(it).trim() == expected }
        if (exact.isEmpty() || exact.any { !bounds(it).valid }) return null
        // All exact sightings must overlap one another; otherwise there are
        // separate possible targets (or stale/contradictory observations).
        if (exact.any { a -> exact.any { b -> !overlaps(bounds(a), bounds(b)) } }) return null
        // A differently labeled instrument overlapping the expected row is
        // ambiguous evidence; never hide that conflict by deduplicating first.
        if (observations.any { other ->
                label(other).trim() != expected &&
                    exact.any { overlaps(bounds(other), bounds(it)) }
            }) return null
        // Prefer the smallest observed rectangle; broad parent bounds can
        // include non-actionable neighboring UI elements.
        return exact.minByOrNull {
            val r = bounds(it)
            (r.right.toLong() - r.left) * (r.bottom.toLong() - r.top)
        }
    }
}
