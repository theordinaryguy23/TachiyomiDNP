package eu.kanade.tachiyomi.ui.recents

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FirstByKeyTest {
    private data class Task(val chapterId: Long?, val status: String)

    @Test
    fun indexIsEquivalentToQueueFindForDistinctDuplicateAndNullKeys() {
        val queue = listOf(Task(1, "first"), Task(2, "queued"), Task(1, "duplicate"), Task(null, "local"))
        val index = firstByKey(queue) { it.chapterId }
        listOf(1L, 2L, 3L, null).forEach { id ->
            assertEquals(queue.find { it.chapterId == id }, index[id])
        }
    }

    @Test
    fun largeFixtureMatchesReferenceForAllKeysAndMissingKeys() {
        val queue = List(5000) { Task((it % 3000).toLong(), "task-$it") }
        val index = firstByKey(queue) { it.chapterId }
        for (id in 0L..5000L) assertEquals(queue.find { it.chapterId == id }, index[id])
        assertEquals(3000, index.size)
        assertNull(index[9999L])
    }
}
