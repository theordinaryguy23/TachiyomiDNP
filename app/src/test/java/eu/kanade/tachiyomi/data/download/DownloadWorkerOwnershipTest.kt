package eu.kanade.tachiyomi.data.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadWorkerOwnershipTest {
    @Test
    fun replacedWorkerCannotPollOrPauseSuccessor() {
        val ownership = DownloadWorkerOwnership()
        val first = Any()
        val successor = Any()
        var running = true
        ownership.claim(first, { true }) { true }
        ownership.claim(successor, { true }) { true }
        assertNull(ownership.ifCurrent(first) { error("Old worker checked network") })
        ownership.release(first) { running = false }
        assertEquals(true, running)
        assertEquals(true, ownership.ifCurrent(successor) { running })
        ownership.release(successor) { running = false }
        assertEquals(false, running)
    }

    @Test
    fun cancelledWorkerBeforeClaimCannotDisplaceCurrentOwner() {
        val ownership = DownloadWorkerOwnership()
        val current = Any()
        val cancelled = Any()
        ownership.claim(current, { true }) { true }
        assertNull(ownership.claim(cancelled, { false }) { error("Cancelled worker started") })
        assertEquals(true, ownership.ifCurrent(current) { true })
    }

    @Test
    fun cancellationCleanupOccursExactlyOnceAndLaterWorkerCanStart() {
        val ownership = DownloadWorkerOwnership()
        val token = Any()
        var pauses = 0
        ownership.claim(token, { true }) { true }
        ownership.release(token) { pauses++ }
        ownership.release(token) { pauses++ }
        assertEquals(1, pauses)
        val next = Any()
        assertEquals(true, ownership.claim(next, { true }) { true })
    }

    @Test
    fun ownershipReleasedEvenIfCleanupThrows() {
        val ownership = DownloadWorkerOwnership()
        val token = Any()
        ownership.claim(token, { true }) { true }
        runCatching { ownership.release(token) { error("cleanup") } }
        assertNull(ownership.ifCurrent(token) { true })
    }
}
