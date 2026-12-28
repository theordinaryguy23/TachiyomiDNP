package eu.kanade.tachiyomi.data.download.model

import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import rx.subjects.PublishSubject
import java.util.concurrent.atomic.AtomicReference

class Download(
    val source: HttpSource,
    val manga: Manga,
    val chapter: Chapter,
) {
    @Volatile
    var pages: List<Page>? = null

    private val failureRef = AtomicReference<DownloadFailure?>(null)
    val failure: DownloadFailure?
        get() = failureRef.get()

    fun clearFailure() = failureRef.set(null)

    fun recordFailure(reason: DownloadFailure) {
        failureRef.updateAndGet { previous ->
            if (previous == null || reason.priority > previous.priority) reason else previous
        }
    }

    fun markFailed(reason: DownloadFailure) {
        recordFailure(reason)
        status = State.ERROR
    }

    val totalProgress: Int
        get() = pageProgress

    val downloadedImages: Int
        get() = pages?.count { it.status == Page.State.READY } ?: 0

    @Volatile @Transient
    var status: State = State.default
        set(status) {
            field = status
            statusSubject?.onNext(this)
            statusCallback?.invoke(this)
        }

    @Transient private var statusSubject: PublishSubject<Download>? = null

    @Volatile @Transient private var statusCallback: ((Download) -> Unit)? = null

    val pageProgress: Int
        get() {
            val pages = pages ?: return 0
            return pages.sumOf { DownloadPresentation.clampPageProgress(it.progress, it.status == Page.State.READY).toLong() }
                .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }

    val progress: Int
        get() {
            val pages = pages ?: return 0
            return DownloadPresentation.percent(
                pages.sumOf { DownloadPresentation.clampPageProgress(it.progress, it.status == Page.State.READY).toLong() },
                pages.size,
            )
        }

    fun setStatusSubject(subject: PublishSubject<Download>?) {
        statusSubject = subject
    }

    fun setStatusCallback(f: ((Download) -> Unit)?) {
        statusCallback = f
    }

    enum class State {
        CHECKED,
        NOT_DOWNLOADED,
        QUEUE,
        DOWNLOADING,
        DOWNLOADED,
        ERROR,
        ;

        companion object {
            val default = NOT_DOWNLOADED
        }
    }
}
