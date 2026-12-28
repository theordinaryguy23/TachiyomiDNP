package eu.kanade.tachiyomi.ui.source.browse

import eu.kanade.tachiyomi.network.SourceHealthSession
import eu.kanade.tachiyomi.source.CatalogueSource

/**
 * LatestUpdatesPager inherited from the general Pager.
 */
class LatestUpdatesPager(
    val source: CatalogueSource,
    private val healthEnabled: () -> Boolean = { false },
) : Pager() {
    override suspend fun requestNextPage() {
        val mangasPage = SourceHealthSession.observe(source.id, healthEnabled) {
            source.getLatestUpdates(currentPage)
        }
        onPageReceived(mangasPage)
    }
}
