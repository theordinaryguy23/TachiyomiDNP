package eu.kanade.tachiyomi.ui.library

/** A transient view of the current category, never a stored category or preference. */
internal enum class LibraryShelf {
    ALL,
    READING,
    UNREAD,
    DOWNLOADED,
    COMPLETED;

    fun matches(
        read: Int,
        unread: Int,
        completed: Boolean,
        hasPartialHistory: Boolean = false,
        downloaded: () -> Boolean = { false },
    ): Boolean = when (this) {
        ALL -> true
        READING -> unread > 0 && (read > 0 || hasPartialHistory)
        UNREAD -> unread > 0
        DOWNLOADED -> downloaded()
        COMPLETED -> completed
    }
}
