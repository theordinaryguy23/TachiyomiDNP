package eu.kanade.tachiyomi.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderNavigationPolicyTest {
    @Test fun singlePageWithNextChapterStillShowsControls() {
        assertTrue(ReaderNavigationPolicy.shouldShow(1, hasPrevious = false, hasNext = true))
        assertTrue(ReaderNavigationPolicy.shouldShow(1, hasPrevious = true, hasNext = false))
    }

    @Test fun singlePageWithNoNeighborsNeedsNoEmptySeekbar() {
        assertFalse(ReaderNavigationPolicy.shouldShow(1, hasPrevious = false, hasNext = false))
    }

    @Test fun multipageChapterStillShowsSeekbarEvenWithoutNeighbors() {
        assertTrue(ReaderNavigationPolicy.shouldShow(15, hasPrevious = false, hasNext = false))
    }

    @Test fun rightToLeftSwapsOnlyThePresentationSide() {
        assertEquals(
            ReaderNavigationPolicy.Sides(leftAvailable = false, rightAvailable = true),
            ReaderNavigationPolicy.sides(false, hasPrevious = false, hasNext = true),
        )
        assertEquals(
            ReaderNavigationPolicy.Sides(leftAvailable = true, rightAvailable = false),
            ReaderNavigationPolicy.sides(true, hasPrevious = false, hasNext = true),
        )
    }
}
