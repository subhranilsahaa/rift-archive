package dev.rift.archive

/** A quick first answer, then bounded progressive updates to avoid busy polling. */
internal object SearchTiming {
    fun debounce(constrained: Boolean): Long = if (constrained) 65L else 40L
    fun poll(empty: Boolean, scanned: Int, constrained: Boolean): Long = when {
        constrained -> if (empty) 180L else 360L
        empty && scanned < 10_000 -> 55L
        empty -> 100L
        else -> 180L
    }
}
