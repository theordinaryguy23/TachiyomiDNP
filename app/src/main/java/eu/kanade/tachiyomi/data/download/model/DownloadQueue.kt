package eu.kanade.tachiyomi.data.download.model

import com.jakewharton.rxrelay.PublishRelay
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.download.DownloadStore
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import rx.subjects.PublishSubject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

class DownloadQueue(
    private val store: DownloadStore,
    private val queue: MutableList<Download> = CopyOnWriteArrayList<Download>(),
) : List<Download> by queue {
    private val statusSubject = PublishSubject.create<Download>()

    private val updatedRelay = PublishRelay.create<Unit>()

    private val downloadListeners = CopyOnWriteArrayList<DownloadListener>()
    private val scope = MainScope()

    private val structuralRevision = AtomicLong()
    val revision: Long
        get() = structuralRevision.get()

    fun snapshot(): List<Download> = queue.iterator().asSequence().toList()

    private val progressJobs = mutableMapOf<Download, Job>()

    private data class ProgressSample(val pages: Int, val ready: Int, val percent: Int, val failure: DownloadFailure?)

    private fun Download.progressSample() = ProgressSample(pages?.size ?: 0, downloadedImages, progress, failure)

    fun addAll(downloads: List<Download>) {
        if (downloads.isEmpty()) return
        queue.addAll(downloads)
        structuralRevision.incrementAndGet()
        downloads.forEach { download ->
            download.setStatusSubject(statusSubject)
            download.setStatusCallback(::setPagesFor)
            download.status = Download.State.QUEUE
        }
        store.addAll(downloads)
        updatedRelay.call(Unit)
    }

    fun remove(download: Download) {
        val removed = queue.remove(download)
        if (!removed) return
        structuralRevision.incrementAndGet()
        store.remove(download)
        download.setStatusSubject(null)
        download.setStatusCallback(null)
        cancelProgress(download)
        if (download.status != Download.State.DOWNLOADED) {
            download.clearFailure()
            download.status = Download.State.NOT_DOWNLOADED
        }
        callListeners(download)
        updatedRelay.call(Unit)
    }

    fun updateListeners() {
        val listeners = downloadListeners.toList()
        listeners.forEach { it.updateDownloads() }
    }

    fun remove(chapter: Chapter) {
        find { it.chapter.id == chapter.id }?.let { remove(it) }
    }

    fun remove(chapters: List<Chapter>) {
        for (chapter in chapters) {
            remove(chapter)
        }
    }

    fun remove(manga: Manga) {
        filter { it.manga.id == manga.id }.forEach { remove(it) }
    }

    fun clear() {
        queue.forEach { download ->
            download.setStatusSubject(null)
            download.setStatusCallback(null)
            cancelProgress(download)
            if (download.status != Download.State.DOWNLOADED) {
                download.clearFailure()
                download.status = Download.State.NOT_DOWNLOADED
            }
            callListeners(download)
        }
        queue.clear()
        structuralRevision.incrementAndGet()
        store.clear()
        updatedRelay.call(Unit)
    }

    private fun cancelProgress(download: Download) {
        synchronized(progressJobs) { progressJobs.remove(download)?.cancel() }
    }

    private fun setPagesFor(download: Download) {
        synchronized(progressJobs) {
            progressJobs.remove(download)?.cancel()
            if (download.status == Download.State.DOWNLOADING && download in queue) {
                val job = scope.launch(start = CoroutineStart.LAZY) {
                    observeDownloadProgress(
                        isActiveDownload = { download.status == Download.State.DOWNLOADING && download in queue },
                        sample = { download.progressSample() },
                        publish = { callListeners(download) },
                    )
                }
                progressJobs[download] = job
                job.start()
            }
        }
        callListeners(download)
    }

    private fun callListeners(download: Download) {
        scope.launch { downloadListeners.forEach { it.updateDownload(download) } }
    }

    fun addListener(listener: DownloadListener) {
        downloadListeners.add(listener)
    }

    fun removeListener(listener: DownloadListener) {
        downloadListeners.remove(listener)
    }

    interface DownloadListener {
        fun updateDownload(download: Download)

        fun updateDownloads()
    }
}
