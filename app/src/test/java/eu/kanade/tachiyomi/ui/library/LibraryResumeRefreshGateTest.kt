package eu.kanade.tachiyomi.ui.library

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryResumeRefreshGateTest {
    @Test fun burstLeavesAtMostOneFollowUp() {
        val gate = LibraryResumeRefreshGate()
        val ticket = requireNotNull(gate.request())
        repeat(100) { assertNull(gate.request()) }
        assertTrue(gate.isCurrent(ticket))
        assertTrue(gate.complete(ticket))
        assertFalse(gate.complete(ticket))
        assertFalse(gate.isCurrent(ticket))
    }

    @Test fun hiddenOrDestroyedViewCannotPublishOldTicket() {
        val gate = LibraryResumeRefreshGate()
        val old = requireNotNull(gate.request())
        assertNull(gate.request())
        gate.cancel()
        val current = requireNotNull(gate.request())
        assertNotEquals(old, current)
        assertFalse(gate.isCurrent(old))
        assertFalse(gate.complete(old))
        assertTrue(gate.isCurrent(current))
        assertFalse(gate.complete(current))
    }
}
