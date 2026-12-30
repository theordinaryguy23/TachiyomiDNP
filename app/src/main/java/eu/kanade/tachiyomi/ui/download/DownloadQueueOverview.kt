package eu.kanade.tachiyomi.ui.download

import eu.kanade.tachiyomi.data.download.model.Download

/** A status-only projection of the existing queue; never inspects source URLs or changes queue state. */
internal data class DownloadQueueOverview(val active: Int, val waiting: Int, val failed: Int) {
    companion object {
        fun from(states: Iterable<Download.State>, running: Boolean): DownloadQueueOverview {
            var active = 0
            var waiting = 0
            var failed = 0
            for (state in states) {
                when (state) {
                    Download.State.DOWNLOADING -> if (running) active++ else waiting++
                    Download.State.QUEUE, Download.State.CHECKED, Download.State.NOT_DOWNLOADED -> waiting++
                    Download.State.ERROR -> failed++
                    Download.State.DOWNLOADED -> Unit
                }
            }
            return DownloadQueueOverview(active, waiting, failed)
        }
    }
}
