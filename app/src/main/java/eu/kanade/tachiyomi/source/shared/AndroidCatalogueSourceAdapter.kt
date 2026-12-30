package eu.kanade.tachiyomi.source.shared

import eu.kanade.tachiyomi.network.SourceHealthSession
import eu.kanade.tachiyomi.network.SourceSearchFailure
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.shared.model.Manga
import eu.kanade.tachiyomi.shared.source.MangaSource
import kotlinx.coroutines.CancellationException

/**
 * Android adapter that exposes the existing CatalogueSource implementation to the
 * platform-neutral shared search service.
 */
class AndroidCatalogueSourceAdapter(
    private val source: CatalogueSource,
    private val healthEnabled: () -> Boolean = { false },
) : MangaSource {
    override val id: Long
        get() = source.id

    override val name: String
        get() = source.name

    override suspend fun search(query: String): List<Manga> {
        return try {
            SourceHealthSession.observe(source.id, healthEnabled) {
                // Filter-list initialization is extension code as well. Keep the existing
                // ordinary-exception fallback, but isolate linkage errors at the same boundary.
                val filters = try {
                    source.getFilterList()
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    FilterList()
                }
                source.getSearchManga(1, query, filters)
            }.mangas
                .take(10)
                .map { manga ->
                    Manga(
                        sourceId = source.id,
                        title = manga.title,
                        url = manga.url,
                        thumbnailUrl = manga.thumbnail_url,
                        author = manga.author,
                        artist = manga.artist,
                        description = manga.description,
                        status = manga.status,
                    )
                }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw SourceSearchFailure.from(error).asException()
        }
    }
}
