package eu.kanade.tachiyomi.ui.reader.loader

import android.content.Context
import com.github.junrar.exception.UnsupportedRarV5Exception
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.LocalSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.util.system.withIOContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

/**
 * Loader used to retrieve the [PageLoader] for a given chapter.
 */
class ChapterLoader(
    private val context: Context,
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
    private val manga: Manga,
    private val source: Source,
) {
    /**
     * Assigns the chapter's page loader and loads the its pages. Returns immediately if the chapter
     * is already loaded.
     */
    // Callers retain a temporary chapter reference until this operation and its state commit finish.
    suspend fun loadChapter(chapter: ReaderChapter, refreshDownloaded: Boolean = false) {
        chapter.loadMutex.withLock {
            withIOContext {
                if (refreshDownloaded && chapter.pageLoader is HttpPageLoader &&
                    downloadManager.isChapterDownloaded(chapter.chapter, manga)
                ) {
                    chapter.pageLoader?.recycle()
                    chapter.pageLoader = null
                    chapter.state = ReaderChapter.State.Wait
                }
                if (chapterIsReady(chapter)) return@withIOContext

                chapter.pageLoader?.recycle()
                chapter.pageLoader = null
                chapter.state = ReaderChapter.State.Loading
                Timber.d("Loading pages for ${chapter.chapter.name}")
                var loader: PageLoader? = null
                try {
                    loader = getPageLoader(chapter)
                    val pages = loader.getPages().onEach { it.chapter = chapter }
                    ensureActive()
                    if (pages.isEmpty()) {
                        throw Exception(context.getString(R.string.no_pages_found))
                    }
                    // For partially read chapters resume the user's saved page.
                    if (!chapter.chapter.read) {
                        chapter.requestedPage = chapter.chapter.last_page_read
                    }
                    chapter.pageLoader = loader
                    chapter.state = ReaderChapter.State.Loaded(pages)
                } catch (e: Throwable) {
                    runCatching { loader?.recycle() }.onFailure { Timber.e(it) }
                    chapter.pageLoader = null
                    chapter.state = if (e is CancellationException) ReaderChapter.State.Wait else ReaderChapter.State.Error(e)
                    throw e
                }
            }
        }
    }

    /**
     * Checks [chapter] to be loaded based on present pages and loader in addition to state.
     */
    private fun chapterIsReady(chapter: ReaderChapter): Boolean = chapter.state is ReaderChapter.State.Loaded && chapter.pageLoader != null

    /**
     * Returns the page loader to use for this [chapter].
     */
    private fun getPageLoader(chapter: ReaderChapter): PageLoader {
        val dbChapter = chapter.chapter
        val isDownloaded = downloadManager.isChapterDownloaded(dbChapter, manga, skipCache = true)
        return when {
            isDownloaded -> DownloadPageLoader(chapter, manga, source, downloadManager, downloadProvider)
            source is HttpSource -> HttpPageLoader(chapter, source)
            source is LocalSource ->
                source.getFormat(chapter.chapter).let { format ->
                    when (format) {
                        is LocalSource.Format.Directory -> DirectoryPageLoader(format.file)
                        is LocalSource.Format.Zip -> ZipPageLoader(format.file)
                        is LocalSource.Format.Rar ->
                            try {
                                RarPageLoader(format.file)
                            } catch (e: UnsupportedRarV5Exception) {
                                error(context.getString(R.string.loader_rar5_error))
                            }
                        is LocalSource.Format.Epub -> EpubPageLoader(format.file)
                    }
                }
            else -> error(context.getString(R.string.source_not_installed))
        }
    }
}
