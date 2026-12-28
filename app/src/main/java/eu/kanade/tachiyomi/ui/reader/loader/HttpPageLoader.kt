package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.withIOContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.min

/**
 * Loader used to load chapters from an online source.
 */
class HttpPageLoader(
    private val chapter: ReaderChapter,
    private val source: HttpSource,
    private val chapterCache: ChapterCache = Injekt.get(),
    private val preferences: PreferencesHelper = Injekt.get(),
) : PageLoader() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * A queue used to manage requests one by one while allowing priorities.
     */
    private val queue = ReaderRequestQueue<ReaderPage>()

    @Volatile
    private var recentFetchMs: Long? = null

    private val preloadSize
        get() = ReaderPreloadPolicy.window(
            preferences.preloadSize().get(),
            Runtime.getRuntime().maxMemory(),
            recentFetchMs,
        )

    init {
        scope.launchIO {
            while (true) {
                val page = runInterruptible { queue.take() } ?: break
                if (page.status == Page.State.QUEUE) _loadPage(page)
            }
        }
    }

    /**
     * Recycles this loader and the active subscriptions and queue.
     */
    override fun recycle() {
        super.recycle()
        queue.close()
        scope.cancel()

        // Cache current page list progress for online chapters to allow a faster reopen
        val pages = chapter.pages
        if (pages != null) {
            launchIO {
                try {
                    // Convert to pages without reader information
                    val pagesToSave = pages.map { Page(it.index, it.url, it.imageUrl) }
                    chapterCache.putPageListToCache(chapter.chapter, pagesToSave)
                } catch (e: Throwable) {
                    if (e is CancellationException) {
                        throw e
                    }
                }
            }
        }
    }

    /**
     * Returns the page list for a chapter. It tries to return the page list from the local cache,
     * otherwise fallbacks to network.
     */
    override suspend fun getPages(): List<ReaderPage> {
        val pages =
            try {
                chapterCache.getPageListFromCache(chapter.chapter)
            } catch (e: Throwable) {
                if (e is CancellationException) {
                    throw e
                }
                source.getPageList(chapter.chapter)
            }
        return pages.mapIndexed { index, page ->
            // Don't trust sources and use our own indexing
            ReaderPage(index, page.url, page.imageUrl)
        }
    }

    /**
     * Loads a page through the queue. Handles re-enqueueing pages if they were evicted from the cache.
     */
    override suspend fun loadPage(page: ReaderPage) {
        withIOContext {
            val imageUrl = page.imageUrl

            // Check if the image has been deleted
            if (page.status == Page.State.READY && imageUrl != null && !chapterCache.isImageInCache(imageUrl)) {
                page.status = Page.State.QUEUE
            }

            // Automatically retry failed pages when subscribed to this page
            if (page.status == Page.State.ERROR) {
                page.status = Page.State.QUEUE
            }

            val queuedPages = mutableListOf<ReaderRequestQueue.Request<ReaderPage>>()
            if (page.status == Page.State.QUEUE) {
                queuedPages += queue.offer(page, ReaderRequestQueue.Priority.DISPLAY)
            }
            queuedPages += preloadNextPages(page, preloadSize)

            suspendCancellableCoroutine<Nothing> { continuation ->
                continuation.invokeOnCancellation {
                    queuedPages.forEach(queue::remove)
                }
            }
        }
    }

    /**
     * Preloads the given [amount] of pages after the [currentPage] with a lower priority.
     * @return requests added on behalf of this subscriber.
     */
    private fun preloadNextPages(
        currentPage: ReaderPage,
        amount: Int,
    ): List<ReaderRequestQueue.Request<ReaderPage>> {
        val pageIndex = currentPage.index
        val pages = currentPage.chapter.pages ?: return emptyList()
        if (pageIndex == pages.lastIndex) return emptyList()

        return pages
            .subList(pageIndex + 1, min(pageIndex + 1 + amount, pages.size))
            .mapNotNull {
                if (it.status == Page.State.QUEUE) {
                    queue.offer(it, ReaderRequestQueue.Priority.PREFETCH)
                } else {
                    null
                }
            }
    }

    /**
     * Retries a page. This method is only called from user interaction on the viewer.
     */
    override fun retryPage(page: ReaderPage) {
        if (page.status == Page.State.ERROR) {
            page.status = Page.State.QUEUE
        }
        if (page.status == Page.State.QUEUE) {
            queue.offer(page, ReaderRequestQueue.Priority.RETRY)
        }
    }

    /**
     * Loads the page, retrieving the image URL and downloading the image if necessary.
     * Downloaded images are stored in the chapter cache.
     *
     * @param page the page whose source image has to be downloaded.
     */
    private suspend fun _loadPage(page: ReaderPage) {
        try {
            if (page.imageUrl.isNullOrEmpty()) {
                page.status = Page.State.LOAD_PAGE
                page.imageUrl = source.getImageUrl(page)
            }
            val imageUrl = page.imageUrl!!

            if (!chapterCache.isImageInCache(imageUrl)) {
                page.status = Page.State.DOWNLOAD_IMAGE
                val started = System.nanoTime()
                val imageResponse = source.getImage(page)
                chapterCache.putImageToCache(imageUrl, imageResponse)
                val elapsedMs = (System.nanoTime() - started) / 1_000_000L
                // Smooth spikes; disk-cache hits don't distort network latency.
                recentFetchMs = recentFetchMs?.let { (it * 3 + elapsedMs) / 4 } ?: elapsedMs
            }

            page.stream = { chapterCache.getImageFile(imageUrl).inputStream() }
            page.status = Page.State.READY
        } catch (e: Throwable) {
            page.status = Page.State.ERROR
            if (e is CancellationException) {
                throw e
            }
        }
    }
}
