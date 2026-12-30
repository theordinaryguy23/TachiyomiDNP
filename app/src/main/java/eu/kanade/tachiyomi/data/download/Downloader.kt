package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.net.toUri
import com.hippo.unifile.UniFile
import com.jakewharton.rxrelay.PublishRelay
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.download.model.DownloadQueue
import eu.kanade.tachiyomi.data.download.model.DownloadFailure
import eu.kanade.tachiyomi.network.interceptor.CloudflareVerificationRequiredException
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.chapter.ChapterUtil.Companion.preferredChapterName
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.DiskUtil.NOMEDIA_FILE
import eu.kanade.tachiyomi.util.storage.saveTo
import eu.kanade.tachiyomi.util.system.ImageUtil
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.launchNow
import eu.kanade.tachiyomi.util.system.withIOContext
import eu.kanade.tachiyomi.util.system.withUIContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flatMapMerge
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.runBlocking
import rx.Observable
import rx.Subscription
import rx.android.schedulers.AndroidSchedulers
import rx.schedulers.Schedulers
import timber.log.Timber
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Locale

/**
 * This class is the one in charge of downloading chapters.
 *
 * Its [queue] contains the list of chapters to download. In order to download them, the downloader
 * subscriptions must be running and the list of chapters must be sent to them by [downloadsRelay].
 *
 * The queue manipulation must be done in one thread (currently the main thread) to avoid unexpected
 * behavior, but it's safe to read it from multiple threads.
 *
 * @param context the application context.
 * @param provider the downloads directory provider.
 * @param cache the downloads cache, used to add the downloads to the cache after their completion.
 * @param sourceManager the source manager.
 */
class Downloader(
    private val context: Context,
    private val provider: DownloadProvider,
    private val cache: DownloadCache,
    private val sourceManager: SourceManager,
) {
    private val preferences: PreferencesHelper by injectLazy()
    private val chapterCache: ChapterCache by injectLazy()

    /**
     * Store for persisting downloads across restarts.
     */
    private val store = DownloadStore(context, sourceManager)

    /**
     * Queue where active downloads are kept.
     */
    val queue = DownloadQueue(store)

    private val handler = Handler(Looper.getMainLooper())

    /**
     * Notifier for the downloader state and progress.
     */
    private val notifier by lazy { DownloadNotifier(context) }

    /**
     * Downloader subscription.
     */
    @Volatile
    private var subscription: Subscription? = null

    /**
     * Relay to send a list of downloads to the downloader.
     */
    private val downloadsRelay = PublishRelay.create<List<Download>>()

    /**
     * Whether the downloader is running.
     */
    val isRunning: Boolean
        get() = subscription != null

    /**
     * Whether the downloader is paused
     */
    @Volatile
    var isPaused: Boolean = false

    @Volatile
    var pauseReason: PauseReason? = null
        private set

    enum class PauseReason(val message: Int) {
        OFFLINE(R.string.no_network_connection),
        WIFI_REQUIRED(R.string.no_wifi_connection),
    }

    init {
        launchNow {
            val chapters = async { store.restore() }
            queue.addAll(chapters.await())
            DownloadJob.callListeners()
        }
    }

    /**
     * Starts the downloader. It doesn't do anything if it's already running or there isn't anything
     * to download.
     *
     * @return true if the downloader is started, false otherwise.
     */
    fun start(retryFailed: Boolean = true): Boolean {
        if (subscription != null || queue.isEmpty()) return false
        val pending = queue.filter {
            it.status != Download.State.DOWNLOADED &&
                (retryFailed || it.status != Download.State.ERROR)
        }
        if (pending.isEmpty()) return false
        initializeSubscription()
        pauseReason = null
        pending.forEach {
            it.clearFailure()
            if (it.status != Download.State.QUEUE) it.status = Download.State.QUEUE
        }

        isPaused = false

        downloadsRelay.call(pending)
        return pending.isNotEmpty()
    }

    /** Retry only the selected failed chapter while other sources are running. */
    fun retryFailed(download: Download): Boolean {
        if (!isRunning || download !in queue || download.status != Download.State.ERROR) return false
        download.clearFailure()
        download.status = Download.State.QUEUE
        downloadsRelay.call(listOf(download))
        return true
    }

    /**
     * Stops the downloader.
     */
    fun stop(reason: String? = null, pausedFor: PauseReason? = null) {
        pauseReason = pausedFor
        destroySubscription()
        queue
            .filter { it.status == Download.State.DOWNLOADING }
            .forEach {
                if (pausedFor != null) it.status = Download.State.QUEUE
                else it.markFailed(DownloadFailure.INTERRUPTED)
            }

        if (reason != null) {
            notifier.onWarning(reason)
            DownloadJob.callListeners(false)
            return
        }

        DownloadJob.stop(context)
        if (isPaused && queue.isNotEmpty()) {
            handler.postDelayed({ notifier.onDownloadPaused() }, 150)
        } else {
            notifier.dismiss()
        }
        DownloadJob.callListeners(false)
        isPaused = false
    }

    /**
     * Pauses the downloader
     */
    fun pause() {
        pauseReason = null
        destroySubscription()
        queue
            .filter { it.status == Download.State.DOWNLOADING }
            .forEach { it.status = Download.State.QUEUE }
        isPaused = true
    }

    /** Pause an interrupted worker without recursively cancelling WorkManager. */
    internal fun pauseForWorkerStop() {
        if (!isRunning) return
        pause()
        if (queue.isNotEmpty()) {
            notifier.onDownloadPaused()
        } else {
            notifier.dismiss()
        }
    }

    /**
     * Removes everything from the queue.
     *
     * @param isNotification value that determines if status is set (needed for view updates)
     */
    fun clearQueue(isNotification: Boolean = false) {
        destroySubscription()

        // Needed to update the chapter view
        if (isNotification) {
            queue
                .filter { it.status == Download.State.QUEUE }
                .forEach { it.status = Download.State.NOT_DOWNLOADED }
        }
        queue.clear()
        notifier.dismiss()
    }

    /**
     * Removes everything from the queue for a certain manga
     *
     * @param isNotification value that determines if status is set (needed for view updates)
     */
    fun clearQueue(
        manga: Manga,
        isNotification: Boolean = false,
    ) {
        // Needed to update the chapter view
        if (isNotification) {
            queue
                .filter { it.status == Download.State.QUEUE && it.manga.id == manga.id }
                .forEach { it.status = Download.State.NOT_DOWNLOADED }
        }
        queue.remove(manga)
        if (queue.isEmpty()) {
            if (DownloadJob.isRunning(context)) DownloadJob.stop(context)
            stop()
        }
        notifier.dismiss()
    }

    /**
     * Prepares the subscriptions to start downloading.
     */
    private fun initializeSubscription() {
        if (isRunning) return

        subscription =
            downloadsRelay
                .concatMapIterable { it }
                // Concurrently download from 5 different sources
                .groupBy { it.source }
                .flatMap(
                    { bySource ->
                        bySource.concatMap { download ->
                            Observable
                                .fromCallable {
                                    runBlocking { downloadChapter(download) }
                                    download
                                }.subscribeOn(Schedulers.io())
                        }
                    },
                    5,
                ).onBackpressureBuffer() // Never drop a chapter completion needed to clear the queue.
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                    {
                        completeDownload(it)
                    },
                    { error ->
                        Timber.e(error)
                        notifier.onError(context.getString(DownloadFailure.classify(error, DownloadFailure.UNKNOWN).message))
                        stop()
                    },
                )
    }

    /**
     * Destroys the downloader subscriptions.
     */
    private fun destroySubscription() {
        subscription?.unsubscribe()
        subscription = null
    }

    /**
     * Creates a download object for every chapter and adds them to the downloads queue.
     *
     * @param manga the manga of the chapters to download.
     * @param chapters the list of chapters to download.
     * @param autoStart whether to start the downloader after enqueing the chapters.
     */
    fun queueChapters(
        manga: Manga,
        chapters: List<Chapter>,
        autoStart: Boolean,
    ) = launchIO {
        if (chapters.isEmpty()) {
            return@launchIO
        }

        val source = sourceManager.get(manga.source) as? HttpSource ?: return@launchIO
        val wasEmpty = queue.isEmpty()
        // Called in background thread, the operation can be slow with SAF.
        val chaptersWithoutDir =
            async {
                chapters
                    // Filter out those already downloaded.
                    .filter { provider.findChapterDir(it, manga, source) == null }
                    // Add chapters to queue from the start.
                    .sortedByDescending { it.source_order }
            }

        // Runs in main thread (synchronization needed).
        val chaptersToQueue =
            chaptersWithoutDir
                .await()
                // Filter out those already enqueued.
                .filter { chapter -> queue.none { it.chapter.id == chapter.id } }
                // Create a download for each one.
                .map { Download(source, manga, it) }

        if (chaptersToQueue.isNotEmpty()) {
            queue.addAll(chaptersToQueue)

            if (isRunning) {
                // Send the list of downloads to the downloader.
                downloadsRelay.call(chaptersToQueue)
            }

            // Start downloader if needed
            if (autoStart && wasEmpty) {
                val queuedDownloads = queue.count { it.source !is UnmeteredSource }
                val maxDownloadsFromSource =
                    queue
                        .groupBy { it.source }
                        .filterKeys { it !is UnmeteredSource }
                        .maxOfOrNull { it.value.size } ?: 0
                if (
                    queuedDownloads > DOWNLOADS_QUEUED_WARNING_THRESHOLD ||
                    maxDownloadsFromSource > CHAPTERS_PER_SOURCE_QUEUE_WARNING_THRESHOLD
                ) {
                    withUIContext {
                        notifier.massDownloadWarning()
                    }
                }
                DownloadJob.start(context)
            } else if (!isRunning && !LibraryUpdateJob.isRunning(context)) {
                notifier.onDownloadPaused()
            }
        }
    }

    /**
     * Downloads a chapter.
     *
     * @param download the chapter to be downloaded.
     */
    private suspend fun downloadChapter(download: Download) {
        currentCoroutineContext().ensureActive()
        val chapName = download.chapter.preferredChapterName(context, download.manga, preferences)
        download.clearFailure()
        // Resume from verified physical files, not stale in-memory READY markers.
        download.pages?.forEach {
            it.status = Page.State.QUEUE
            it.progress = 0
        }
        download.status = Download.State.DOWNLOADING
        var fallback = DownloadFailure.INVALID_LOCATION
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                !Environment.isExternalStorageManager()
            ) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    "package:${context.packageName}".toUri(),
                )
                download.markFailed(DownloadFailure.STORAGE_PERMISSION)
                notifier.onError(context.getString(DownloadFailure.STORAGE_PERMISSION.message), chapName, download.manga.title, intent)
                return
            }
            val mangaDir = provider.getMangaDir(download.manga, download.source)
            val availSpace = DiskUtil.getAvailableStorageSpace(mangaDir)
            if (availSpace != -1L && availSpace < MIN_DISK_SPACE) {
                download.markFailed(DownloadFailure.LOW_SPACE)
                notifier.onError(context.getString(DownloadFailure.LOW_SPACE.message), chapName)
                return
            }
            val chapterDirname = provider.getChapterDirName(download.chapter)
            val tmpDir = mangaDir.createDirectory(chapterDirname + TMP_DIR_SUFFIX)
                ?: throw IOException("Could not create chapter staging directory")
            if (!tmpDir.isDirectory || !tmpDir.exists()) throw IOException("Could not open chapter staging directory")
            // If the page list already exists, start from the file
            fallback = DownloadFailure.MISSING_PAGES
            val pageList =
                download.pages ?: run {
                    // Otherwise, pull page list from network and add them to download object
                    val pages = download.source.getPageList(download.chapter)

                    if (pages.isEmpty()) {
                        fallback = DownloadFailure.NO_PAGES
                        throw IOException("No chapter pages")
                    }
                    // Don't trust index from source
                    val reIndexedPages =
                        pages.mapIndexed { index, page ->
                            Page(
                                index,
                                page.url,
                                page.imageUrl,
                                page.uri,
                            )
                        }
                    download.pages = reIndexedPages
                    reIndexedPages
                }

            // Delete all temporary (unfinished) files
            fallback = DownloadFailure.SAVE_FAILED
            tmpDir
                .listFiles()
                ?.filter { it.name.orEmpty().endsWith(".tmp") }
                ?.forEach { it.delete() }

            // A retry must derive READY from the files on disk, not stale in-memory progress.
            pageList.forEach {
                it.status = Page.State.QUEUE
                it.progress = 0
            }
            // Get all the URLs to the source images, fetch pages if necessary
            pageList.filter { it.imageUrl.isNullOrEmpty() }.forEach { page ->
                page.status = Page.State.LOAD_PAGE
                try {
                    page.imageUrl = download.source.getImageUrl(page)
                } catch (e: Throwable) {
                    if (e is CancellationException) throw e
                    currentCoroutineContext().ensureActive()
                    download.recordFailure(DownloadFailure.classify(e, DownloadFailure.MISSING_PAGES))
                    page.status = Page.State.ERROR
                }
            }

            // Start downloading images, consider we can have downloaded images already
            // Concurrently do 2 pages at a time
            pageList
                .asFlow()
                .flatMapMerge(concurrency = 2) { page ->
                    flow {
                        withIOContext { getOrDownloadImage(page, download, tmpDir) }
                        emit(page)
                    }.flowOn(Dispatchers.IO)
                }.collect {
                    // Do when page is downloaded.
                    notifier.onProgressChange(download)
                }

            // Do after download completes
            currentCoroutineContext().ensureActive()
            if (download.downloadedImages != pageList.size) {
                fallback = DownloadFailure.MISSING_PAGES
                throw IOException("Chapter still has missing pages")
            }
            fallback = DownloadFailure.SAVE_FAILED
            ensureSuccessfulDownload(download, mangaDir, tmpDir, chapterDirname)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            currentCoroutineContext().ensureActive()
            download.markFailed(DownloadFailure.classify(error, fallback))
            val failure = download.failure ?: DownloadFailure.UNKNOWN
            Timber.w("Chapter download failed: %s (%s)", failure.name, error.javaClass.simpleName)
            notifier.onError(context.getString(failure.message), chapName, download.manga.title)
        }
    }

    /**
     * Returns the observable which gets the image from the filesystem if it exists or downloads it
     * otherwise.
     *
     * @param page the page to download.
     * @param download the download of the page.
     * @param tmpDir the temporary directory of the download.
     */
    private suspend fun getOrDownloadImage(
        page: Page,
        download: Download,
        tmpDir: UniFile,
    ) {
        val digitCount = (download.pages?.size ?: 0).toString().length.coerceAtLeast(3)
        val filename = String.format(Locale.ROOT, "%0${digitCount}d", page.number)
        var fallback = DownloadFailure.SAVE_FAILED
        try {
            currentCoroutineContext().ensureActive()
            // Recheck physical files, including resumed files. Unknown/empty or corrupt pages are
            // not counted as READY. Keep valid originals if a split was interrupted.
            val existing = tmpDir.listFiles().orEmpty().filter {
                DownloadIntegrity.pageNumber(it.name.orEmpty()) == page.number
            }
            val original = existing.firstOrNull {
                !it.name.orEmpty().contains("__") && isValidImage(it)
            }
            val split = existing.filter { it.name.orEmpty().contains("__") }
            val validSplit = split.isNotEmpty() && split.all(::isValidImage) &&
                DownloadIntegrity.isCompleteSplitSet(split.mapNotNull { it.name }, page.number)

            val file = when {
                original != null -> {
                    // If both original and splits are present, an earlier split didn't commit.
                    // The original is still intact, so discard only its incomplete duplicate parts.
                    existing.filter { it != original }.forEach { deleteStagedFile(it) }
                    original
                }
                validSplit -> {
                    existing.filter { it !in split }.forEach { deleteStagedFile(it) }
                    split.minBy { it.name.orEmpty() }
                }
                else -> {
                    existing.forEach { deleteStagedFile(it) }
                    val url = page.imageUrl ?: run {
                        fallback = DownloadFailure.MISSING_PAGES
                        throw IOException("Image URL unavailable")
                    }
                    if (chapterCache.isImageInCache(url)) {
                        val cacheFile = chapterCache.getImageFile(url)
                        if (cacheFile.isFile && cacheFile.length() > 0 &&
                            ImageUtil.findImageType { cacheFile.inputStream() } != null
                        ) {
                            moveImageFromCache(cacheFile, tmpDir, filename)
                        } else {
                            // A broken cache entry cannot satisfy an offline download.
                            fallback = DownloadFailure.MISSING_PAGES
                            downloadImage(page, download.source, tmpDir, filename)
                        }
                    } else {
                        fallback = DownloadFailure.MISSING_PAGES
                        downloadImage(page, download.source, tmpDir, filename)
                    }
                }
            }

            fallback = DownloadFailure.SAVE_FAILED
            currentCoroutineContext().ensureActive()
            val readyFile = if (!file.name.orEmpty().contains("__")) {
                splitTallImageIfNeeded(file, tmpDir) ?: file
            } else {
                file
            }
            page.uri = readyFile.uri
            page.progress = 100
            page.status = Page.State.READY
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            currentCoroutineContext().ensureActive()
            val reason = DownloadFailure.classify(e, fallback)
            Timber.w("Page download failed: %s (%s)", reason.name, e.javaClass.simpleName)
            download.recordFailure(reason)
            page.progress = 0
            page.status = Page.State.ERROR
        }
    }

    private fun isValidImage(file: UniFile): Boolean =
        file.isFile && file.length() > 0 &&
            ImageUtil.findImageType { file.openInputStream() } != null

    private fun deleteStagedFile(file: UniFile) {
        if (file.exists() && !file.delete()) throw IOException("Could not remove invalid staging file")
    }

    /** Validate bytes and checked rename; never label a partial file as a completed image. */
    private fun commitImage(tmpFile: UniFile, tmpDir: UniFile, filename: String, expectedLength: Long = -1): UniFile {
        if (!isValidImage(tmpFile) || (expectedLength >= 0 && tmpFile.length() != expectedLength)) {
            throw IOException("Invalid or incomplete page image")
        }
        val type = ImageUtil.findImageType { tmpFile.openInputStream() }
            ?: throw IOException("Unsupported image")
        val finalName = "$filename.${type.extension}"
        val before = tmpFile.openInputStream().use { DownloadIntegrity.fingerprint(it) }
        if (tmpDir.findFile(finalName) != null || !tmpFile.renameTo(finalName)) {
            throw IOException("Could not finalize page image")
        }
        val final = tmpDir.findFile(finalName) ?: throw IOException("Page missing after rename")
        if (!isValidImage(final) || final.openInputStream().use { DownloadIntegrity.fingerprint(it) } != before) {
            throw IOException("Finalized page image failed integrity validation")
        }
        return final
    }

    /**
     * One attempt per page: OkHttp/source policy owns HTTP retry, not the downloader. A blocked,
     * challenged, rate-limited or corrupt response must remain failed rather than multiplying
     * retries per image. On explicit resume, already validated pages remain available.
     */
    private suspend fun downloadImage(
        page: Page,
        source: HttpSource,
        tmpDir: UniFile,
        filename: String,
    ): UniFile {
        page.status = Page.State.DOWNLOAD_IMAGE
        page.progress = 0
        val tmpName = "$filename.tmp"
        tmpDir.findFile(tmpName)?.let(::deleteStagedFile)
        val file = tmpDir.createFile(tmpName) ?: throw IOException("Could not create page staging file")
        try {
            source.getImage(page).use { response ->
                if (response.header("cf-mitigated").equals("challenge", ignoreCase = true)) {
                    throw CloudflareVerificationRequiredException("Source requires verification before downloading")
                }
                if (!response.isSuccessful) throw HttpException(response.code)
                val body = response.body ?: throw IOException("Empty response body")
                val size = body.contentLength()
                body.source().saveTo(file.openOutputStream())
                currentCoroutineContext().ensureActive()
                return commitImage(file, tmpDir, filename, size)
            }
        } catch (e: Throwable) {
            // Do not delete a committed image: only its .tmp name is safe to remove.
            runCatching { tmpDir.findFile(tmpName)?.delete() }
            throw e
        }
    }

    /** Keep source cache until chapter image has been successfully committed. */
    private fun moveImageFromCache(
        cacheFile: File,
        tmpDir: UniFile,
        filename: String,
    ): UniFile {
        val tmpName = "$filename.tmp"
        tmpDir.findFile(tmpName)?.let(::deleteStagedFile)
        val tmpFile = tmpDir.createFile(tmpName) ?: throw IOException("Could not create page staging file")
        try {
            cacheFile.inputStream().use { input ->
                tmpFile.openOutputStream().use { output -> input.copyTo(output) }
            }
            val final = commitImage(tmpFile, tmpDir, filename, cacheFile.length())
            cacheFile.delete()
            return final
        } catch (e: Throwable) {
            runCatching { tmpDir.findFile(tmpName)?.delete() }
            throw e
        }
    }

    /**
     * Split tall images in a cache staging directory; retain the source page until every split
     * is validated and committed. If splitting is not possible, reading the full page is safe.
     */
    private fun splitTallImageIfNeeded(imageFile: UniFile, tmpDir: UniFile): UniFile? {
        if (!preferences.splitTallImages().get()) return null
        val imageName = imageFile.name ?: return null
        val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val shouldSplit = runCatching {
            imageFile.openInputStream().use { BitmapFactory.decodeStream(it, null, dimensions) }
            dimensions.outWidth > 0 && dimensions.outHeight / dimensions.outWidth > 3
        }.getOrDefault(false)
        if (!shouldSplit) return null
        val stem = imageName.substringBeforeLast(".")
        val staging = try {
            Files.createTempDirectory(context.cacheDir.toPath(), "chapter-split-").toFile()
        } catch (error: IOException) {
            Timber.w(error, "Keeping original page; no split staging available")
            return null
        }
        val committed = mutableListOf<UniFile>()
        try {
            val stagedImage = File(staging, imageName)
            imageFile.openInputStream().use { input ->
                stagedImage.outputStream().use { output -> input.copyTo(output) }
            }
            val stagedUniFile = UniFile.fromFile(stagedImage) ?: return null
            if (!ImageUtil.splitTallImage(stagedUniFile, stagedImage.absolutePath) || stagedImage.exists()) {
                return null // not tall, unsupported, or split failed; original remains.
            }
            val parts = staging.listFiles().orEmpty().filter { it.name.startsWith("${stem}__") }
                .sortedBy { it.name }
            val pageNumber = DownloadIntegrity.pageNumber(imageName)
            if (parts.isEmpty() || !DownloadIntegrity.isCompleteSplitSet(parts.map { it.name }, pageNumber)) {
                throw IOException("Incomplete page split")
            }
            parts.forEach { part ->
                val partStem = part.name.substringBeforeLast(".")
                val tmpName = "$partStem.tmp"
                tmpDir.findFile(tmpName)?.let(::deleteStagedFile)
                val tmp = tmpDir.createFile(tmpName) ?: throw IOException("Could not create split staging file")
                part.inputStream().use { input -> tmp.openOutputStream().use { input.copyTo(it) } }
                val final = commitImage(tmp, tmpDir, partStem, part.length())
                committed.add(final)
            }
            // At this point the split is committed. If deletion fails, retain the full original
            // and remove duplicate split pages rather than presenting a duplicate to the reader.
            if (!imageFile.delete()) throw IOException("Could not finalize page split")
            return committed.first()
        } catch (e: Exception) {
            Timber.w(e, "Keeping original page after split failure")
            if (imageFile.exists()) {
                committed.forEach { it.delete() }
                tmpDir.listFiles().orEmpty().filter { it.name.orEmpty().startsWith("${stem}__") }
                    .forEach { it.delete() }
                return null
            }
            throw e
        } finally {
            staging.deleteRecursively()
        }
    }

    /**
     * Checks if the download was successful.
     *
     * @param download the download to check.
     * @param mangaDir the manga directory of the download.
     * @param tmpDir the directory where the download is currently stored.
     * @param dirname the real (non temporary) directory name of the download.
     */
    private fun ensureSuccessfulDownload(
        download: Download,
        mangaDir: UniFile,
        tmpDir: UniFile,
        dirname: String,
    ) {
        val downloadPageCount = download.pages?.size ?: 0
        if (downloadPageCount == 0 || download.downloadedImages != downloadPageCount) {
            throw IOException("Chapter still has missing pages")
        }
        val files = chapterImageFiles(tmpDir, downloadPageCount)
        val fingerprints = files.associate { file ->
            file.name!! to file.openInputStream().use { DownloadIntegrity.fingerprint(it) }
        }
        if (preferences.saveChaptersAsCBZ().get()) {
            archiveChapter(mangaDir, dirname, tmpDir, files, fingerprints)
        } else {
            val existing = mangaDir.findFile(dirname)
            if (existing != null) {
                // A process may have stopped after committing but before clearing its queue.
                val actual = chapterImageFiles(existing, downloadPageCount).associate {
                    it.name!! to it.openInputStream().use { input -> DownloadIntegrity.fingerprint(input) }
                }
                if (actual != fingerprints) throw IOException("Existing chapter differs from staging files")
                tmpDir.delete()
            } else if (!tmpDir.renameTo(dirname)) {
                throw IOException("Could not finalize chapter directory")
            }
            val final = mangaDir.findFile(dirname) ?: throw IOException("Final chapter directory missing")
            try {
                val actual = chapterImageFiles(final, downloadPageCount).associate {
                    it.name!! to it.openInputStream().use { stream -> DownloadIntegrity.fingerprint(stream) }
                }
                if (actual != fingerprints) throw IOException("Final chapter pages changed during rename")
            } catch (error: Exception) {
                // Never delete the directory on validation failure. Restore the staging name
                // when safe so the next explicit retry can recover the original files.
                if (existing == null && mangaDir.findFile(dirname + TMP_DIR_SUFFIX) == null) {
                    runCatching { final.renameTo(dirname + TMP_DIR_SUFFIX) }
                }
                throw error
            }
            runCatching { DiskUtil.createNoMediaFile(final, context) }.onFailure { Timber.w(it) }
        }
        cache.addChapter(dirname, download.manga)
        download.status = Download.State.DOWNLOADED
    }

    private fun chapterImageFiles(directory: UniFile, pageCount: Int): List<UniFile> {
        val files = directory.listFiles()?.toList() ?: throw IOException("Could not list chapter directory")
        val images = files.filter { it.name != NOMEDIA_FILE }
        if (images.any { !isValidImage(it) } ||
            !DownloadIntegrity.isCompletePageSet(images.mapNotNull { it.name }, pageCount)
        ) {
            throw IOException("Incomplete or invalid chapter images")
        }
        return images.sortedBy { it.name }
    }

    /**
     * Write and verify a staging CBZ, check the final name, then verify the actual final archive
     * before deleting source pages. A failed rename or read never consumes the chapter.
     */
    private fun archiveChapter(
        mangaDir: UniFile,
        dirname: String,
        tmpDir: UniFile,
        files: List<UniFile>,
        fingerprints: Map<String, DownloadIntegrity.Fingerprint>,
    ) {
        val finalName = "$dirname.cbz"
        if (mangaDir.findFile(finalName) != null) {
            // Handles process death between successful archive commit and source cleanup.
            val existing = mangaDir.findFile(finalName)!!
            DownloadIntegrity.verifyArchive({ existing.openInputStream() }, existing.length(), fingerprints)
            tmpDir.delete()
            return
        }
        val stageName = "$finalName$TMP_DIR_SUFFIX"
        mangaDir.findFile(stageName)?.let(::deleteStagedFile)
        val zip = mangaDir.createFile(stageName) ?: throw IOException("Could not create CBZ staging file")
        val sources = files.associate { file ->
            file.name!! to DownloadIntegrity.InputSupplier { file.openInputStream() }
        }
        DownloadIntegrity.writeArchive(zip.openOutputStream(), sources, fingerprints)
        DownloadIntegrity.verifyArchive({ zip.openInputStream() }, zip.length(), fingerprints)
        val stageFingerprint = zip.openInputStream().use { DownloadIntegrity.fingerprint(it) }
        if (!zip.renameTo(finalName)) throw IOException("Could not finalize CBZ")
        val final = mangaDir.findFile(finalName) ?: throw IOException("Final CBZ missing")
        try {
            if (final.openInputStream().use { DownloadIntegrity.fingerprint(it) } != stageFingerprint) {
                throw IOException("Final CBZ bytes changed during rename")
            }
            // The verified staging archive and final archive have identical size/CRC.
            // No second ZIP scan is needed; this also avoids re-reading every page on SD.
        } catch (error: Exception) {
            // A corrupt final file would be discoverable as a download. Return it to staging
            // rather than allowing a false success, and retain all source pages regardless.
            if (mangaDir.findFile(stageName) == null) runCatching { final.renameTo(stageName) }
            throw error
        }
        tmpDir.delete()
    }

//    /**
//     * Creates a ComicInfo.xml file inside the given directory.
//     *
//     * @param dir the directory in which the ComicInfo file will be generated.
//     * @param manga the manga.
//     * @param chapter the chapter.
//     * @param chapterUrl the resolved URL for the chapter.
//     */
//    private fun createComicInfoFile(
//        dir: UniFile,
//        manga: Manga,
//        chapter: Chapter,
//        chapterUrl: String,
//    ) {
//        val comicInfo = getComicInfo(manga, chapter, chapterUrl)
//        val comicInfoString = xml.encodeToString(ComicInfo.serializer(), comicInfo)
//        // Remove the old file
//        dir.findFile(COMIC_INFO_FILE)?.delete()
//        dir.createFile(COMIC_INFO_FILE).openOutputStream().use {
//            it.write(comicInfoString.toByteArray())
//        }
//    }

    /**
     * Completes a download. This method is called in the main thread.
     */
    private fun completeDownload(download: Download) {
        // Delete successful downloads from queue
        if (download.status == Download.State.DOWNLOADED) {
            // Remove downloaded chapter from queue
            queue.remove(download)
        }
        if (areAllDownloadsFinished()) {
            stop()
        }
    }

    /**
     * Returns true if all the queued downloads are in DOWNLOADED or ERROR state.
     */
    private fun areAllDownloadsFinished(): Boolean = queue.none { it.status <= Download.State.DOWNLOADING }

    companion object {
        const val TMP_DIR_SUFFIX = "_tmp"
        const val CHAPTERS_PER_SOURCE_QUEUE_WARNING_THRESHOLD = 15
        private const val DOWNLOADS_QUEUED_WARNING_THRESHOLD = 30

        // Arbitrary minimum required space to start a download: 200 MB
        const val MIN_DISK_SPACE = 200 * 1024 * 1024
    }
}
