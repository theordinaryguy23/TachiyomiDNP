package eu.kanade.tachiyomi.ui.library

/** Reader stores a zero-based page index and pages left including the current page. */
internal data class LibraryResumeProgress(val page: Int, val totalPages: Int) {
    companion object {
        fun from(lastPage: Int, pagesLeft: Int): LibraryResumeProgress? {
            if (lastPage < 0 || pagesLeft <= 0) return null
            val total = lastPage.toLong() + pagesLeft.toLong()
            if (total > Int.MAX_VALUE) return null
            return LibraryResumeProgress(lastPage + 1, total.toInt())
        }
    }
}
