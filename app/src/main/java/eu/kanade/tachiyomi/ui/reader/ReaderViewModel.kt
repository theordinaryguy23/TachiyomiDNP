package eu.kanade.tachiyomi.ui.reader

import eu.kanade.tachiyomi.util.system.PreviewIsolation
import eu.kanade.tachiyomi.BuildConfig
import android.app.Application
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import androidx.annotation.ColorInt
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.History
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.data.track.TrackService
import eu.kanade.tachiyomi.source.LocalSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.manga.chapter.ChapterItem
import eu.kanade.tachiyomi.ui.reader.chapter.ReaderChapterItem
import eu.kanade.tachiyomi.ui.reader.loader.ChapterLoader
import eu.kanade.tachiyomi.ui.reader.loader.ChapterSelectionGate
import eu.kanade.tachiyomi.ui.reader.loader.DownloadPageLoader
import eu.kanade.tachiyomi.ui.reader.loader.HttpPageLoader
import eu.kanade.tachiyomi.ui.reader.loader.ReaderChapterPreloadPolicy
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.settings.OrientationType
import eu.kanade.tachiyomi.ui.reader.settings.ReadingModeType
import eu.kanade.tachiyomi.util.chapter.ChapterFilter
import eu.kanade.tachiyomi.util.chapter.ChapterSort
import eu.kanade.tachiyomi.util.chapter.ChapterUtil.Companion.preferredChapterName
import eu.kanade.tachiyomi.util.chapter.syncChaptersWithSource
import eu.kanade.tachiyomi.util.chapter.updateTrackChapterRead
import eu.kanade.tachiyomi.util.isLocal
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.system.ImageUtil
import eu.kanade.tachiyomi.util.system.executeOnIO
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.launchNonCancellable
import eu.kanade.tachiyomi.util.system.localeContext
import eu.kanade.tachiyomi.util.system.withIOContext
import eu.kanade.tachiyomi.util.system.withUIContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import rx.Completable
import rx.Subscription
import rx.schedulers.Schedulers
import timber.log.Timber
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.Date
import java.util.concurrent.CancellationException

/**
 * Presenter used by the activity to perform background operations.
 */
class ReaderViewModel(
    private val savedState: SavedStateHandle = SavedStateHandle(),
    private val db: DatabaseHelper = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val downloadManager: DownloadManager = Injekt.get(),
    private val coverCache: CoverCache = Injekt.get(),
    private val preferences: PreferencesHelper = Injekt.get(),
    private val chapterFilter: ChapterFilter = Injekt.get(),
) : ViewModel() {
    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    private val subscriptions = mutableListOf<Subscription>()

    private val downloadProvider = DownloadProvider(preferences.context)

    private val viewerFlagsMutex = Mutex()
    private var viewerFlagsGeneration = 0L

    private val eventChannel = Channel<Event>()
    val eventFlow = eventChannel.receiveAsFlow()

    /**
     * The manga loaded in the reader. It can be null when instantiated for a short time.
     */
    val manga: Manga?
        get() = state.value.manga

    val source: Source?
        get() = manga?.source?.let { sourceManager.getOrStub(it) }

    /**
     * The chapter id of the currently loaded chapter. Used to restore from process kill.
     */
    private var chapterId = savedState.get<Long>("chapter_id") ?: -1L
        set(value) {
            savedState["chapter_id"] = value
            field = value
        }

    /**
     * The chapter loader for the loaded manga. It'll be null until [manga] is set.
     */
    private var loader: ChapterLoader? = null

    /**
     * The time the chapter was started reading
     */
    private var chapterReadStartTime: Long? = null

    /**
     * Relay used when loading prev/next chapter needed to lock the UI (with a dialog).
     */
    private var finished = false
    private var chapterToDownload: Download? = null
    private val chapterSelections = ChapterSelectionGate()
    private var automaticTransition: Job? = null
    private var automaticTarget: ReaderChapter? = null
    private val preloadingChapters = mutableSetOf<ReaderChapter>()

    // The displayed page may already belong to an adjacent chapter before the model switches.
    // Persist this chapter's progress even if the user rapidly reverses direction or exits.
    private var displayedChapter: ReaderChapter? = null

    /**
     * Chapter list for the active manga. It's retrieved lazily and should be accessed for the first
     * time in a background thread to avoid blocking the UI.
     */
    private val chapterList by lazy {
        val manga = manga!!
        val dbChapters = db.getChapters(manga).executeAsBlocking()

        val selectedChapter =
            dbChapters.find { it.id == chapterId }
                ?: error("Requested chapter of id $chapterId not found in chapter list")

        val chaptersForReader =
            chapterFilter.filterChaptersForReader(dbChapters, manga, selectedChapter)
        val chapterSort = ChapterSort(manga, chapterFilter, preferences)
        chaptersForReader.sortedWith(chapterSort.sortComparator(true)).map(::ReaderChapter)
    }

    private var chapterItems = emptyList<ReaderChapterItem>()

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var hasTrackers: Boolean = false
    private val checkTrackers: (Manga) -> Unit = { manga ->
        val tracks = db.getTracks(manga).executeAsBlocking()

        hasTrackers = tracks.size > 0
    }

    init {
        var secondRun = false
        // To save state
        state
            .map { it.viewerChapters?.currChapter }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach { currentChapter ->
                chapterId = currentChapter.chapter.id!!
                if (secondRun || !currentChapter.chapter.read) {
                    currentChapter.requestedPage = currentChapter.chapter.last_page_read
                }
                secondRun = true
            }.launchIn(viewModelScope)
    }

    /**
     * Called when the user pressed the back button and is going to leave the reader. Used to
     * trigger deletion of the downloaded chapters.
     */
    fun onBackPressed() {
        if (finished) return
        finished = true
        chapterSelections.invalidate()
        automaticTransition?.cancel()
        deletePendingChapters()
        val currentChapters = state.value.viewerChapters
        if (currentChapters != null) {
            currentChapters.unref()
            saveReadingProgress(displayedChapter ?: currentChapters.currChapter)
            chapterToDownload?.let {
                downloadManager.addDownloadsToStartOfQueue(listOf(it))
            }
        }
    }

    /**
     * Called when the activity is saved and not changing configurations. It updates the database
     * to persist the current progress of the active chapter.
     */
    fun onSaveInstanceState() {
        val currentChapter = displayedChapter ?: getCurrentChapter() ?: return
        saveReadingProgress(currentChapter)
    }

    /**
     * Whether this presenter is initialized yet.
     */
    fun needsInit(): Boolean = manga == null

    /**
     * Initializes this presenter with the given [mangaId] and [initialChapterId]. This method will
     * fetch the manga from the database and initialize the initial chapter.
     */
    suspend fun init(
        mangaId: Long,
        initialChapterId: Long,
    ): Result<Boolean> {
        if (!needsInit()) return Result.success(true)
        return withIOContext {
            try {
                val manga = db.getManga(mangaId).executeAsBlocking()
                if (manga != null) {
                    mutableState.update { it.copy(manga = manga) }
                    if (chapterId == -1L) {
                        chapterId = initialChapterId
                    }

                    checkTrackers(manga)

                    NotificationReceiver.dismissNotification(
                        preferences.context,
                        manga.id!!.hashCode(),
                        Notifications.ID_NEW_CHAPTERS,
                    )

                    val source = sourceManager.getOrStub(manga.source)
                    val context = Injekt.get<Application>()
                    loader = ChapterLoader(context, downloadManager, downloadProvider, manga, source)

                    val loaded = loadChapter(loader!!, chapterList.first { chapterId == it.chapter.id }, chapterSelections.begin())
                    Result.success(loaded != null)
                } else {
                    // Unlikely but okay
                    Result.success(false)
                }
            } catch (e: Throwable) {
                if (e is CancellationException) {
                    throw e
                }
                Result.failure(e)
            }
        }
    }

    suspend fun getChapters(): List<ReaderChapterItem> {
        val manga = manga ?: return emptyList()
        chapterItems =
            withContext(Dispatchers.IO) {
                val chapterSort = ChapterSort(manga, chapterFilter, preferences)
                val dbChapters = db.getChapters(manga).executeAsBlocking()
                chapterSort
                    .getChaptersSorted(
                        dbChapters,
                        filterForReader = true,
                        currentChapter = getCurrentChapter()?.chapter,
                    ).map {
                        ReaderChapterItem(
                            it,
                            manga,
                            it.id == (getCurrentChapter()?.chapter?.id ?: chapterId),
                        )
                    }
            }

        return chapterItems
    }

    fun canLoadUrl(uri: Uri): Boolean {
        val host = uri.host ?: return false
        val delegatedSource = sourceManager.getDelegatedSource(host) ?: return false
        return delegatedSource.canOpenUrl(uri)
    }

    fun intentPageNumber(url: Uri): Int? {
        val host = url.host ?: return null
        val delegatedSource =
            sourceManager.getDelegatedSource(host) ?: error(
                preferences.context.getString(R.string.source_not_installed),
            )
        return delegatedSource.pageNumber(url)?.minus(1)
    }

    @Suppress("DEPRECATION")
    suspend fun loadChapterURL(url: Uri) {
        val host = url.host ?: return
        val context = Injekt.get<Application>()
        val delegatedSource =
            sourceManager.getDelegatedSource(host) ?: error(
                context.getString(R.string.source_not_installed),
            )
        val chapterUrl = delegatedSource.chapterUrl(url)
        val sourceId =
            delegatedSource.delegate?.id ?: error(
                context.getString(R.string.source_not_installed),
            )
        if (chapterUrl != null) {
            val dbChapter =
                db.getChapters(chapterUrl).executeOnIO().find {
                    val source = db.getManga(it.manga_id!!).executeOnIO()?.source ?: return@find false
                    if (source == sourceId) {
                        true
                    } else {
                        val httpSource = sourceManager.getOrStub(source) as? HttpSource
                        val domainName = delegatedSource.domainName
                        httpSource?.baseUrl?.contains(domainName) == true
                    }
                }
            if (dbChapter?.manga_id?.let { init(it, dbChapter.id!!).isSuccess } == true) {
                return
            }
        }
        val info = delegatedSource.fetchMangaFromChapterUrl(url)
        if (info != null) {
            val (chapter, manga, chapters) = info
            val id = db.insertManga(manga).executeOnIO().insertedId()
            manga.id = id ?: manga.id
            chapter.manga_id = manga.id
            val matchingChapterId =
                db
                    .getChapters(manga)
                    .executeOnIO()
                    .find { it.url == chapter.url }
                    ?.id
            if (matchingChapterId != null) {
                withContext(Dispatchers.Main) {
                    this@ReaderViewModel.init(manga.id!!, matchingChapterId)
                }
            } else {
                val chapterId: Long
                if (chapters.isNotEmpty()) {
                    val newChapters =
                        syncChaptersWithSource(
                            db,
                            chapters,
                            manga,
                            delegatedSource.delegate!!,
                        ).first
                    chapterId = newChapters.find { it.url == chapter.url }?.id
                        ?: error(context.getString(R.string.chapter_not_found))
                } else {
                    chapter.date_fetch = Date().time
                    chapterId = db.insertChapter(chapter).executeOnIO().insertedId() ?: error(
                        context.getString(R.string.unknown_error),
                    )
                }
                withContext(Dispatchers.Main) {
                    init(manga.id!!, chapterId)
                }
            }
        } else {
            error(context.getString(R.string.unknown_error))
        }
    }

    /**
     * Called when the user changed to the given [chapter] when changing pages from the viewer.
     * It's used only to set this chapter as active.
     */
    private suspend fun loadNewChapter(chapter: ReaderChapter, ticket: Long) {
        val loader = loader ?: return
        Timber.d("Loading ${chapter.chapter.url}")
        try {
            loadChapter(loader, chapter, ticket)
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            Timber.e(e)
        }
    }

    /**
     * Retain the canonical chapter while loading and publish only the newest selection.
     * A canceled/stale load releases its temporary reference instead of restoring old UI.
     */
    private suspend fun loadChapter(
        loader: ChapterLoader,
        requested: ReaderChapter,
        ticket: Long,
    ): ViewerChapters? {
        val chapter = withIOContext {
            chapterList.firstOrNull { it.chapter.id == requested.chapter.id }
                ?: state.value.viewerChapters?.let { chapters ->
                    listOfNotNull(chapters.currChapter, chapters.prevChapter, chapters.nextChapter)
                        .firstOrNull { it.chapter.id == requested.chapter.id }
                }
                ?: requested
        }
        var retained = false
        try {
            withUIContext {
                if (!finished && chapterSelections.isCurrent(ticket)) {
                    chapter.ref()
                    retained = true
                }
            }
            if (!retained) return null
            loader.loadChapter(chapter)
            val chapterPos = chapterList.indexOfFirst { it === chapter }
            val newChapters = ViewerChapters(
                chapter,
                chapterList.getOrNull(chapterPos - 1),
                chapterList.getOrNull(chapterPos + 1),
            )
            return withUIContext {
                if (finished || !chapterSelections.isCurrent(ticket)) return@withUIContext null

                // MutableStateFlow.update may retry its lambda; mutate refs only once on Main.
                val oldChapters = mutableState.value.viewerChapters
                chapterToDownload = deleteChapterFromDownloadQueue(newChapters.currChapter)
                newChapters.ref()
                oldChapters?.unref()
                if (displayedChapter == null) displayedChapter = chapter
                mutableState.update { it.copy(viewerChapters = newChapters) }
                newChapters
            }
        } finally {
            if (retained) withContext(NonCancellable + Dispatchers.Main.immediate) { chapter.unref() }
        }
    }

    /** Explicit next/previous/chapter-list selection takes precedence over speculation. */
    suspend fun loadChapter(chapter: ReaderChapter): Int? {
        val loader = loader ?: return null
        automaticTransition?.cancel()
        automaticTarget = null
        val ticket = chapterSelections.begin()
        Timber.d("Loading adjacent ${chapter.chapter.url}")
        mutableState.update { it.copy(isLoadingAdjacentChapter = true) }
        return try {
            val loaded = loadChapter(loader, chapter, ticket) ?: return null
            if (!chapterSelections.isCurrent(ticket)) return null
            val actual = loaded.currChapter.chapter
            if (actual.pages_left <= 1) 0 else actual.last_page_read
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            Timber.e(e)
            null
        } finally {
            if (chapterSelections.isCurrent(ticket)) {
                mutableState.update { it.copy(isLoadingAdjacentChapter = false) }
            }
        }
    }

    fun toggleBookmark(chapter: Chapter) {
        chapter.bookmark = !chapter.bookmark
        db.updateChapterProgress(chapter).executeAsBlocking()
    }

    /**
     * Called when the viewers decide it's a good time to preload a [chapter] and improve the UX so
     * that the user doesn't have to wait too long to continue reading.
     */
    private suspend fun preload(chapter: ReaderChapter, explicitRetry: Boolean) {
        val loader = loader ?: return
        // Check adjacency before/after I/O and retain the chapter while its loader is active.
        var retained = false
        try {
            withUIContext {
                val chapters = state.value.viewerChapters
                val pageLoader = chapter.pageLoader
                if (!finished && (chapters?.prevChapter === chapter || chapters?.nextChapter === chapter) &&
                    ReaderChapterPreloadPolicy.shouldStart(
                        state = chapter.state,
                        hasLoader = pageLoader != null,
                        onlineLoader = pageLoader is HttpPageLoader,
                        explicitRetry = explicitRetry,
                    ) &&
                    preloadingChapters.add(chapter)
                ) {
                    chapter.ref()
                    retained = true
                }
            }
            if (!retained) return
            val previousState = chapter.state
            loader.loadChapter(chapter, refreshDownloaded = true)
            withUIContext {
                val chapters = state.value.viewerChapters
                if (!finished && chapter.state !== previousState &&
                    (chapters?.prevChapter === chapter || chapters?.nextChapter === chapter)
                ) {
                    eventChannel.trySend(Event.ReloadViewerChapters)
                }
            }
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
        } finally {
            if (retained) withContext(NonCancellable + Dispatchers.Main.immediate) {
                preloadingChapters.remove(chapter)
                chapter.unref()
            }
        }
    }

    fun adjacentChapter(next: Boolean): ReaderChapter? {
        val chapters = state.value.viewerChapters
        return if (next) chapters?.nextChapter else chapters?.prevChapter
    }

    /**
     * Called every time a page changes on the reader. Used to mark the flag of chapters being
     * read, update tracking services, enqueue downloaded chapter deletion, and updating the active chapter if this
     * [page]'s chapter is different from the currently active.
     */
    fun onPageSelected(
        page: ReaderPage,
        hasExtraPage: Boolean,
    ) {
        val currentChapters = state.value.viewerChapters ?: return

        val selectedChapter = page.chapter
        if (finished) return
        val previousDisplayed = displayedChapter ?: currentChapters.currChapter
        if (previousDisplayed !== selectedChapter) {
            saveReadingProgress(previousDisplayed)
            setReadStartTime()
            displayedChapter = selectedChapter
        }

        // Save last page read and mark as read if needed
        selectedChapter.chapter.last_page_read = page.index
        selectedChapter.chapter.pages_left =
            (selectedChapter.pages?.size ?: page.index) - page.index
        val shouldTrack = !preferences.incognitoMode().get() || hasTrackers
        if (shouldTrack &&
            // For double pages, check if the second to last page is doubled up
            (
                (selectedChapter.pages?.lastIndex == page.index && page.firstHalf != true) ||
                    (hasExtraPage && selectedChapter.pages?.lastIndex?.minus(1) == page.index)
            )
        ) {
            selectedChapter.chapter.read = true
            updateTrackChapterAfterReading(selectedChapter)
            deleteChapterIfNeeded(selectedChapter)
        }

        if (!state.value.isLoadingAdjacentChapter) {
            if (selectedChapter !== currentChapters.currChapter) {
                if (automaticTarget !== selectedChapter) {
                    automaticTransition?.cancel()
                    automaticTarget = selectedChapter
                    val ticket = chapterSelections.begin()
                    automaticTransition = viewModelScope.launch {
                        try {
                            loadNewChapter(selectedChapter, ticket)
                        } finally {
                            if (chapterSelections.isCurrent(ticket)) automaticTarget = null
                        }
                    }
                }
            } else if (automaticTarget != null && automaticTarget !== selectedChapter) {
                // Quick reversal invalidates a pending adjacent transition.
                chapterSelections.invalidate()
                automaticTransition?.cancel()
                automaticTarget = null
            }
        }
        val pages = page.chapter.pages ?: return
        val inDownloadRange = page.number.toDouble() / pages.size > 0.2
        if (inDownloadRange) {
            downloadNextChapters()
        }
    }

    private fun downloadNextChapters() {
        val manga = manga ?: return
        if (getCurrentChapter()?.pageLoader !is DownloadPageLoader) return
        val nextChapter =
            state.value.viewerChapters
                ?.nextChapter
                ?.chapter ?: return
        val chaptersNumberToDownload = preferences.autoDownloadWhileReading().get()
        if (chaptersNumberToDownload == 0 || !manga.favorite) return
        val isNextChapterDownloaded = downloadManager.isChapterDownloaded(nextChapter, manga)
        if (isNextChapterDownloaded) {
            downloadAutoNextChapters(chaptersNumberToDownload, nextChapter.id)
        }
    }

    private fun downloadAutoNextChapters(
        choice: Int,
        nextChapterId: Long?,
    ) {
        val chaptersToDownload = getNextUnreadChaptersSorted(nextChapterId).take(choice - 1)
        if (chaptersToDownload.isNotEmpty()) {
            downloadChapters(chaptersToDownload)
        }
    }

    private fun getNextUnreadChaptersSorted(nextChapterId: Long?): List<ChapterItem> {
        val chapterSort = ChapterSort(manga!!, chapterFilter, preferences)
        return chapterList
            .map { ChapterItem(it.chapter, manga!!) }
            .filter { !it.read || it.id == nextChapterId }
            .sortedWith(chapterSort.sortComparator(true))
            .takeLastWhile { it.id != nextChapterId }
    }

    /**
     * Downloads the given list of chapters with the manager.
     * @param chapters the list of chapters to download.
     */
    private fun downloadChapters(chapters: List<ChapterItem>) {
        downloadManager.downloadChapters(manga!!, chapters.filter { !it.isDownloaded })
    }

    /**
     * Removes [currentChapter] from download queue
     * if setting is enabled and [currentChapter] is queued for download
     */
    private fun deleteChapterFromDownloadQueue(currentChapter: ReaderChapter): Download? =
        downloadManager.getChapterDownloadOrNull(currentChapter.chapter)?.apply {
            downloadManager.deletePendingDownloads(this)
        }

    /**
     * Determines if deleting option is enabled and nth to last chapter actually exists.
     * If both conditions are satisfied enqueues chapter for delete
     * @param currentChapter current chapter, which is going to be marked as read.
     */
    private fun deleteChapterIfNeeded(currentChapter: ReaderChapter) {
        // Determine which chapter should be deleted and enqueue
        val currentChapterPosition = chapterList.indexOf(currentChapter)
        val removeAfterReadSlots = preferences.removeAfterReadSlots().get()
        val chapterToDelete = chapterList.getOrNull(currentChapterPosition - removeAfterReadSlots)

        if (removeAfterReadSlots != 0 && chapterToDownload != null) {
            downloadManager.addDownloadsToStartOfQueue(listOf(chapterToDownload!!))
        } else {
            chapterToDownload = null
        }
        // Check if deleting option is enabled and chapter exists
        if (removeAfterReadSlots != -1 && chapterToDelete != null) {
            val excludedCategories = preferences.removeExcludeCategories().get().map(String::toInt)
            if (excludedCategories.any()) {
                val categories =
                    db
                        .getCategoriesForManga(manga!!)
                        .executeAsBlocking()
                        .mapNotNull { it.id }
                        .ifEmpty { listOf(0) }

                if (categories.any { it in excludedCategories }) return
            }

            enqueueDeleteReadChapters(chapterToDelete)
        }
    }

    /**
     * Called when reader chapter is changed in reader or when activity is paused.
     */
    private fun saveReadingProgress(readerChapter: ReaderChapter) {
        db.inTransaction {
            saveChapterProgress(readerChapter)
            saveChapterHistory(readerChapter)
        }
    }

    fun saveCurrentChapterReadingProgress() = (displayedChapter ?: getCurrentChapter())?.let { saveReadingProgress(it) }

    /**
     * Saves this [readerChapter]'s progress (last read page and whether it's read).
     * If incognito mode isn't on or has at least 1 tracker
     */
    private fun saveChapterProgress(readerChapter: ReaderChapter) {
        readerChapter.requestedPage = readerChapter.chapter.last_page_read
        if (!preferences.incognitoMode().get() || hasTrackers) {
            val chapterId = readerChapter.chapter.id ?: return
            db.getChapter(chapterId).executeAsBlocking()?.let { dbChapter ->
                readerChapter.chapter.bookmark = dbChapter.bookmark
            }
            db.updateChapterProgress(readerChapter.chapter).executeAsBlocking()
        }
    }

    /**
     * Saves this [readerChapter] last read history.
     */
    private fun saveChapterHistory(readerChapter: ReaderChapter) {
        if (!preferences.incognitoMode().get()) {
            val readAt = Date().time
            val chapterId = readerChapter.chapter.id ?: return
            val sessionReadDuration = chapterReadStartTime?.let { (readAt - it).coerceAtLeast(0) } ?: 0
            val oldTimeRead = db.getHistoryByChapterId(chapterId).executeAsBlocking()?.time_read ?: 0
            val history =
                History.create(readerChapter.chapter).apply {
                    last_read = readAt
                    time_read = sessionReadDuration + oldTimeRead
                }
            db.upsertHistoryLastRead(history).executeAsBlocking()
            chapterReadStartTime = null
        }
    }

    fun setReadStartTime() {
        chapterReadStartTime = Date().time
    }

    /**
     * Called from the activity to preload the given [chapter].
     */
    suspend fun preloadChapter(chapter: ReaderChapter, explicitRetry: Boolean = false) {
        preload(chapter, explicitRetry)
    }

    /**
     * Returns the currently active chapter.
     */
    fun getCurrentChapter(): ReaderChapter? = state.value.viewerChapters?.currChapter

    fun getChapterUrl(mainChapter: Chapter? = null): String? {
        val manga = manga ?: return null
        val source = getSource() ?: return null
        val chapter = mainChapter ?: getCurrentChapter()?.chapter ?: return null
        val chapterUrl =
            try {
                source.getChapterUrl(chapter)
            } catch (_: Exception) {
                null
            }
        return chapterUrl.takeIf { !it.isNullOrBlank() } ?: source.getChapterUrl(manga, chapter)
    }

    fun getSource() = manga?.source?.let { sourceManager.getOrStub(it) } as? HttpSource

    /**
     * Returns the viewer position used by this manga or the default one.
     */
    fun getMangaReadingMode(): Int {
        val default = preferences.defaultReadingMode()
        val manga = manga ?: return default
        val readerType = manga.defaultReaderType()
        if (manga.viewer_flags == -1) {
            val cantSwitchToLTR =
                (
                    readerType == ReadingModeType.LEFT_TO_RIGHT.flagValue &&
                        default != ReadingModeType.RIGHT_TO_LEFT.flagValue
                )
            if (manga.viewer_flags == -1) {
                manga.viewer_flags = 0
            }
            manga.readingModeType = if (cantSwitchToLTR) 0 else readerType
            db.updateViewerFlags(manga).asRxObservable().subscribe().let { subscriptions.add(it) }
        }
        return if (manga.readingModeType == 0) default else manga.readingModeType
    }

    /**
     * Updates the viewer position for the open manga.
     */
    fun setMangaReadingMode(readingModeType: Int) {
        val manga = manga ?: return
        manga.readingModeType = readingModeType
        state.value.viewerChapters?.currChapter?.let {
            it.requestedPage = it.chapter.last_page_read
        }
        persistViewerFlags(manga)
    }

    /**
     * Keep the in-memory selection immediate while serializing durable writes away from Main.
     * A write started here completes even if the reader closes; an obsolete write never reloads
     * the UI or blocks Main awaiting the rendezvous event channel.
     */
    private fun persistViewerFlags(manga: Manga) {
        val id = manga.id ?: return
        val flags = manga.viewer_flags
        val generation = ++viewerFlagsGeneration
        val snapshot = Manga.create(manga.source).apply {
            this.id = id
            viewer_flags = flags
        }
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable) {
                    viewerFlagsMutex.withLock {
                        withContext(Dispatchers.IO) {
                            db.updateViewerFlags(snapshot).executeAsBlocking()
                        }
                    }
                }
                if (generation == viewerFlagsGeneration && this@ReaderViewModel.manga?.id == id) {
                    // Refresh both orientation and viewer after the latest combined flags write.
                    eventChannel.send(Event.SetOrientation(getMangaOrientationType()))
                    eventChannel.send(Event.ReloadMangaAndChapters)
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Timber.e(error, "Could not save reader settings")
            }
        }
    }

    /**
     * Returns the orientation type used by this manga or the default one.
     */
    fun getMangaOrientationType(): Int {
        val default = preferences.defaultOrientationType().get()
        return when (manga?.orientationType) {
            OrientationType.DEFAULT.flagValue -> default
            else -> manga?.orientationType ?: default
        }
    }

    /**
     * Updates the orientation type for the open manga.
     */
    fun setMangaOrientationType(rotationType: Int) {
        val manga = manga ?: return
        manga.orientationType = rotationType
        persistViewerFlags(manga)
    }

    /**
     * Saves the image of this [page] in the given [directory] and returns the file location.
     */
    private fun saveImage(
        page: ReaderPage,
        directory: File,
        manga: Manga,
    ): File {
        val stream = page.stream!!
        val type = ImageUtil.findImageType(stream) ?: throw Exception("Not an image")
        val context = Injekt.get<Application>()

        directory.mkdirs()

        val chapter = page.chapter.chapter

        // Build destination file.
        val filename =
            DiskUtil.buildValidFilename(
                "${manga.title} - ${chapter.preferredChapterName(context, manga, preferences)}".take(225),
            ) + " - ${page.number}.${type.extension}"

        val destFile = File(directory, filename)
        stream().use { input ->
            destFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        return destFile
    }

    /**
     * Saves the image of [page1] and [page2] in the given [directory] and returns the file location.
     */
    private fun saveImages(
        page1: ReaderPage,
        page2: ReaderPage,
        isLTR: Boolean,
        @ColorInt bg: Int,
        directory: File,
        manga: Manga,
    ): File {
        val stream1 = page1.stream!!
        ImageUtil.findImageType(stream1) ?: throw Exception("Not an image")
        val stream2 = page2.stream!!
        ImageUtil.findImageType(stream2) ?: throw Exception("Not an image")
        val imageBytes = stream1().readBytes()
        val imageBitmap = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
            ?: throw Exception("Failed to decode first page bitmap")

        val imageBytes2 = stream2().readBytes()
        val imageBitmap2 = BitmapFactory.decodeByteArray(imageBytes2, 0, imageBytes2.size)
            ?: run {
                imageBitmap.recycle()
                throw Exception("Failed to decode second page bitmap")
            }

        val stream = try {
            ImageUtil.mergeBitmaps(imageBitmap, imageBitmap2, isLTR, bg)
        } finally {
            imageBitmap.recycle()
            imageBitmap2.recycle()
        }
        directory.mkdirs()

        val chapter = page1.chapter.chapter
        val context = Injekt.get<Application>()

        // Build destination file.
        val filename =
            DiskUtil.buildValidFilename(
                "${manga.title} - ${chapter.preferredChapterName(context, manga, preferences)}".take(225),
            ) + " - ${page1.number}-${page2.number}.jpg"

        val destFile = File(directory, filename)
        stream.use { input ->
            destFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        stream.close()
        return destFile
    }

    /**
     * Saves the image of this [page] on the pictures directory and notifies the UI of the result.
     * There's also a notification to allow sharing the image somewhere else or deleting it.
     */
    fun saveImage(page: ReaderPage) {
        if (page.status != Page.State.READY) return
        val manga = manga ?: return
        val context = Injekt.get<Application>()

        val notifier = SaveImageNotifier(context.localeContext)
        notifier.onClear()

        // Pictures directory.
        val baseDir =
            if (BuildConfig.IS_PREVIEW) PreviewIsolation.pictures(context).absolutePath else Environment.getExternalStorageDirectory().absolutePath +
                File.separator + Environment.DIRECTORY_PICTURES +
                File.separator + "TachiyomiDNP"
        val destDir =
            if (preferences.folderPerManga().get()) {
                File(baseDir + File.separator + DiskUtil.buildValidFilename(manga.title))
            } else {
                File(baseDir)
            }

        // Copy file in background.
        viewModelScope.launchNonCancellable {
            try {
                val file = saveImage(page, destDir, manga)
                DiskUtil.scanMedia(context, file)
                notifier.onComplete(file)
                eventChannel.send(Event.SavedImage(SaveImageResult.Success(file)))
            } catch (e: Exception) {
                notifier.onError(e.message)
                eventChannel.send(Event.SavedImage(SaveImageResult.Error(e)))
            }
        }
    }

    fun saveImages(
        firstPage: ReaderPage,
        secondPage: ReaderPage,
        isLTR: Boolean,
        @ColorInt bg: Int,
    ) {
        scope.launch {
            if (firstPage.status != Page.State.READY) return@launch
            if (secondPage.status != Page.State.READY) return@launch
            val manga = manga ?: return@launch
            val context = Injekt.get<Application>()

            val notifier = SaveImageNotifier(context.localeContext)
            notifier.onClear()

            // Pictures directory.
            val baseDir =
                if (BuildConfig.IS_PREVIEW) PreviewIsolation.pictures(context).absolutePath else Environment.getExternalStorageDirectory().absolutePath +
                    File.separator + Environment.DIRECTORY_PICTURES +
                    File.separator + "TachiyomiDNP"
            val destDir =
                if (preferences.folderPerManga().get()) {
                    File(baseDir + File.separator + DiskUtil.buildValidFilename(manga.title))
                } else {
                    File(baseDir)
                }

            try {
                val file = saveImages(firstPage, secondPage, isLTR, bg, destDir, manga)
                DiskUtil.scanMedia(context, file)
                notifier.onComplete(file)
                eventChannel.send(Event.SavedImage(SaveImageResult.Success(file)))
            } catch (e: Exception) {
                eventChannel.send(Event.SavedImage(SaveImageResult.Error(e)))
            }
        }
    }

    /**
     * Shares the image of this [page] and notifies the UI with the path of the file to share.
     * The image must be first copied to the internal partition because there are many possible
     * formats it can come from, like a zipped chapter, in which case it's not possible to directly
     * get a path to the file and it has to be decompresssed somewhere first. Only the last shared
     * image will be kept so it won't be taking lots of internal disk space.
     */
    fun shareImage(page: ReaderPage) {
        if (page.status != Page.State.READY) return
        val manga = manga ?: return
        val context = Injekt.get<Application>()

        val destDir = File(context.cacheDir, "shared_image")

        viewModelScope.launchNonCancellable {
            try {
                destDir.deleteRecursively() // Keep only the last shared file
                val file = saveImage(page, destDir, manga)
                eventChannel.send(Event.ShareImage(file, page))
            } catch (e: Exception) {
                Timber.e(e, "Failed to share image")
            }
        }
    }

    fun shareImages(
        firstPage: ReaderPage,
        secondPage: ReaderPage,
        isLTR: Boolean,
        @ColorInt bg: Int,
    ) {
        scope.launch {
            if (firstPage.status != Page.State.READY) return@launch
            if (secondPage.status != Page.State.READY) return@launch
            val manga = manga ?: return@launch
            val context = Injekt.get<Application>()

            val destDir = File(context.cacheDir, "shared_image")
            destDir.deleteRecursively()
            try {
                val file = saveImages(firstPage, secondPage, isLTR, bg, destDir, manga)
                eventChannel.send(Event.ShareImage(file, firstPage, secondPage))
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Sets the image of this [page] as cover and notifies the UI of the result.
     */
    fun setAsCover(page: ReaderPage) {
        if (page.status != Page.State.READY) return
        val manga = manga ?: return
        val stream = page.stream ?: return

        viewModelScope.launchNonCancellable {
            val result =
                try {
                    if (manga.isLocal()) {
                        val context = Injekt.get<Application>()
                        coverCache.deleteFromCache(manga)
                        LocalSource.updateCover(context, manga, stream())
                        R.string.cover_updated
                        SetAsCoverResult.Success
                    } else {
                        if (manga.favorite) {
                            coverCache.setCustomCoverToCache(manga, stream())
                            SetAsCoverResult.Success
                        } else {
                            SetAsCoverResult.AddToLibraryFirst
                        }
                    }
                } catch (e: Exception) {
                    SetAsCoverResult.Error
                }
            eventChannel.send(Event.SetCoverResult(result))
        }
    }

    /**
     * Results of the set as cover feature.
     */
    enum class SetAsCoverResult {
        Success,
        AddToLibraryFirst,
        Error,
    }

    /**
     * Results of the save image feature.
     */
    sealed class SaveImageResult {
        class Success(
            val file: File,
        ) : SaveImageResult()

        class Error(
            val error: Throwable,
        ) : SaveImageResult()
    }

    /**
     * Starts the service that updates the last chapter read in sync services. This operation
     * will run in a background thread and errors are ignored.
     */
    private fun updateTrackChapterAfterReading(readerChapter: ReaderChapter) {
        if (!preferences.autoUpdateTrack()) return

        launchIO {
            val newChapterRead = readerChapter.chapter.chapter_number
            val errors = updateTrackChapterRead(db, preferences, manga?.id, newChapterRead, true)
            if (errors.isNotEmpty()) {
                eventChannel.send(Event.ShareTrackingError(errors))
            }
        }
    }

    /**
     * Enqueues this [chapter] to be deleted when [deletePendingChapters] is called. The download
     * manager handles persisting it across process deaths.
     */
    private fun enqueueDeleteReadChapters(chapter: ReaderChapter) {
        if (!chapter.chapter.read) return
        val manga = manga ?: return

        Completable
            .fromCallable {
                downloadManager.enqueueDeleteChapters(listOf(chapter.chapter), manga)
            }.onErrorComplete()
            .subscribeOn(Schedulers.io())
            .subscribe().let { subscriptions.add(it) }
    }

    /**
     * Deletes all the pending chapters. This operation will run in a background thread and errors
     * are ignored.
     */
    private fun deletePendingChapters() {
        Completable
            .fromCallable { downloadManager.deletePendingChapters() }
            .onErrorComplete()
            .subscribeOn(Schedulers.io())
            .subscribe().let { subscriptions.add(it) }
    }

    data class State(
        val manga: Manga? = null,
        val viewerChapters: ViewerChapters? = null,
        val isLoadingAdjacentChapter: Boolean = false,
        val lastPage: Int? = null,
    )

    sealed class Event {
        object ReloadViewerChapters : Event()

        object ReloadMangaAndChapters : Event()

        data class SetOrientation(
            val orientation: Int,
        ) : Event()

        data class SetCoverResult(
            val result: SetAsCoverResult,
        ) : Event()

        data class SavedImage(
            val result: SaveImageResult,
        ) : Event()

        data class ShareImage(
            val file: File,
            val page: ReaderPage,
            val extraPage: ReaderPage? = null,
        ) : Event()

        data class ShareTrackingError(
            val errors: List<Pair<TrackService, String?>>,
        ) : Event()
    }

    override fun onCleared() {
        chapterSelections.invalidate()
        automaticTransition?.cancel()
        if (!finished) {
            finished = true
            state.value.viewerChapters?.unref()
        }
        super.onCleared()
        scope.cancel()
        subscriptions.forEach { it.unsubscribe() }
        subscriptions.clear()
    }
}
