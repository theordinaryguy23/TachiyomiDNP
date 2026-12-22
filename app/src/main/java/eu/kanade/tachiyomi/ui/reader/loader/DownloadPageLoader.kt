package eu.kanade.tachiyomi.ui.reader.loader

import android.app.Application
import android.net.Uri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.io.IOException

/**
 * Loader used to load a chapter from the downloaded chapters.
 */
class DownloadPageLoader(
    private val chapter: ReaderChapter,
    private val manga: Manga,
    private val source: Source,
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
) : PageLoader() {
    // Needed to open input streams
    private val context: Application by injectLazy()

    private var zipPageLoader: ZipPageLoader? = null
    private var tempArchiveFile: File? = null

    override fun recycle() {
        super.recycle()
        zipPageLoader?.recycle()
        tempArchiveFile?.delete()
        tempArchiveFile = null
    }

    /**
     * Returns the pages found on this downloaded chapter.
     */
    override suspend fun getPages(): List<ReaderPage> {
        val dbChapter = chapter.chapter
        val chapterPath = downloadProvider.findChapterDir(dbChapter, manga, source)
        return if (chapterPath?.isFile == true) {
            getPagesFromArchive(chapterPath)
        } else {
            getPagesFromDirectory()
        }
    }

    private suspend fun getPagesFromArchive(chapterPath: UniFile): List<ReaderPage> {
        val archiveFile = chapterPath.filePath?.let { File(it) }?.takeIf { it.canRead() }
            ?: run {
                val temp = File.createTempFile("cbz_${chapter.chapter.id ?: 0}_", ".cbz", context.cacheDir)
                try {
                    chapterPath.openInputStream()?.use { input ->
                        temp.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    } ?: throw IOException("Could not open archive stream for ${chapterPath.uri}")
                } catch (e: Throwable) {
                    temp.delete()
                    throw e
                }
                tempArchiveFile = temp
                temp
            }
        val loader = ZipPageLoader(archiveFile).also { zipPageLoader = it }
        return loader.getPages()
    }

    private fun getPagesFromDirectory(): List<ReaderPage> {
        val pages = downloadManager.buildPageList(source, manga, chapter.chapter)
        return pages.map { page ->
            ReaderPage(page.index, page.url, page.imageUrl, stream = {
                context.contentResolver.openInputStream(page.uri ?: Uri.EMPTY)
                    ?: throw IOException("Could not open downloaded page stream for ${page.uri}")
            }).apply {
                status = Page.State.READY
            }
        }
    }

    override suspend fun loadPage(page: ReaderPage) {
        zipPageLoader?.loadPage(page)
    }
}
