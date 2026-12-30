package eu.kanade.tachiyomi.ui.library

import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.database.models.Category
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.Chapter.Companion.copy
import eu.kanade.tachiyomi.data.database.models.LibraryManga
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.database.models.MangaCategory
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.preference.DelayedLibrarySuggestionsJob
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.data.preference.minusAssign
import eu.kanade.tachiyomi.data.preference.plusAssign
import eu.kanade.tachiyomi.data.track.TrackManager
import eu.kanade.tachiyomi.source.LocalSource
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.base.presenter.BaseCoroutinePresenter
import eu.kanade.tachiyomi.ui.library.LibraryGroup.BY_AUTHOR
import eu.kanade.tachiyomi.ui.library.LibraryGroup.BY_DEFAULT
import eu.kanade.tachiyomi.ui.library.LibraryGroup.BY_LANGUAGE
import eu.kanade.tachiyomi.ui.library.LibraryGroup.BY_SOURCE
import eu.kanade.tachiyomi.ui.library.LibraryGroup.BY_TAG
import eu.kanade.tachiyomi.ui.library.LibraryGroup.BY_TRACK_STATUS
import eu.kanade.tachiyomi.ui.library.LibraryGroup.UNGROUPED
import eu.kanade.tachiyomi.ui.library.filter.FilterBottomSheet
import eu.kanade.tachiyomi.ui.library.filter.FilterBottomSheet.Companion.STATE_EXCLUDE
import eu.kanade.tachiyomi.ui.library.filter.FilterBottomSheet.Companion.STATE_IGNORE
import eu.kanade.tachiyomi.ui.library.filter.FilterBottomSheet.Companion.STATE_INCLUDE
import eu.kanade.tachiyomi.ui.recents.RecentsPresenter
import eu.kanade.tachiyomi.util.chapter.ChapterFilter
import eu.kanade.tachiyomi.util.chapter.ChapterSort
import eu.kanade.tachiyomi.util.isLocal
import eu.kanade.tachiyomi.util.lang.capitalizeWords
import eu.kanade.tachiyomi.util.lang.chopByWords
import eu.kanade.tachiyomi.util.lang.removeArticles
import eu.kanade.tachiyomi.util.manga.MangaCoverMetadata
import eu.kanade.tachiyomi.util.mapStatus
import eu.kanade.tachiyomi.util.system.executeOnIO
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.withUIContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Presenter of [LibraryController].
 */
class LibraryPresenter(
    val db: DatabaseHelper = Injekt.get(),
    private val preferences: PreferencesHelper = Injekt.get(),
    private val coverCache: CoverCache = Injekt.get(),
    val sourceManager: SourceManager = Injekt.get(),
    private val downloadManager: DownloadManager = Injekt.get(),
    private val chapterFilter: ChapterFilter = Injekt.get(),
    private val trackManager: TrackManager = Injekt.get(),
) : BaseCoroutinePresenter<LibraryController>() {
    private val context = preferences.context
    private val viewContext
        get() = view?.view?.context

    private val loggedServices by lazy { trackManager.services.filter { it.isLogged } }

    var groupType = preferences.groupLibraryBy().get()

    val isLoggedIntoTracking
        get() = loggedServices.isNotEmpty()

    /** Current categories of the library. */
    var categories: List<Category> = emptyList()
        private set

    /** All categories of the library, in case they are hidden because of hide categories is on */
    var allCategories: List<Category> = emptyList()
        private set

    /** List of all manga to update the */
    var libraryItems: List<LibraryItem> = emptyList()
    private var sectionedLibraryItems: MutableMap<Int, List<LibraryItem>> = mutableMapOf()
    var currentCategory = -1
        private set
    var allLibraryItems: List<LibraryItem> = emptyList()
        private set
    private var hiddenLibraryItems: List<LibraryItem> = emptyList()
    var forceShowAllCategories = false

    @Volatile
    internal var selectedShelf: LibraryShelf = LibraryShelf.ALL
        private set

    internal fun selectShelf(shelf: LibraryShelf) {
        if (selectedShelf == shelf) return
        selectedShelf = shelf
        requestFilterUpdate()
    }

    internal suspend fun getContinueReading(): LibraryResumeEntry? =
        withContext(Dispatchers.IO) {
            if (preferences.incognitoMode().get()) null else LibraryContinueReading.latest(db)
        }
    val showAllCategories
        get() = forceShowAllCategories || preferences.showAllCategories().get()

    private val libraryIsGrouped
        get() = groupType != UNGROUPED

    private val controllerIsSubClass
        get() = view?.isSubClass == true

    var hasActiveFilters: Boolean =
        run {
            val filterDownloaded = preferences.filterDownloaded().get()

            val filterUnread = preferences.filterUnread().get()

            val filterCompleted = preferences.filterCompleted().get()

            val filterTracked = preferences.filterTracked().get()

            val filterMangaType = preferences.filterMangaType().get()
            val filterBookmarked = preferences.filterBookmarked().get()

            !(filterDownloaded == 0 && filterUnread == 0 && filterCompleted == 0 &&
                filterTracked == 0 && filterMangaType == 0 && filterBookmarked == 0)
        }

    /** Save the current list to speed up loading later */
    override fun onDestroy() {
        val isSubController = controllerIsSubClass
        super.onDestroy()
        if (!isSubController) {
            lastLibraryItems = libraryItems.takeIf { selectedShelf == LibraryShelf.ALL }
            lastCategories = categories
            lastAllLibraryItems = allLibraryItems
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (!controllerIsSubClass) {
            lastLibraryItems?.let { libraryItems = it }
            lastCategories?.let { categories = it }
            lastAllLibraryItems?.let { allLibraryItems = it }
            lastCategories = null
            lastLibraryItems = null
            lastAllLibraryItems = null
        }
        getLibrary()
        if (preferences.showLibrarySearchSuggestions().isNotSet()) {
            DelayedLibrarySuggestionsJob.setupTask(context, true)
        } else if (preferences.showLibrarySearchSuggestions().get() &&
            Date().time >= preferences.lastLibrarySuggestion().get() + TimeUnit.HOURS.toMillis(2)
        ) {
            // Doing this instead of a job in case the app isn't used often
            presenterScope.launchIO {
                setSearchSuggestion(preferences, db, sourceManager)
                withUIContext { view?.setTitle() }
            }
        }
    }

    fun getItemCountInCategories(categoryId: Int): Int {
        val items = sectionedLibraryItems[categoryId]
        return if (items?.firstOrNull()?.manga?.isHidden() == true || items?.firstOrNull()?.manga?.isBlank() == true) {
            items.firstOrNull()?.manga?.read ?: 0
        } else {
            sectionedLibraryItems[categoryId]?.size ?: 0
        }
    }

    private enum class Refresh { LOAD, FILTER, SORT, DOWNLOAD_BADGES, UNREAD_BADGES, LANGUAGE_BADGES }

    private val refreshQueue = LibraryRefreshQueue<Refresh>()
    private val refreshWorker by lazy {
        // One reader of the queue, so database snapshots and presenter state never compete
        // with another reload/filter/sort/badge job. Repeated requests are coalesced.
        presenterScope.launch(Dispatchers.IO) {
            while (true) {
                val changes = refreshQueue.next()
                try {
                    if (Refresh.LOAD in changes) {
                        reloadLibrary()
                    } else {
                        updateLibrary(changes)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    // Do not permanently kill the queue after a recoverable database error.
                    android.util.Log.e("LibraryPresenter", "Library refresh failed", error)
                }
            }
        }
    }

    private fun requestRefresh(kind: Refresh) {
        refreshQueue.request(kind)
        refreshWorker.start()
    }

    /** Get favorited manga for library and sort and filter it. */
    fun getLibrary() = requestRefresh(Refresh.LOAD)

    private suspend fun reloadLibrary() {
        if (categories.isEmpty()) {
            val dbCategories = db.getCategories().executeAsBlocking()
            if ((dbCategories + Category.createDefault(context)).distinctBy { it.order }.size != dbCategories.size + 1) {
                reorderCategories(dbCategories)
            }
        }
        val (library, hiddenItems) = getLibraryFromDB()
        setDownloadCount(library)
        setUnreadBadge(library)
        setSourceLanguage(library)
        setDownloadCount(hiddenItems)
        setUnreadBadge(hiddenItems)
        setSourceLanguage(hiddenItems)
        allLibraryItems = library
        hiddenLibraryItems = hiddenItems
        val freshStart = libraryItems.isEmpty()
        val shelf = selectedShelf
        val sorted = applySort(applyFilters(library, shelf))
        if (shelf == selectedShelf) {
            sectionLibrary(sorted, freshStart)
        } else {
            requestFilterUpdate()
        }
    }

    private suspend fun updateLibrary(changes: Set<Refresh>) {
        val library = allLibraryItems
        val hidden = hiddenLibraryItems
        if (Refresh.DOWNLOAD_BADGES in changes) {
            setDownloadCount(library)
            setDownloadCount(hidden)
        }
        if (Refresh.UNREAD_BADGES in changes) {
            setUnreadBadge(library)
            setUnreadBadge(hidden)
        }
        if (Refresh.LANGUAGE_BADGES in changes) {
            setSourceLanguage(library)
            setSourceLanguage(hidden)
        }
        val refilter = Refresh.FILTER in changes || Refresh.DOWNLOAD_BADGES in changes
        val shelf = selectedShelf
        val items = if (refilter) applyFilters(library, shelf) else libraryItems
        val sorted = if (refilter || Refresh.SORT in changes) applySort(items) else items
        if (shelf == selectedShelf) {
            sectionLibrary(sorted)
        } else {
            requestFilterUpdate()
        }
    }

    private fun reorderCategories(categories: List<Category>) {
        val sortedCategories = categories.sortedBy { it.order }
        sortedCategories.forEachIndexed { i, category -> category.order = i }
        db.insertCategories(sortedCategories).executeAsBlocking()
    }

    fun switchSection(order: Int) {
        preferences.lastUsedCategory().set(order)
        val category = categories.find { it.order == order }?.id ?: return
        currentCategory = category
        view?.onNextLibraryUpdate(sectionedLibraryItems[currentCategory] ?: blankItem())
    }

    fun blankItem(id: Int = currentCategory): List<LibraryItem> =
        listOf(
            LibraryItem(
                LibraryManga.createBlank(id),
                LibraryHeaderItem({ getCategory(id) }, id),
                viewContext,
            ),
        )

    fun restoreLibrary() {
        val items = libraryItems
        val show = showAllCategories || !libraryIsGrouped || categories.size == 1
        sectionedLibraryItems = items.groupBy { it.header.category.id!! }.toMutableMap()
        if (!show && currentCategory == -1) {
            currentCategory = categories
                .find {
                    it.order == preferences.lastUsedCategory().get()
                }?.id ?: 0
        }
        view?.onNextLibraryUpdate(
            if (!show) {
                sectionedLibraryItems[currentCategory]
                    ?: if (selectedShelf == LibraryShelf.ALL) {
                            sectionedLibraryItems[categories.firstOrNull()?.id] ?: blankItem()
                        } else {
                            blankItem(currentCategory)
                        }
            } else {
                libraryItems
            },
            true,
        )
    }

    fun getMangaInCategories(catId: Int?): List<LibraryManga>? {
        catId ?: return null
        return allLibraryItems.filter { it.header.category.id == catId }.map { it.manga }
    }

    private suspend fun sectionLibrary(
        items: List<LibraryItem>,
        freshStart: Boolean = false,
    ) {
        libraryItems = items
        val showAll =
            showAllCategories ||
                !libraryIsGrouped ||
                categories.size <= 1
        sectionedLibraryItems = items.groupBy { it.header.category.id ?: 0 }.toMutableMap()
        if (!showAll && currentCategory == -1) {
            currentCategory = categories
                .find {
                    it.order == preferences.lastUsedCategory().get()
                }?.id ?: 0
        }
        withUIContext {
            // A newer group/category reload already queued should replace this snapshot.
            if (refreshQueue.hasPending(Refresh.LOAD)) return@withUIContext
            view?.onNextLibraryUpdate(
                if (!showAll) {
                    sectionedLibraryItems[currentCategory]
                        ?: if (selectedShelf == LibraryShelf.ALL) {
                            sectionedLibraryItems[categories.firstOrNull()?.id] ?: blankItem()
                        } else {
                            blankItem(currentCategory)
                        }
                } else {
                    libraryItems
                },
                freshStart,
            )
        }
    }

    /**
     * Applies library filters to the given list of manga.
     *
     * @param items the items to filter.
     */
    private fun applyFilters(items: List<LibraryItem>, shelf: LibraryShelf = selectedShelf): List<LibraryItem> {
        val filterDownloaded = preferences.filterDownloaded().get()

        val filterUnread = preferences.filterUnread().get()

        val filterCompleted = preferences.filterCompleted().get()

        val filterTracked = preferences.filterTracked().get()

        val filterMangaType = preferences.filterMangaType().get()

        val filterBookmarked = preferences.filterBookmarked().get()

        val showEmptyCategoriesWhileFiltering = preferences.showEmptyCategoriesWhileFiltering().get()

        val filterTrackers = FilterBottomSheet.FILTER_TRACKER

        val filtersOff =
            view?.isSubClass != true && shelf == LibraryShelf.ALL &&
                (filterDownloaded == 0 && filterUnread == 0 && filterCompleted == 0 &&
                    filterTracked == 0 && filterMangaType == 0 && filterBookmarked == 0)
        hasActiveFilters = !filtersOff
        val missingCategorySet = categories.mapNotNull { it.id }.toMutableSet()
        val hiddenByCategory by lazy { hiddenLibraryItems.groupBy { it.header.catId } }
        val tracksByManga by lazy { db.getLibraryTracks().executeAsBlocking().groupBy { it.manga_id } }
        val tracksFor: (LibraryItem) -> List<Track> = { tracksByManga[it.manga.id].orEmpty() }
        // Match the shelf independently of display badges and reuse values for titles in several categories.
        val partialHistory by lazy {
            if (preferences.incognitoMode().get()) emptySet() else LibraryContinueReading.partialMangaIds(db)
        }
        val downloads = mutableMapOf<Long?, Boolean>()
        fun matchesShelf(item: LibraryItem): Boolean {
            if (controllerIsSubClass || shelf == LibraryShelf.ALL) return true
            val manga = item.manga
            return shelf.matches(
                read = manga.read,
                unread = manga.unread,
                completed = manga.status == SManga.COMPLETED,
                hasPartialHistory = shelf == LibraryShelf.READING && manga.read == 0 && manga.id?.let { it in partialHistory } == true,
                downloaded = {
                    downloads.getOrPut(manga.id) {
                        manga.isLocal() || if (item.downloadCount >= 0) item.downloadCount > 0 else downloadManager.getDownloadCount(manga) > 0
                    }
                },
            )
        }
        val filteredItems =
            items
                .filter f@{ item ->
                    if (!showEmptyCategoriesWhileFiltering && item.manga.isHidden()) {
                        val subItems = hiddenByCategory[item.header.catId].orEmpty()
                        if (subItems.isEmpty()) {
                            return@f filtersOff
                        } else {
                            return@f subItems.any {
                                matchesShelf(it) && matchesFilters(
                                    it,
                                    filterDownloaded,
                                    filterUnread,
                                    filterCompleted,
                                    filterTracked,
                                    filterMangaType,
                                    filterBookmarked,
                                    filterTrackers,
                                    tracksFor,
                                )
                            }
                        }
                    } else if (item.manga.isBlank() || item.manga.isHidden()) {
                        missingCategorySet.remove(item.header.catId)
                        return@f if (showAllCategories) {
                            filtersOff || showEmptyCategoriesWhileFiltering
                        } else {
                            true
                        }
                    }
                    val matches =
                        matchesShelf(item) && matchesFilters(
                            item,
                            filterDownloaded,
                            filterUnread,
                            filterCompleted,
                            filterTracked,
                            filterMangaType,
                            filterBookmarked,
                            filterTrackers,
                            tracksFor,
                        )
                    if (matches) {
                        missingCategorySet.remove(item.header.catId)
                    }
                    matches
                }.toMutableList()
        if (showEmptyCategoriesWhileFiltering) {
            missingCategorySet.forEach {
                filteredItems.add(blankItem(it).first())
            }
        }
        return filteredItems
    }

    private fun matchesFilters(
        item: LibraryItem,
        filterDownloaded: Int,
        filterUnread: Int,
        filterCompleted: Int,
        filterTracked: Int,
        filterMangaType: Int,
        filterBookmarked: Int,
        filterTrackers: String,
        tracksFor: (LibraryItem) -> List<Track>,
    ): Boolean {
        (view as? FilteredLibraryController)?.let {
            return matchesCustomFilters(item, it, filterTrackers, tracksFor)
        }

        if (filterUnread == STATE_INCLUDE && item.manga.unread == 0) return false
        if (filterUnread == STATE_EXCLUDE && item.manga.unread > 0) return false

        // Filter for unread chapters
        if (filterUnread == 3 && !(item.manga.unread > 0 && !item.manga.hasRead)) return false
        if (filterUnread == 4 && !(item.manga.unread > 0 && item.manga.hasRead)) return false

        if (filterBookmarked == STATE_INCLUDE && item.manga.bookmarkCount == 0) return false
        if (filterBookmarked == STATE_EXCLUDE && item.manga.bookmarkCount > 0) return false

        if (filterMangaType > 0) {
            if (if (filterMangaType == Manga.TYPE_MANHWA) {
                    item.manga.seriesType(sourceManager = sourceManager) !in arrayOf(filterMangaType, Manga.TYPE_WEBTOON)
                } else {
                    filterMangaType != item.manga.seriesType(sourceManager = sourceManager)
                }
            ) {
                return false
            }
        }

        // Filter for completed status of manga
        if (filterCompleted == STATE_INCLUDE && item.manga.status != SManga.COMPLETED) return false
        if (filterCompleted == STATE_EXCLUDE && item.manga.status == SManga.COMPLETED) return false

        if (!matchesFilterTracking(item, filterTracked, filterTrackers, tracksFor)) return false

        // Filter for downloaded manga
        if (filterDownloaded != STATE_IGNORE) {
            val isDownloaded =
                when {
                    item.manga.isLocal() -> true
                    item.downloadCount != -1 -> item.downloadCount > 0
                    else -> downloadManager.getDownloadCount(item.manga) > 0
                }
            return if (filterDownloaded == STATE_INCLUDE) isDownloaded else !isDownloaded
        }
        return true
    }

    private fun matchesCustomFilters(
        item: LibraryItem,
        customFilters: FilteredLibraryController,
        filterTrackers: String,
        tracksFor: (LibraryItem) -> List<Track>,
    ): Boolean {
        val statuses = customFilters.filterStatus
        if (statuses.isNotEmpty()) {
            if (item.manga.status !in statuses) return false
        }
        val seriesTypes = customFilters.filterMangaType
        if (seriesTypes.isNotEmpty()) {
            if (item.manga.seriesType(sourceManager = sourceManager) !in seriesTypes) return false
        }
        val languages = customFilters.filterLanguages
        if (languages.isNotEmpty()) {
            if (getLanguage(item.manga) !in languages) return false
        }
        val sources = customFilters.filterSources
        if (sources.isNotEmpty()) {
            if (item.manga.source !in sources) return false
        }
        val trackingScore = customFilters.filterTrackingScore
        if (trackingScore > 0 || trackingScore == -1) {
            val tracks = tracksFor(item)

            val hasTrack =
                loggedServices.any { service ->
                    tracks.any { it.sync_id == service.id }
                }
            if (trackingScore > 0 && !hasTrack) return false

            if (getMeanScoreToInt(tracks) != trackingScore) return false
        }
        if (!matchesFilterTracking(item, customFilters.filterTracked, filterTrackers, tracksFor)) return false
        val startingYear = customFilters.filterStartYear
        if (startingYear > 0) {
            val mangaStartingYear = item.manga.getStartYear()
            if (mangaStartingYear != startingYear) return false
        }
        val mangaLength = customFilters.filterLength
        if (mangaLength != null) {
            if (item.manga.totalChapters !in mangaLength) return false
        }
        val categories = customFilters.filterCategories
        if (categories.isNotEmpty()) {
            if (item.manga.category !in categories) return false
        }
        val tags = customFilters.filterTags
        if (tags.isNotEmpty()) {
            val genres = item.manga.getGenres() ?: return false
            if (tags.any { tag -> genres.none { it.equals(tag, true) } }) return false
        }
        return true
    }

    /**
     * Get mean score rounded to int of a single manga
     */
    private fun getMeanScoreToInt(tracks: List<Track>): Int {
        val scoresList =
            tracks
                .filter { it.score > 0 }
                .mapNotNull { it.get10PointScore() }
        return if (scoresList.isEmpty()) -1 else scoresList.average().roundToInt().coerceIn(1..10)
    }

    private fun LibraryManga.getStartYear(): Int {
        if (db.getChapters(id).executeAsBlocking().any { it.read }) {
            val chapters = db.getHistoryByMangaId(id!!).executeAsBlocking().filter { it.last_read > 0 }
            val date = chapters.minOfOrNull { it.last_read } ?: return -1
            val cal = Calendar.getInstance().apply { timeInMillis = date }
            return if (date <= 0L) -1 else cal.get(Calendar.YEAR)
        }
        return -1
    }

    /**
     * Convert the score to a 10 point score
     */
    private fun Track.get10PointScore(): Float? {
        val service = trackManager.getService(this.sync_id)
        return service?.get10PointScore(this.score)
    }

    private fun matchesFilterTracking(
        item: LibraryItem,
        filterTracked: Int,
        filterTrackers: String,
        tracksFor: (LibraryItem) -> List<Track>,
    ): Boolean {
        // Filter for tracked (or per tracked service)
        if (filterTracked != STATE_IGNORE) {
            val tracks = tracksFor(item)

            val hasTrack =
                loggedServices.any { service ->
                    tracks.any { it.sync_id == service.id }
                }
            val service =
                if (filterTrackers.isNotEmpty()) {
                    loggedServices.find {
                        context.getString(it.nameRes()) == filterTrackers
                    }
                } else {
                    null
                }
            if (filterTracked == STATE_INCLUDE) {
                if (!hasTrack) return false
                if (filterTrackers.isNotEmpty()) {
                    if (service != null) {
                        val hasServiceTrack = tracks.any { it.sync_id == service.id }
                        if (!hasServiceTrack) return false
                        if (filterTracked == STATE_EXCLUDE) return false
                    }
                }
            } else if (filterTracked == STATE_EXCLUDE) {
                if (hasTrack && filterTrackers.isEmpty()) return false
                if (filterTrackers.isNotEmpty()) {
                    if (service != null) {
                        val hasServiceTrack = tracks.any { it.sync_id == service.id }
                        if (hasServiceTrack) return false
                    }
                }
            }
        }
        return true
    }

    /**
     * Sets downloaded chapter count to each manga.
     *
     * @param itemList the map of manga.
     */
    private fun setDownloadCount(itemList: List<LibraryItem>) {
        if (!preferences.downloadBadge().get()) {
            // Unset download count if the preference is not enabled.
            for (item in itemList) {
                item.downloadCount = -1
            }
            return
        }

        for (item in itemList) {
            item.downloadCount = downloadManager.getDownloadCount(item.manga)
        }
    }

    private fun setUnreadBadge(itemList: List<LibraryItem>) {
        val unreadType = preferences.unreadBadgeType().get()
        for (item in itemList) {
            item.unreadType = unreadType
        }
    }

    private fun setSourceLanguage(itemList: List<LibraryItem>) {
        val showLanguageBadges = preferences.languageBadge().get()
        for (item in itemList) {
            item.sourceLanguage = if (showLanguageBadges) getLanguage(item.manga) else null
        }
    }

    private fun getLanguage(manga: Manga): String? =
        if (manga.isLocal()) {
            LocalSource.getMangaLang(manga, context)
        } else {
            sourceManager.get(manga.source)?.lang
        }

    /**
     * Applies library sorting to the given list of manga.
     *
     * @param itemList the map to sort.
     */
    private data class SortRow(val item: LibraryItem, val category: Category, val title: String) {
        val manga get() = item.manga
    }

    private data class SortSettings(
        val order: Int,
        val mode: LibrarySort?,
        val ascending: Boolean,
        val dynamic: Boolean,
        val manualOrder: LibraryOrderIndex?,
    )

    private fun applySort(itemList: List<LibraryItem>): List<LibraryItem> {
        val lastReadManga by lazy {
            var counter = 0
            db.getLastReadManga().executeAsBlocking().associate { it.id!! to counter++ }
        }
        val lastFetchedManga by lazy {
            var counter = 0
            db.getLastFetchedManga().executeAsBlocking().associate { it.id!! to counter++ }
        }

        // Resolve category and normalized title once per row, not per comparator call.
        val categoriesByHeader = mutableMapOf<Int, Category>()
        val removeArticles = preferences.removeArticles().get()
        val rows = itemList.map { item ->
            val category = categoriesByHeader.getOrPut(item.header.catId) { item.header.category }
            val title = if (removeArticles) item.manga.title.removeArticles() else item.manga.title
            SortRow(item, category, title)
        }
        val originalCategoryOrder = allCategories.associate { it.id to it.order }
        // Preserve default-sort initialization but never perform DB writes inside a comparator.
        val categoriesById = categoriesByHeader.values.associateBy { it.id }
        rows.groupingBy { it.category.id }.eachCount().forEach { (id, count) ->
            if (count < 2) return@forEach
            val category = categoriesById[id] ?: return@forEach
            if (category.mangaOrder.isEmpty() && category.mangaSort == null) {
                category.changeSortTo(preferences.librarySortingMode().get())
                if (category.id == 0) {
                    preferences.defaultMangaOrder().set(category.mangaSort.toString())
                } else if (!category.isDynamic) {
                    db.insertCategory(category).executeAsBlocking()
                }
            }
        }

        // A user may choose a new order while a background sort is running.
        val settings = categoriesById.mapValues { (_, category) ->
            SortSettings(
                order = category.order,
                mode = category.mangaSort?.let { category.sortingMode() ?: LibrarySort.Title },
                ascending = category.isAscending(),
                dynamic = category.isDynamic,
                manualOrder = category.mangaOrder.takeIf { category.mangaSort == null && it.isNotEmpty() }
                    ?.let(::LibraryOrderIndex),
            )
        }
        fun alphabetical(first: SortRow, second: SortRow): Int = first.title.compareTo(second.title, ignoreCase = true)
        val sortFn: (SortRow, SortRow) -> Int = { i1, i2 ->
            if (i1.category.id == i2.category.id) {
                val category = settings.getValue(i1.category.id)
                val compare =
                    when {
                        category.mode != null -> {
                            var sort =
                                when (category.mode) {
                                    LibrarySort.Title -> alphabetical(i1, i2)
                                    LibrarySort.LatestChapter -> i2.manga.last_update.compareTo(i1.manga.last_update)
                                    LibrarySort.Unread ->
                                        when {
                                            i1.manga.unread == i2.manga.unread -> 0
                                            i1.manga.unread == 0 -> if (category.ascending) 1 else -1
                                            i2.manga.unread == 0 -> if (category.ascending) -1 else 1
                                            else -> i1.manga.unread.compareTo(i2.manga.unread)
                                        }
                                    LibrarySort.LastRead -> {
                                        val first = lastReadManga[i1.manga.id!!] ?: lastReadManga.size
                                        val second = lastReadManga[i2.manga.id!!] ?: lastReadManga.size
                                        first.compareTo(second)
                                    }
                                    LibrarySort.TotalChapters -> i1.manga.totalChapters.compareTo(i2.manga.totalChapters)
                                    LibrarySort.DateFetched -> {
                                        val first = lastFetchedManga[i1.manga.id!!] ?: lastFetchedManga.size
                                        val second = lastFetchedManga[i2.manga.id!!] ?: lastFetchedManga.size
                                        first.compareTo(second)
                                    }
                                    LibrarySort.DateAdded -> i2.manga.date_added.compareTo(i1.manga.date_added)
                                    LibrarySort.DragAndDrop -> {
                                        if (category.dynamic) {
                                            val first = originalCategoryOrder[i1.manga.category] ?: 0
                                            val second = originalCategoryOrder[i2.manga.category] ?: 0
                                            first.compareTo(second)
                                        } else {
                                            alphabetical(i1, i2)
                                        }
                                    }
                                }
                            if (!category.ascending) sort *= -1
                            sort
                        }
                        category.manualOrder != null -> category.manualOrder.compare(i1.manga.id, i2.manga.id)
                        else -> 0
                    }
                // Tie-break order remains alphabetical, including descending modes.
                if (compare == 0) alphabetical(i1, i2) else compare
            } else {
                settings.getValue(i1.category.id).order.compareTo(settings.getValue(i2.category.id).order)
            }
        }
        return rows.sortedWith(Comparator(sortFn)).map { it.item }
    }

    /** Gets the category by id
     *
     * @param categoryId id of the category to get
     */
    private fun getCategory(categoryId: Int): Category {
        val category = categories.find { categoryId == it.id } ?: createDefaultCategory()
        category.isAlone = categories.size <= 1
        return category
    }

    /**
     * Get the categories and all its manga from the database.
     *
     * @return an list of all the manga in a itemized form.
     */
    private fun getLibraryFromDB(): Pair<List<LibraryItem>, List<LibraryItem>> {
        val categories = db.getCategories().executeAsBlocking().toMutableList()
        var libraryManga = db.getLibraryMangas().executeAsBlocking()
        val group = groupType
        val forceShowAll = forceShowAllCategories
        val showAll = forceShowAll || preferences.showAllCategories().get()
        val libraryIsGrouped = group != UNGROUPED
        if (group > BY_DEFAULT) {
            libraryManga = libraryManga.distinctBy { it.id }
        }
        val hiddenItems = mutableListOf<LibraryItem>()

        val items =
            if (group <= BY_DEFAULT || !libraryIsGrouped) {
                val categoryAll =
                    Category.createAll(
                        context,
                        preferences.librarySortingMode().get(),
                        preferences.librarySortingAscending().get(),
                    )
                val catItemAll = LibraryHeaderItem({ categoryAll }, -1)
                val categorySet = mutableSetOf<Int>()
                val headerItems =
                    (
                        categories.mapNotNull { category ->
                            val id = category.id
                            if (id == null) {
                                null
                            } else {
                                id to LibraryHeaderItem({ getCategory(id) }, id)
                            }
                        } + (-1 to catItemAll) + (0 to LibraryHeaderItem({ getCategory(0) }, 0))
                    ).toMap()

                val items =
                    libraryManga
                        .mapNotNull {
                            val headerItem =
                                (
                                    if (!libraryIsGrouped) {
                                        catItemAll
                                    } else {
                                        headerItems[it.category]
                                    }
                                ) ?: return@mapNotNull null
                            categorySet.add(it.category)
                            LibraryItem(it, headerItem, viewContext)
                        }.toMutableList()

                val categoriesHidden =
                    if (forceShowAll || controllerIsSubClass) {
                        emptySet()
                    } else {
                        preferences
                            .collapsedCategories()
                            .get()
                            .mapNotNull { it.toIntOrNull() }
                            .toSet()
                    }

                if (categorySet.contains(0)) categories.add(0, createDefaultCategory())
                if (libraryIsGrouped) {
                    val byCategory = items.groupBy { it.manga.category }
                    val collapsed = mutableSetOf<Int>()
                    categories.forEach { category ->
                        val catId = category.id ?: return@forEach
                        if (catId > 0 &&
                            !categorySet.contains(catId) &&
                            (catId !in categoriesHidden || !showAll)
                        ) {
                            val headerItem = headerItems[catId]
                            if (headerItem != null) {
                                items.add(
                                    LibraryItem(LibraryManga.createBlank(catId), headerItem, viewContext),
                                )
                            }
                        } else if (catId in categoriesHidden && showAll && categories.size > 1) {
                            val mangaToRemove = byCategory[catId].orEmpty()
                            val mergedTitle =
                                mangaToRemove.joinToString("-") {
                                    it.manga.title + "-" + it.manga.author
                                }
                            hiddenItems.addAll(mangaToRemove)
                            collapsed.add(catId)
                            val headerItem = headerItems[catId]
                            if (headerItem != null) {
                                items.add(
                                    LibraryItem(
                                        LibraryManga.createHide(
                                            catId,
                                            mergedTitle,
                                            mangaToRemove.size,
                                        ),
                                        headerItem,
                                        viewContext,
                                    ),
                                )
                            }
                        }
                    }
                    items.removeAll { it.manga.category in collapsed && !it.manga.isHidden() }
                }

                categories.forEach {
                    it.isHidden = it.id in categoriesHidden && showAll && categories.size > 1
                }
                this.categories =
                    if (!libraryIsGrouped) {
                        arrayListOf(categoryAll)
                    } else {
                        categories
                    }

                items
            } else {
                val (items, customCategories) = getCustomMangaItems(libraryManga, hiddenItems, group)
                this.categories = customCategories
                items
            }

        this.allCategories = categories

        return items to hiddenItems
    }

    private fun getCustomMangaItems(
        libraryManga: List<LibraryManga>,
        hiddenItems: MutableList<LibraryItem>,
        group: Int,
    ): Pair<List<LibraryItem>, List<Category>> {
        val tagItems: MutableMap<String, LibraryHeaderItem> = mutableMapOf()

        // internal function to make headers
        fun makeOrGetHeader(
            name: String,
            checkNameSwap: Boolean = false,
        ): LibraryHeaderItem {
            return if (tagItems.containsKey(name)) {
                tagItems[name]!!
            } else {
                if (checkNameSwap && name.contains(" ")) {
                    val swappedName = name.split(" ").reversed().joinToString(" ")
                    if (tagItems.containsKey(swappedName)) {
                        return tagItems[swappedName]!!
                    }
                }
                val headerItem = LibraryHeaderItem({ getCategory(it) }, tagItems.count())
                tagItems[name] = headerItem
                headerItem
            }
        }

        val unknown = context.getString(R.string.unknown)
        val tracksByManga by lazy { db.getLibraryTracks().executeAsBlocking().groupBy { it.manga_id } }
        val items =
            libraryManga
                .map { manga ->
                    when (group) {
                        BY_TAG -> {
                            val tags =
                                if (manga.genre.isNullOrBlank()) {
                                    listOf(unknown)
                                } else {
                                    manga.genre?.split(",")?.mapNotNull {
                                        val tag = it.trim().capitalizeWords()
                                        tag.ifBlank { null }
                                    } ?: listOf(unknown)
                                }
                            tags.map {
                                LibraryItem(manga, makeOrGetHeader(it), viewContext)
                            }
                        }
                        BY_TRACK_STATUS -> {
                            val tracks = tracksByManga[manga.id].orEmpty()
                            val track =
                                tracks.find { track ->
                                    loggedServices.any { it.id == track?.sync_id }
                                }
                            val service = loggedServices.find { it.id == track?.sync_id }
                            val status: String =
                                if (track != null && service != null) {
                                    if (loggedServices.size > 1) {
                                        service.getGlobalStatus(track.status)
                                    } else {
                                        service.getStatus(track.status)
                                    }
                                } else {
                                    view?.view?.context?.getString(R.string.not_tracked) ?: ""
                                }
                            listOf(LibraryItem(manga, makeOrGetHeader(status), viewContext))
                        }
                        BY_SOURCE -> {
                            val source = sourceManager.getOrStub(manga.source)
                            listOf(
                                LibraryItem(
                                    manga,
                                    makeOrGetHeader("${source.name}$sourceSplitter${source.id}"),
                                    viewContext,
                                ),
                            )
                        }
                        BY_AUTHOR -> {
                            if (manga.artist.isNullOrBlank() && manga.author.isNullOrBlank()) {
                                listOf(LibraryItem(manga, makeOrGetHeader(unknown), viewContext))
                            } else {
                                listOfNotNull(
                                    manga.author.takeUnless { it.isNullOrBlank() },
                                    manga.artist.takeUnless { it.isNullOrBlank() },
                                ).map {
                                    it.split(",", "/", " x ", " - ", ignoreCase = true).mapNotNull { name ->
                                        val author = name.trim()
                                        author.ifBlank { null }
                                    }
                                }.flatten()
                                    .distinct()
                                    .map {
                                        LibraryItem(manga, makeOrGetHeader(it, true), viewContext)
                                    }
                            }
                        }
                        BY_LANGUAGE -> {
                            val lang = getLanguage(manga)
                            listOf(
                                LibraryItem(
                                    manga,
                                    makeOrGetHeader(
                                        lang?.plus(langSplitter)?.plus(
                                            run {
                                                val locale = Locale.forLanguageTag(lang)
                                                locale
                                                    .getDisplayName(locale)
                                                    .replaceFirstChar { it.uppercase(locale) }
                                            },
                                        ) ?: unknown,
                                    ),
                                    viewContext,
                                ),
                            )
                        }
                        else -> listOf(LibraryItem(manga, makeOrGetHeader(context.mapStatus(manga.status)), viewContext)) // BY_STATUS
                    }
                }.flatten()
                .toMutableList()

        val hiddenDynamics =
            if (controllerIsSubClass) {
                emptySet()
            } else {
                preferences.collapsedDynamicCategories().get()
            }
        var headers =
            tagItems
                .map { item ->
                    Category
                        .createCustom(
                            item.key,
                            preferences.librarySortingMode().get(),
                            preferences.librarySortingAscending().get(),
                        ).apply {
                            id = item.value.catId
                            if (name.contains(sourceSplitter)) {
                                val split = name.split(sourceSplitter)
                                name = split.first()
                                sourceId = split.last().toLongOrNull()
                            } else if (name.contains(langSplitter)) {
                                val split = name.split(langSplitter)
                                name = split.last()
                                langId = split.first()
                            }
                            isHidden = getDynamicCategoryName(this, group) in hiddenDynamics
                        }
                }.sortedWith(
                    compareBy(String.CASE_INSENSITIVE_ORDER) {
                        if (group == BY_TRACK_STATUS) {
                            mapTrackingOrder(it.name)
                        } else {
                            it.name
                        }
                    },
                )
        if (preferences.collapsedDynamicAtBottom().get()) {
            headers = headers.filterNot { it.isHidden } + headers.filter { it.isHidden }
        }
        val byHeader = items.groupBy { it.header.catId }
        val collapsed = mutableSetOf<Int>()
        headers.forEach { category ->
            val catId = category.id ?: return@forEach
            val headerItem =
                tagItems[
                    when {
                        category.sourceId != null -> "${category.name}$sourceSplitter${category.sourceId}"
                        category.langId != null -> "${category.langId}$langSplitter${category.name}"
                        else -> category.name
                    },
                ]
            if (category.isHidden) {
                val mangaToRemove = byHeader[catId].orEmpty()
                val mergedTitle =
                    mangaToRemove.joinToString("-") {
                        it.manga.title + "-" + it.manga.author
                    }
                hiddenItems.addAll(mangaToRemove)
                collapsed.add(catId)
                if (headerItem != null) {
                    items.add(
                        LibraryItem(
                            LibraryManga.createHide(catId, mergedTitle, mangaToRemove.size),
                            headerItem,
                            viewContext,
                        ),
                    )
                }
            }
        }

        items.removeAll { it.header.catId in collapsed && !it.manga.isHidden() }
        headers.forEachIndexed { index, category -> category.order = index }
        return items to headers
    }

    private fun mapTrackingOrder(status: String): String {
        with(context) {
            return when (status) {
                getString(R.string.reading), getString(R.string.currently_reading) -> "1"
                getString(R.string.rereading) -> "2"
                getString(R.string.plan_to_read), getString(R.string.want_to_read) -> "3"
                getString(R.string.on_hold), getString(R.string.paused) -> "4"
                getString(R.string.completed) -> "5"
                getString(R.string.dropped) -> "6"
                else -> "7"
            }
        }
    }

    /** Create a default category with the sort set */
    private fun createDefaultCategory(): Category {
        val default = Category.createDefault(view?.applicationContext ?: context)
        default.order = -1
        val defOrder = preferences.defaultMangaOrder().get()
        if (defOrder.firstOrNull()?.isLetter() == true) {
            default.mangaSort = defOrder.first()
        } else {
            default.mangaOrder = defOrder.split("/").mapNotNull { it.toLongOrNull() }
        }
        return default
    }

    /** Requests the library to be filtered. */
    fun requestFilterUpdate() = requestRefresh(Refresh.FILTER)

    /** Requests the library to have download badges added/removed. */
    fun requestDownloadBadgesUpdate() = requestRefresh(Refresh.DOWNLOAD_BADGES)

    /** Requests the library to have unread badges changed. */
    fun requestUnreadBadgesUpdate() = requestRefresh(Refresh.UNREAD_BADGES)

    /** Requests the library to have language badges changed. */
    fun requestLanguageBadgesUpdate() = requestRefresh(Refresh.LANGUAGE_BADGES)

    /** Requests the library to be sorted. */
    private fun requestSortUpdate() = requestRefresh(Refresh.SORT)

    fun getMangaUrls(mangas: List<Manga>): List<String> {
        return mangas.mapNotNull { manga ->
            val source = sourceManager.get(manga.source) as? HttpSource ?: return@mapNotNull null
            source.getMangaUrl(manga)
        }
    }

    /**
     * Remove the selected manga from the library.
     *
     * @param mangas the list of manga to delete.
     */
    fun removeMangaFromLibrary(mangas: List<Manga>) {
        presenterScope.launch {
            // Create a set of the list
            val mangaToDelete = mangas.distinctBy { it.id }
            mangaToDelete.forEach { it.favorite = false }

            db.insertMangas(mangaToDelete).executeOnIO()
            getLibrary()
        }
    }

    /** Remove manga from the library and delete the downloads */
    fun confirmDeletion(
        mangas: List<Manga>,
        coverCacheToo: Boolean = true,
    ) {
        launchIO {
            val mangaToDelete = mangas.distinctBy { it.id }
            mangaToDelete.forEach { manga ->
                if (coverCacheToo) {
                    coverCache.deleteFromCache(manga)
                }
                val source = sourceManager.get(manga.source) as? HttpSource
                if (source != null) {
                    downloadManager.deleteManga(manga, source)
                }
            }
            if (!coverCacheToo) {
                requestDownloadBadgesUpdate()
            }
        }
    }

    /** Called when Library Service updates a manga, update the item as well */
    fun updateManga() {
        presenterScope.launch {
            getLibrary()
        }
    }

    /** Undo the removal of the manga once in library */
    fun reAddMangas(mangas: List<Manga>) {
        presenterScope.launch {
            val mangaToAdd = mangas.distinctBy { it.id }
            mangaToAdd.forEach { it.favorite = true }
            db.insertMangas(mangaToAdd).executeOnIO()
            (view as? FilteredLibraryController)?.updateStatsPage()
            getLibrary()
            mangaToAdd.forEach { db.insertManga(it).executeAsBlocking() }
        }
    }

    /** Returns first unread chapter of a manga */
    fun getFirstUnread(manga: Manga): Chapter? {
        val chapters = db.getChapters(manga).executeAsBlocking()
        return ChapterSort(manga, chapterFilter, preferences).getNextUnreadChapter(chapters, false)
    }

    /** Update a category's sorting */
    fun sortCategory(
        catId: Int,
        order: Char,
    ) {
        val category = categories.find { catId == it.id } ?: return
        category.mangaSort = order
        if (catId == -1 || category.isDynamic) {
            val sort = category.sortingMode() ?: LibrarySort.Title
            preferences.librarySortingMode().set(sort.mainValue)
            preferences.librarySortingAscending().set(category.isAscending())
            categories.forEach {
                it.mangaSort = category.mangaSort
            }
        } else if (catId >= 0) {
            if (category.id == 0) {
                preferences.defaultMangaOrder().set(category.mangaSort.toString())
            } else {
                Injekt.get<DatabaseHelper>().insertCategory(category).executeAsBlocking()
            }
        }
        requestSortUpdate()
    }

    /** Update a category's order */
    fun rearrangeCategory(
        catId: Int?,
        mangaIds: List<Long>,
    ) {
        presenterScope.launch {
            val category = categories.find { catId == it.id } ?: return@launch
            if (category.isDynamic) return@launch
            category.mangaSort = null
            category.mangaOrder = mangaIds
            if (category.id == 0) {
                preferences.defaultMangaOrder().set(mangaIds.joinToString("/"))
            } else {
                db.insertCategory(category).executeOnIO()
            }
            requestSortUpdate()
        }
    }

    /** Shift a manga's category via drag & drop */
    fun moveMangaToCategory(
        manga: LibraryManga,
        catId: Int?,
        mangaIds: List<Long>,
    ) {
        presenterScope.launch {
            val categoryId = catId ?: return@launch
            val category = categories.find { catId == it.id } ?: return@launch
            if (category.isDynamic) return@launch

            val oldCatId = manga.category
            manga.category = categoryId

            val mc = ArrayList<MangaCategory>()
            val categories =
                if (catId == 0) {
                    emptyList()
                } else {
                    db
                        .getCategoriesForManga(manga)
                        .executeOnIO()
                        .filter { it.id != oldCatId } + listOf(category)
                }

            for (cat in categories) {
                mc.add(MangaCategory.create(manga, cat))
            }

            db.setMangaCategories(mc, listOf(manga))

            if (category.mangaSort == null) {
                val ids = mangaIds.toMutableList()
                if (!ids.contains(manga.id!!)) ids.add(manga.id!!)
                category.mangaOrder = ids
                if (category.id == 0) {
                    preferences
                        .defaultMangaOrder()
                        .set(mangaIds.joinToString("/"))
                } else {
                    db.insertCategory(category).executeAsBlocking()
                }
            }
            getLibrary()
        }
    }

    /** Returns if manga is in a category by id */
    fun mangaIsInCategory(
        manga: LibraryManga,
        catId: Int?,
    ): Boolean {
        val categories = db.getCategoriesForManga(manga).executeAsBlocking().map { it.id }
        return catId in categories
    }

    fun toggleCategoryVisibility(categoryId: Int) {
        // if (categories.find { it.id == categoryId }?.isDynamic == true) return
        if (groupType == BY_DEFAULT) {
            val categoriesHidden =
                preferences
                    .collapsedCategories()
                    .get()
                    .mapNotNull {
                        it.toIntOrNull()
                    }.toMutableSet()
            if (categoryId in categoriesHidden) {
                categoriesHidden.remove(categoryId)
            } else {
                categoriesHidden.add(categoryId)
            }
            preferences
                .collapsedCategories()
                .set(categoriesHidden.map { it.toString() }.toMutableSet())
        } else {
            val categoriesHidden = preferences.collapsedDynamicCategories().get().toMutableSet()
            val category = getCategory(categoryId)
            val dynamicName = getDynamicCategoryName(category)
            if (dynamicName in categoriesHidden) {
                categoriesHidden.remove(dynamicName)
            } else {
                categoriesHidden.add(dynamicName)
            }
            preferences.collapsedDynamicCategories().set(categoriesHidden)
        }
        getLibrary()
    }

    private fun getDynamicCategoryName(category: Category, group: Int = groupType): String =
        group.toString() + dynamicCategorySplitter + (
            category.sourceId?.toString() ?: category.langId ?: category.name
        )

    fun toggleAllCategoryVisibility() {
        if (groupType == BY_DEFAULT) {
            if (allCategoriesExpanded()) {
                preferences
                    .collapsedCategories()
                    .set(allCategories.map { it.id.toString() }.toMutableSet())
            } else {
                preferences.collapsedCategories().set(mutableSetOf())
            }
        } else {
            if (allCategoriesExpanded()) {
                preferences.collapsedDynamicCategories() +=
                    categories.map {
                        getDynamicCategoryName(
                            it,
                        )
                    }
            } else {
                preferences.collapsedDynamicCategories() -=
                    categories.map {
                        getDynamicCategoryName(
                            it,
                        )
                    }
            }
        }
        getLibrary()
    }

    fun allCategoriesExpanded(): Boolean =
        if (groupType == BY_DEFAULT) {
            preferences.collapsedCategories().get().isEmpty()
        } else {
            categories.none { it.isHidden }
        }

    /** download All unread */
    fun downloadUnread(mangaList: List<Manga>) {
        presenterScope.launch {
            withContext(Dispatchers.IO) {
                mangaList.forEach { list ->
                    val chapters = db.getChapters(list).executeAsBlocking().filter { !it.read }
                    downloadManager.downloadChapters(list, chapters)
                }
            }
            if (preferences.downloadBadge().get()) {
                requestDownloadBadgesUpdate()
            }
        }
    }

    fun markReadStatus(
        mangaList: List<Manga>,
        markRead: Boolean,
    ): HashMap<Manga, List<Chapter>> {
        val mapMangaChapters = HashMap<Manga, List<Chapter>>()
        presenterScope.launchIO {
            mangaList.forEach { manga ->
                val oldChapters = db.getChapters(manga).executeAsBlocking()
                val chapters = oldChapters.copy()
                chapters.forEach {
                    it.read = markRead
                    it.last_page_read = 0
                }
                db.updateChaptersProgress(chapters).executeAsBlocking()

                mapMangaChapters[manga] = oldChapters
            }
            getLibrary()
        }
        return mapMangaChapters
    }

    fun undoMarkReadStatus(mangaList: HashMap<Manga, List<Chapter>>) {
        launchIO {
            mangaList.forEach { (_, chapters) ->
                db.updateChaptersProgress(chapters).executeAsBlocking()
            }
            getLibrary()
        }
    }

    fun confirmMarkReadStatus(
        mangaList: HashMap<Manga, List<Chapter>>,
        markRead: Boolean,
    ) {
        if (preferences.removeAfterMarkedAsRead() && markRead) {
            mangaList.forEach { (manga, oldChapters) ->
                deleteChapters(manga, oldChapters)
            }
            if (preferences.downloadBadge().get()) {
                requestDownloadBadgesUpdate()
            }
        }
    }

    private fun deleteChapters(
        manga: Manga,
        chapters: List<Chapter>,
    ) {
        sourceManager.get(manga.source)?.let { source ->
            downloadManager.deleteChapters(chapters, manga, source)
        }
    }

    companion object {
        private var lastLibraryItems: List<LibraryItem>? = null
        private var lastCategories: List<Category>? = null
        private var lastAllLibraryItems: List<LibraryItem>? = null
        private const val sourceSplitter = "◘•◘"
        private const val langSplitter = "⨼⨦⨠"
        private const val dynamicCategorySplitter = "▄╪\t▄╪\t▄"

        private val randomTags = arrayOf(0, 1, 2)
        private const val randomSource = 4
        private const val randomTitle = 3

        @Suppress("unused")
        private const val randomTag = 0
        private val randomGroupOfTags = arrayOf(1, 2)
        private const val randomGroupOfTagsNormal = 1

        @Suppress("unused")
        private const val randomGroupOfTagsNegate = 2

        fun onLowMemory() {
            lastLibraryItems = null
            lastCategories = null
            lastAllLibraryItems = null
        }

        suspend fun setSearchSuggestion(
            preferences: PreferencesHelper,
            db: DatabaseHelper,
            sourceManager: SourceManager,
        ) {
            val random: Random =
                run {
                    val cal = Calendar.getInstance()
                    cal.time = Date()
                    cal[Calendar.MINUTE] = 0
                    cal[Calendar.SECOND] = 0
                    cal[Calendar.MILLISECOND] = 0
                    Random(cal.time.time)
                }

            val recentManga by lazy {
                runBlocking {
                    RecentsPresenter.getRecentManga(true).map { it.first }
                }
            }
            val libraryManga by lazy { db.getLibraryMangas().executeAsBlocking() }
            preferences.librarySearchSuggestion().set(
                when (val value = random.nextInt(0, 5)) {
                    randomSource -> {
                        val distinctSources = libraryManga.distinctBy { it.source }
                        val randomSource =
                            sourceManager
                                .get(
                                    distinctSources.randomOrNull(random)?.source ?: 0L,
                                )?.name
                        randomSource?.chopByWords(30)
                    }
                    randomTitle -> {
                        libraryManga.randomOrNull(random)?.title?.chopByWords(30)
                    }
                    in randomTags -> {
                        val tags =
                            recentManga
                                .map {
                                    it.genre
                                        .orEmpty()
                                        .split(",")
                                        .map(String::trim)
                                }.flatten()
                                .filter { it.isNotBlank() }
                        val distinctTags = tags.distinct()
                        if (value in randomGroupOfTags && distinctTags.size > 6) {
                            val shortestTagsSort = distinctTags.sortedBy { it.length }
                            val offset = random.nextInt(0, distinctTags.size / 2 - 2)
                            var offset2 = random.nextInt(0, distinctTags.size / 2 - 2)
                            while (offset2 == offset) {
                                offset2 = random.nextInt(0, distinctTags.size / 2 - 2)
                            }
                            if (value == randomGroupOfTagsNormal) {
                                "${shortestTagsSort[offset]}, " + shortestTagsSort[offset2]
                            } else {
                                "${shortestTagsSort[offset]}, -" + shortestTagsSort[offset2]
                            }
                        } else {
                            val group = tags.groupingBy { it }.eachCount()
                            val groupedTags = distinctTags.sortedByDescending { group[it] }
                            groupedTags.take(8).randomOrNull(random)
                        }
                    }
                    else -> ""
                } ?: "",
            )

            if (preferences.showLibrarySearchSuggestions().isNotSet()) {
                preferences.showLibrarySearchSuggestions().set(true)
            }
            preferences.lastLibrarySuggestion().set(Date().time)
        }

        /** Give library manga to a date added based on min chapter fetch */
        fun updateDB() {
            val db: DatabaseHelper = Injekt.get()
            db.inTransaction {
                val libraryManga = db.getLibraryMangas().executeAsBlocking()
                libraryManga.forEach { manga ->
                    if (manga.date_added == 0L) {
                        val chapters = db.getChapters(manga).executeAsBlocking()
                        manga.date_added = chapters.minByOrNull { it.date_fetch }?.date_fetch ?: 0L
                        db.insertManga(manga).executeAsBlocking()
                    }
                }
            }
        }

        suspend fun updateRatiosAndColors() {
            val db: DatabaseHelper = Injekt.get()
            val libraryManga = db.getFavoriteMangas().executeOnIO()
            libraryManga.forEach { manga ->
                try {
                    withUIContext { MangaCoverMetadata.setRatioAndColors(manga) }
                } catch (_: Exception) {
                }
            }
            MangaCoverMetadata.savePrefs()
        }

        fun updateCustoms() {
            val db: DatabaseHelper = Injekt.get()
            val cc: CoverCache = Injekt.get()
            db.inTransaction {
                val libraryManga = db.getLibraryMangas().executeAsBlocking()
                libraryManga.forEach { manga ->
                    if (manga.thumbnail_url?.startsWith("custom", ignoreCase = true) == true) {
                        val file = cc.getCoverFile(manga)
                        if (file.exists()) {
                            file.renameTo(cc.getCustomCoverFile(manga))
                        }
                        manga.thumbnail_url =
                            manga.thumbnail_url!!.lowercase(Locale.ROOT).substringAfter("custom-")
                        db.insertManga(manga).executeAsBlocking()
                    }
                }
            }
        }
    }
}
