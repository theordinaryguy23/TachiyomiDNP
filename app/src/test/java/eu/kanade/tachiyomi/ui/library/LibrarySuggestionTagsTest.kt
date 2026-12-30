package eu.kanade.tachiyomi.ui.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class LibrarySuggestionTagsTest {
    private val tags = (1..20).map { "g".repeat(it) }.reversed()

    @Test fun exactlySevenGenresFallsBackInsteadOfLoopingForever() {
        repeat(20) { seed ->
            assertNull(LibrarySuggestionTags.chooseGroup(tags.take(7), Random(seed)))
        }
    }

    @Test fun smallCollectionsRetainSingleTagFallback() {
        for (size in 0..6) {
            assertNull(LibrarySuggestionTags.chooseGroup(tags.take(size), Random(1)))
        }
    }

    @Test fun twoEligibleGenresAreAlwaysBothChosen() {
        val eight = tags.take(8)
        val expected = eight.sortedBy { it.length }.take(2).toSet()
        repeat(20) { seed ->
            val (first, second) = requireNotNull(LibrarySuggestionTags.chooseGroup(eight, Random(seed)))
            assertEquals(expected, setOf(first, second))
        }
    }

    @Test fun largerCollectionsChooseDistinctGenresFromOriginalShortestPool() {
        val pool = tags.sortedBy { it.length }.take(tags.size / 2 - 2)
        repeat(100) { seed ->
            val (first, second) = requireNotNull(LibrarySuggestionTags.chooseGroup(tags, Random(seed)))
            assertNotEquals(first, second)
            assertTrue(first in pool && second in pool)
        }
    }
}
