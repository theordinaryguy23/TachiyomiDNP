package eu.kanade.tachiyomi.ui.source.globalsearch

import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.network.SourceSearchFailure
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.LocalSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.awaitMangaDetails
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.shared.AndroidCatalogueSourceAdapter
import eu.kanade.tachiyomi.shared.search.GlobalSearchService
import eu.kanade.tachiyomi.ui.base.presenter.BaseCoroutinePresenter
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.launchUI
import eu.kanade.tachiyomi.util.system.withUIContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.coroutines.coroutineContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.util.Date
import java.util.Locale

/**
 * Presenter of [GlobalSearchController]
 * Function calls should be done from here. UI calls should be done from the controller.
 *
 * @param sourceManager manages the different sources.
 * @param db manages the database calls.
 * @param preferences manages the preference calls.
 */
open class GlobalSearchPresenter(
    private val initialQuery: String? = "",
    private val initialExtensionFilter: String? = null,
    private val sourcesToUse: List<CatalogueSource>? = null,
    val sourceManager: SourceManager = Injekt.get(),
    val db: DatabaseHelper = Injekt.get(),
    private val preferences: PreferencesHelper = Injekt.get(),
    private val coverCache: CoverCache = Injekt.get(),
) : BaseCoroutinePresenter<GlobalSearchController>() {
    /**
     * Enabled sources.
     */
    val sources by lazy { getSourcesToQuery() }

    private var fetchSourcesJob: Job? = null
    private val retryJobs = mutableMapOf<Long, Job>()
    private var searchGeneration = 0L
    private var detailSlots = Semaphore(3)

    private var loadTime = hashMapOf<Long, Long>()

    var query = ""

    private val extensionManager: ExtensionManager by injectLazy()

    private val sharedSearchService =
        GlobalSearchService(sources = {
            sources.map(::sourceAdapter)
        })

    private fun sourceAdapter(source: CatalogueSource) = AndroidCatalogueSourceAdapter(source) {
        source !is LocalSource && !preferences.incognitoMode().get()
    }

    private var extensionFilter: String? = null

    var items: List<GlobalSearchItem> = emptyList()


    override fun onCreate() {
        super.onCreate()

        extensionFilter = initialExtensionFilter

        if (items.isEmpty()) {
            // Perform a search with previous or initial state
            search(initialQuery.orEmpty())
        }
        presenterScope.launchUI {
            view?.setItems(items)
        }
    }

    /**
     * Returns a list of enabled sources ordered by language and name.
     *
     * @return list containing enabled sources.
     */
    protected open fun getEnabledSources(): List<CatalogueSource> {
        val languages = preferences.enabledLanguages().get()
        val hiddenCatalogues = preferences.hiddenSources().get()
        val pinnedCatalogues = preferences.pinnedCatalogues().get()

        val list =
            sourceManager
                .getCatalogueSources()
                .filter { it.lang in languages }
                .filterNot { it.id.toString() in hiddenCatalogues }
                .sortedBy { "(${it.lang}) ${it.name}" }

        return if (preferences.onlySearchPinned().get()) {
            list.filter { it.id.toString() in pinnedCatalogues }
        } else {
            list.sortedBy { it.id.toString() !in pinnedCatalogues }
        }
    }

    private fun getSourcesToQuery(): List<CatalogueSource> {
        if (sourcesToUse != null) return sourcesToUse
        val filter = extensionFilter
        val enabledSources = getEnabledSources()
        if (filter.isNullOrEmpty()) {
            return enabledSources
        }

        val languages = preferences.enabledLanguages().get()
        val filterSources =
            extensionManager.installedExtensionsFlow.value
                .filter { it.pkgName == filter }
                .flatMap { it.sources }
                .filter { it.lang in languages }
                .filterIsInstance<CatalogueSource>()

        if (filterSources.isEmpty()) {
            return enabledSources
        }

        return filterSources
    }

    /**
     * Creates a catalogue search item
     */
    protected open fun createCatalogueSearchItem(
        source: CatalogueSource,
        results: List<GlobalSearchMangaItem>?,
    ): GlobalSearchItem = GlobalSearchItem(source, results)

    fun confirmDeletion(manga: Manga) {
        coverCache.deleteFromCache(manga)
        val downloadManager: DownloadManager = Injekt.get()
        sourceManager.get(manga.source)?.let { source ->
            downloadManager.deleteManga(manga, source)
        }
    }

    /**
     * Initiates a search for manga per catalogue.
     *
     * @param query query on which to search.
     */
    fun search(query: String) {
        if (this.query == query) return
        fetchSourcesJob?.cancel()
        retryJobs.values.forEach { it.cancel() }
        retryJobs.clear()
        this.query = query
        val generation = ++searchGeneration
        detailSlots = Semaphore(3)
        val slots = detailSlots
        val pinnedSourceIds = preferences.pinnedCatalogues().get()
        loadTime.clear()

        // Do not leave perpetual loading cards for an empty/whitespace-only query.
        items = if (query.isBlank()) emptyList() else sources.map { createCatalogueSearchItem(it, null) }
        presenterScope.launchUI {
            if (searchGeneration == generation) view?.setItems(items)
        }
        if (query.isBlank()) return

        fetchSourcesJob = presenterScope.launchIO {
            collectResults(sharedSearchService, query, generation, pinnedSourceIds, slots)
        }
    }

    /** Retry one failed card after the user chooses to (e.g. after browser verification). */
    internal fun retrySource(sourceId: Long) {
        if (query.isBlank() || retryJobs[sourceId]?.isActive == true) return
        val source = sources.find { it.id == sourceId } ?: return
        val failed = items.find { it.source.id == sourceId && it.error != null } ?: return
        items = items.map { if (it === failed) createCatalogueSearchItem(source, null) else it }
        loadTime.remove(sourceId)
        view?.setItems(items)

        val activeQuery = query
        val generation = searchGeneration
        val slots = detailSlots
        val pinnedSourceIds = preferences.pinnedCatalogues().get()
        val service = GlobalSearchService(sources = { listOf(sourceAdapter(source)) })
        retryJobs[sourceId] = presenterScope.launchIO {
            collectResults(service, activeQuery, generation, pinnedSourceIds, slots)
        }
    }

    private suspend fun collectResults(
        service: GlobalSearchService,
        query: String,
        generation: Long,
        pinnedSourceIds: Set<String>,
        detailSlots: Semaphore,
    ) = coroutineScope {
        service.searchFlow(query).collect { searchResult ->
            val source = sources.find { it.id == searchResult.sourceId } ?: return@collect
            var error = searchResult.error?.let { SourceSearchFailure.fromToken(it) }
            val mangas = try {
                searchResult.manga.map { sharedManga ->
                    coroutineContext.ensureActive()
                    val localManga = Manga.create(sharedManga.url, sharedManga.title, source.id).apply {
                        thumbnail_url = sharedManga.thumbnailUrl
                        author = sharedManga.author
                        artist = sharedManga.artist
                        description = sharedManga.description
                        status = sharedManga.status
                    }
                    networkToLocalManga(localManga, source.id)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A failed local insertion must not cancel the healthy source streams.
                error = SourceSearchFailure.UNKNOWN
                emptyList()
            }
            val result = createCatalogueSearchItem(source, mangas.map { GlobalSearchMangaItem(it) })
            result.error = error

            withUIContext {
                if (searchGeneration != generation) return@withUIContext
                if (mangas.isNotEmpty() && !loadTime.containsKey(source.id)) loadTime[source.id] = Date().time
                items = items
                    .map { item -> if (item.source == result.source) result else item }
                    .sortedWith(compareBy(
                        { it.results.isNullOrEmpty() },
                        { it.source.id.toString() !in pinnedSourceIds },
                        { loadTime[it.source.id] ?: 0L },
                        { "${it.source.name.lowercase(Locale.getDefault())} (${it.source.lang})" },
                    ))
                view?.setItems(items)
            }

            mangas.filter { it.thumbnail_url == null && !it.initialized }.forEach { candidate ->
                // Children of the current search/retry, not the long-lived presenter. Shares
                // a bounded semaphore with other retries for this same search generation.
                launchIO {
                    detailSlots.withPermit {
                        val manga = try {
                            getMangaDetails(candidate, source)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            candidate
                        }
                        withUIContext {
                            if (searchGeneration == generation) {
                                view?.onMangaInitialized(source, manga)
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Initializes the given manga.
     *
     * @param manga the manga to initialize.
     * @return The initialized manga.
     */
    private suspend fun getMangaDetails(
        manga: Manga,
        source: Source,
    ): Manga {
        val networkManga = source.awaitMangaDetails(manga.copy())
        coroutineContext.ensureActive()
        manga.copyFrom(networkManga)
        manga.initialized = true
        db.insertManga(manga).executeAsBlocking()
        return manga
    }

    /**
     * Returns a manga from the database for the given manga from network. It creates a new entry
     * if the manga is not yet in the database.
     *
     * @param sManga the manga from the source.
     * @return a manga from the database.
     */
    protected open fun networkToLocalManga(
        sManga: SManga,
        sourceId: Long,
    ): Manga {
        var localManga = db.getManga(sManga.url, sourceId).executeAsBlocking()
        if (localManga == null) {
            val newManga = Manga.create(sManga.url, sManga.title, sourceId)
            newManga.copyFrom(sManga)
            val result = db.insertManga(newManga).executeAsBlocking()
            newManga.id = result.insertedId()
            localManga = newManga
        } else if (!localManga.favorite) {
            // if the manga isn't a favorite, set its display title from source
            // if it later becomes a favorite, updated title will go to db
            localManga.title = sManga.title
        }
        return localManga
    }
}
