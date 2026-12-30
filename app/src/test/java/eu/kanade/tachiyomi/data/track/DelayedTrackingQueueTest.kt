package eu.kanade.tachiyomi.data.track

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DelayedTrackingQueueTest {
    @Test
    fun legacyRecordsParseWithoutFormatMigration() {
        assertEquals(DelayedTrackingQueue.Entry("42:5:7.5", 42L, 5, 7.5f), DelayedTrackingQueue.parse("42:5:7.5"))
        assertNull(DelayedTrackingQueue.parse("null:5:7.5"))
        assertNull(DelayedTrackingQueue.parse("42:5:NaN"))
        assertNull(DelayedTrackingQueue.parse("42:5:Infinity"))
    }

    @Test
    fun queueKeepsHighestProgressForSameBindingAndOtherBindings() {
        val existing = setOf("42:5:9.0", "42:5:7.0", "42:6:3.0", "77:5:4.0")
        assertEquals(
            setOf("42:5:9.0", "42:6:3.0", "77:5:4.0"),
            DelayedTrackingQueue.merge(existing, 42, 5, 8f),
        )
    }

    @Test
    fun completedSnapshotCannotEraseNewerReadingEventOrUnrelatedFailedEntry() {
        val captured = setOf("42:5:9.0", "88:6:1.0")
        val live = DelayedTrackingQueue.merge(captured, 42, 5, 10f) + "91:7:4.0"
        assertEquals(
            setOf("42:5:10.0", "88:6:1.0", "91:7:4.0"),
            DelayedTrackingQueue.removeExact(live, setOf("42:5:9.0")),
        )
    }

    @Test
    fun acknowledgedDuplicateSnapshotEntriesAreRemovedWithoutDroppingFailures() {
        assertEquals(
            setOf("99:7:12.0"),
            DelayedTrackingQueue.removeExact(
                setOf("42:5:9.0", "42:5:7.0", "99:7:12.0"),
                setOf("42:5:9.0", "42:5:7.0"),
            ),
        )
    }
}
