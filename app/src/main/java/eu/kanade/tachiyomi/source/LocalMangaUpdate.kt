package eu.kanade.tachiyomi.source

import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * The local filesystem has no extension API bridge. Keep the original directory key
 * for both reads, and don't touch unrequested metadata or chapters. Check cancellation
 * at each I/O boundary because the local readers may use blocking filesystem calls.
 */
internal suspend fun localMangaUpdate(
    manga: SManga,
    chapters: List<SChapter>,
    fetchDetails: Boolean,
    fetchChapters: Boolean,
    getDetails: suspend (SManga) -> SManga,
    getChapters: suspend (SManga) -> List<SChapter>,
): SMangaUpdate {
    currentCoroutineContext().ensureActive()
    val updatedManga = if (fetchDetails) getDetails(manga) else manga
    currentCoroutineContext().ensureActive()
    val updatedChapters = if (fetchChapters) getChapters(manga) else chapters
    currentCoroutineContext().ensureActive()
    return SMangaUpdate(updatedManga, updatedChapters)
}
