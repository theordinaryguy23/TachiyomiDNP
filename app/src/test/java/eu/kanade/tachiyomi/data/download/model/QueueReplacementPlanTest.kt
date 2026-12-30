package eu.kanade.tachiyomi.data.download.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class QueueReplacementPlanTest {
    private class Task(val id: Int, var state: String)

    @Test
    fun reorderingRetainsAllObjectsIncludingFailedAndPartialTasks() {
        val first = Task(1, "paused; verified pages")
        val failed = Task(2, "failed")
        val last = Task(3, "queued")
        val plan = QueueReplacementPlan.between(listOf(first, failed, last), listOf(last, failed, first))
        assertEquals(emptyList<Task>(), plan.removed)
        assertEquals(emptyList<Task>(), plan.added)
        assertEquals("paused; verified pages", first.state)
        assertEquals("failed", failed.state)
    }

    @Test
    fun onlyChangedMembershipNeedsCallbackAndCleanup() {
        val first = Task(1, "queued")
        val retained = Task(2, "failed")
        val new = Task(3, "queued")
        val plan = QueueReplacementPlan.between(listOf(first, retained), listOf(new, retained))
        assertEquals(1, plan.removed.size)
        assertSame(first, plan.removed.single())
        assertEquals(1, plan.added.size)
        assertSame(new, plan.added.single())
    }

    @Test
    fun emptyAndRepeatedReferencesDoNotDuplicateCleanup() {
        val task = Task(1, "queued")
        assertEquals(listOf(task), QueueReplacementPlan.between(listOf(task, task), emptyList()).removed)
        assertEquals(listOf(task), QueueReplacementPlan.between(emptyList(), listOf(task, task)).added)
    }
}
