package eu.kanade.tachiyomi.ui.library

/** A manga can appear in several category rows; only reuse its count inside one refresh. */
internal class LibraryDownloadCountSnapshot {
    private val counts = mutableMapOf<Long, Int>()

    fun count(mangaId: Long?, load: () -> Int): Int =
        if (mangaId == null) load() else counts.getOrPut(mangaId, load)
}
