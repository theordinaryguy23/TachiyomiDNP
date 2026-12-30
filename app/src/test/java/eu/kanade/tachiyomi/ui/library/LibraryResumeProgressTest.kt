package eu.kanade.tachiyomi.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryResumeProgressTest {
    @Test fun pageAndTotalMatchReaderStorage() {
        assertEquals(LibraryResumeProgress(8, 24), LibraryResumeProgress.from(7, 17))
        assertEquals(LibraryResumeProgress(1, 24), LibraryResumeProgress.from(0, 24))
        assertEquals(LibraryResumeProgress(24, 24), LibraryResumeProgress.from(23, 1))
    }

    @Test fun missingOrCorruptTotalIsNotDisplayed() {
        assertNull(LibraryResumeProgress.from(7, 0))
        assertNull(LibraryResumeProgress.from(-1, 20))
        assertNull(LibraryResumeProgress.from(Int.MAX_VALUE, 1))
    }
}
