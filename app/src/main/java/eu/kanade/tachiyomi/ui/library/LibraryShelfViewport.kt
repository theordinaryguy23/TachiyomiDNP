package eu.kanade.tachiyomi.ui.library

internal object LibraryShelfViewport {
    fun offsetFor(
        current: Int,
        viewportWidth: Int,
        contentWidth: Int,
        selectedLeft: Int,
        selectedRight: Int,
        rtl: Boolean,
    ): Int {
        if (viewportWidth <= 0 || selectedRight <= selectedLeft) return current
        val target = when {
            selectedRight - selectedLeft > viewportWidth ->
                if (rtl) selectedRight - viewportWidth else selectedLeft
            selectedLeft < current -> selectedLeft
            selectedRight > current + viewportWidth -> selectedRight - viewportWidth
            else -> current
        }
        return target.coerceIn(0, (contentWidth - viewportWidth).coerceAtLeast(0))
    }
}
