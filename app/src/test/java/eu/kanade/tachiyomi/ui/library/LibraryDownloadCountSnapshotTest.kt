package eu.kanade.tachiyomi.ui.library

import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryDownloadCountSnapshotTest {
    @Test fun duplicateCategoryRowsReuseCurrentRefreshCount() {
        val snapshot = LibraryDownloadCountSnapshot()
        var lookups = 0
        val mangaRows = listOf(1L, 2L, 1L, 1L, 2L, 3L, 1L)
        val counts = mangaRows.map { id ->
            snapshot.count(id) {
                lookups++
                id.toInt() * 3
            }
        }
        assertEquals(listOf(3, 6, 3, 3, 6, 9, 3), counts)
        assertEquals(3, lookups)
        // A later refresh observes changes instead of retaining stale badge metadata.
        assertEquals(19, LibraryDownloadCountSnapshot().count(1L) { 19 })
    }

    @Test fun unidentifiedRowsDoNotShareACacheKey() {
        val snapshot = LibraryDownloadCountSnapshot()
        assertEquals(1, snapshot.count(null) { 1 })
        assertEquals(2, snapshot.count(null) { 2 })
    }
}
