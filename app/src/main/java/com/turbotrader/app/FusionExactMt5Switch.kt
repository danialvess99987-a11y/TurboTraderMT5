package com.turbotrader.app

/** No suffix synthesis, OCR substitutions or fallback instruments. */
internal object FusionExactMt5Switch {
    fun <T> uniqueRow(expected: String, rows: List<T>, label: (T) -> String): T? =
        if (expected.isBlank()) null else rows.filter { label(it).trim() == expected }.singleOrNull()

    private val header = Regex("""^([A-Za-z0-9._!#-]+)(?:\s*[,•▼]?\s+(M1|M5|M15|M30|H1|H4|D1|W1|MN1))?$""")

    /**
     * Input must come from the chart header region. Multiple distinct
     * recognized instrument labels are conflicting evidence, not success.
     * A description such as Gold is not an exact broker symbol.
     */
    fun confirmed(expected: String, labels: List<String>, recognized: (String) -> Boolean): Boolean {
        if (expected.isBlank()) return false
        return observedSymbol(labels) { it == expected || recognized(it) } == expected
    }

    fun observedSymbol(labels: List<String>, recognized: (String) -> Boolean): String? =
        labels.mapNotNull { header.matchEntire(it.trim())?.groupValues?.get(1) }
            .filter(recognized).distinct().singleOrNull()
}
