package eu.kanade.tachiyomi.ui.download

import eu.kanade.tachiyomi.data.download.model.Download.State
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadQueueOverviewTest {
    @Test fun activeWaitingAndFailedAreSeparate() {
        val statuses = listOf(State.DOWNLOADING, State.QUEUE, State.ERROR, State.DOWNLOADED, State.NOT_DOWNLOADED)
        assertEquals(DownloadQueueOverview(active = 1, waiting = 2, failed = 1), DownloadQueueOverview.from(statuses, true))
    }

    @Test fun pausedTransfersAreWaitingNotFalselyActive() {
        val statuses = listOf(State.DOWNLOADING, State.QUEUE, State.ERROR)
        assertEquals(DownloadQueueOverview(active = 0, waiting = 2, failed = 1), DownloadQueueOverview.from(statuses, false))
    }

    @Test fun emptyAndCompletedOnlyDoNotInventQueueCounts() {
        assertEquals(DownloadQueueOverview(0, 0, 0), DownloadQueueOverview.from(emptyList(), true))
        assertEquals(DownloadQueueOverview(0, 0, 0), DownloadQueueOverview.from(listOf(State.DOWNLOADED), false))
    }
}
