package eu.kanade.tachiyomi.ui.manga.chapter

import eu.kanade.tachiyomi.R

/**
 * Explicit, text-first chapter statuses shared by details and reader rows.
 * A locked manga must not reveal its reading or saved state.
 */
internal object ChapterPresentation {
    enum class Label(val stringRes: Int) {
        CURRENT(R.string.paper_ink_current_chapter),
        READING(R.string.reading),
        READ(R.string.read),
        UNREAD(R.string.unread),
        BOOKMARKED(R.string.bookmarked),
        DOWNLOADED(R.string.downloaded),
    }

    fun showReadingMarker(selected: Boolean, readingInProgress: Boolean, locked: Boolean): Boolean =
        !locked && (selected || readingInProgress)

    fun labels(
        read: Boolean,
        started: Boolean,
        bookmarked: Boolean,
        downloaded: Boolean = false,
        current: Boolean = false,
        locked: Boolean = false,
    ): List<Label> {
        if (locked) return emptyList()
        return buildList {
            if (current) add(Label.CURRENT)
            add(
                when {
                    read -> Label.READ
                    started -> Label.READING
                    else -> Label.UNREAD
                },
            )
            if (bookmarked) add(Label.BOOKMARKED)
            if (downloaded) add(Label.DOWNLOADED)
        }
    }
}
