package eu.kanade.tachiyomi.ui.library

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryShelfTest {
    @Test fun allPreservesEveryTitleWithoutLookingUpDownloads() {
        assertTrue(LibraryShelf.ALL.matches(0, 0, false) { error("unnecessary lookup") })
    }

    @Test fun readingIncludesFirstUnfinishedChapterWithHistory() {
        assertTrue(LibraryShelf.READING.matches(0, 12, false, hasPartialHistory = true))
        assertFalse(LibraryShelf.READING.matches(0, 12, false))
    }

    @Test fun readingNeedsUnreadChaptersAndPriorProgress() {
        assertTrue(LibraryShelf.READING.matches(5, 12, false))
        assertFalse(LibraryShelf.READING.matches(12, 0, true, hasPartialHistory = true))
        assertFalse(LibraryShelf.READING.matches(0, 0, false))
    }

    @Test fun unreadAndCompletedUseExistingLibraryMetadata() {
        assertTrue(LibraryShelf.UNREAD.matches(5, 1, false))
        assertFalse(LibraryShelf.UNREAD.matches(5, 0, false))
        assertTrue(LibraryShelf.COMPLETED.matches(0, 30, true))
        assertFalse(LibraryShelf.COMPLETED.matches(30, 0, false))
    }

    @Test fun downloadedIsIndependentOfUnreadAndReadCount() {
        assertTrue(LibraryShelf.DOWNLOADED.matches(12, 0, true) { true })
        assertFalse(LibraryShelf.DOWNLOADED.matches(0, 12, false) { false })
    }

    @Test fun unrelatedShelvesDoNotInvokeDownloadLookup() {
        for (shelf in LibraryShelf.entries.filterNot { it == LibraryShelf.DOWNLOADED }) {
            shelf.matches(1, 4, false, hasPartialHistory = true) { error("unexpected lookup") }
        }
    }
}
