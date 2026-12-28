package eu.kanade.tachiyomi.data.download.model

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** Bounded polling of volatile progress, without one long-lived coroutine per page. */
internal suspend fun <T> observeDownloadProgress(
    isActiveDownload: () -> Boolean,
    sample: () -> T,
    publish: () -> Unit,
    tick: suspend () -> Unit = { delay(150) },
) {
    var previous = sample()
    while (isActiveDownload()) {
        tick()
        currentCoroutineContext().ensureActive()
        if (!isActiveDownload()) break
        val current = sample()
        if (current != previous) {
            previous = current
            publish()
        }
    }
}
