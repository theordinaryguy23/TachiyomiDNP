package eu.kanade.tachiyomi.ui.download

import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.download.model.DownloadQueue
import eu.kanade.tachiyomi.ui.base.presenter.BaseCoroutinePresenter
import uy.kohesive.injekt.injectLazy

/**
 * Presenter of [DownloadBottomSheet].
 */
class DownloadBottomPresenter : BaseCoroutinePresenter<DownloadBottomSheet>() {
    /**
     * Download manager.
     */
    val downloadManager: DownloadManager by injectLazy()
    private var shownRevision = Long.MIN_VALUE

    /**
     * Property to get the queue from the download manager.
     */
    val downloadQueue: DownloadQueue
        get() = downloadManager.queue

    // Main-thread callers rebuild only on queue membership/order changes, not byte progress.
    fun getItems() {
        val revision = downloadQueue.revision
        if (revision == shownRevision) return
        val snapshot = downloadQueue.snapshot()
        val items = snapshot.groupBy { it.source }.map { entry ->
            DownloadHeaderItem(entry.key.id, entry.key.name, entry.value.size).apply {
                addSubItems(0, entry.value.map { DownloadItem(it, this) })
            }
        }
        shownRevision = revision
        view?.onNextDownloads(items)
    }

    fun retryFailed(download: Download) = downloadManager.retryFailed(download)

    /**
     * Pauses the download queue.
     */
    fun pauseDownloads() {
        downloadManager.pauseDownloads()
    }

    /**
     * Clears the download queue.
     */
    fun stopDownloads() {
        downloadManager.clearQueue()
        downloadManager.stopDownloads()
    }

    fun reorder(downloads: List<Download>) {
        downloadManager.reorderQueue(downloads)
    }

    fun cancelDownload(download: Download) {
        downloadManager.deletePendingDownloads(download)
    }

    fun cancelDownloads(downloads: List<Download>) {
        downloadManager.deletePendingDownloads(*downloads.toTypedArray())
    }
}
