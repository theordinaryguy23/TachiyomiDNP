package eu.kanade.tachiyomi.ui.manga.chapter

import eu.kanade.tachiyomi.ui.manga.chapter.ChapterPresentation.Label
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterPresentationTest {
    @Test fun readingMarkerDoesNotExposeLockedStateAndResetsRecycledRows() {
        assertFalse(ChapterPresentation.showReadingMarker(true, true, true))
        assertFalse(ChapterPresentation.showReadingMarker(false, false, false))
        assertTrue(ChapterPresentation.showReadingMarker(false, true, false))
        assertTrue(ChapterPresentation.showReadingMarker(true, false, false))
    }

    @Test fun lockedMangaNeverLeaksAnyUserState() {
        assertEquals(
            emptyList<Label>(),
            ChapterPresentation.labels(
                read = true, started = true, bookmarked = true, downloaded = true, current = true, locked = true,
            ),
        )
    }

    @Test fun readingStateUsesActualProgressAndDownload() {
        assertEquals(
            listOf(Label.READING, Label.BOOKMARKED, Label.DOWNLOADED),
            ChapterPresentation.labels(read = false, started = true, bookmarked = true, downloaded = true),
        )
    }

    @Test fun completedReadingTakesPrecedenceOverProgress() {
        assertEquals(
            listOf(Label.CURRENT, Label.READ),
            ChapterPresentation.labels(read = true, started = true, bookmarked = false, current = true),
        )
    }

    @Test fun unreadWithoutProgressIsNotReadingOrDownloaded() {
        assertEquals(
            listOf(Label.UNREAD),
            ChapterPresentation.labels(read = false, started = false, bookmarked = false),
        )
    }
}
