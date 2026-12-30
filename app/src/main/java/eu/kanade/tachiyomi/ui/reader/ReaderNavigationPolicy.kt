package eu.kanade.tachiyomi.ui.reader

/** UI policy only; never changes chapter selection or the page engine. */
internal object ReaderNavigationPolicy {
    fun shouldShow(pageCount: Int, hasPrevious: Boolean, hasNext: Boolean): Boolean =
        pageCount > 1 || hasPrevious || hasNext

    data class Sides(val leftAvailable: Boolean, val rightAvailable: Boolean)

    fun sides(rightToLeft: Boolean, hasPrevious: Boolean, hasNext: Boolean): Sides =
        if (rightToLeft) Sides(hasNext, hasPrevious) else Sides(hasPrevious, hasNext)
}
