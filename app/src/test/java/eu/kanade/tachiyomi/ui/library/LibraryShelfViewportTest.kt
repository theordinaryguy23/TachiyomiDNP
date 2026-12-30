package eu.kanade.tachiyomi.ui.library

import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryShelfViewportTest {
    @Test fun revealsOffscreenCompletedWithoutOverscrolling() {
        assertEquals(160, LibraryShelfViewport.offsetFor(0, 320, 480, 390, 480, false))
    }

    @Test fun preservesScrollWhenSelectedChipIsFullyVisible() {
        assertEquals(80, LibraryShelfViewport.offsetFor(80, 320, 480, 100, 190, false))
    }

    @Test fun revealsOnlyHiddenPartAtEitherEdge() {
        assertEquals(30, LibraryShelfViewport.offsetFor(80, 320, 480, 30, 100, false))
        assertEquals(110, LibraryShelfViewport.offsetFor(80, 320, 480, 350, 430, false))
    }

    @Test fun overlyWideChipAlignsToReadingDirection() {
        assertEquals(40, LibraryShelfViewport.offsetFor(0, 100, 500, 40, 240, false))
        assertEquals(140, LibraryShelfViewport.offsetFor(0, 100, 500, 40, 240, true))
    }
}
