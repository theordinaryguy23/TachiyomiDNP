package eu.kanade.tachiyomi.ui.reader

import android.content.ComponentCallbacks2
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderMemoryPressureTest {
    @Test
    fun normalBackgroundingDoesNotClearWarmImages() {
        assertFalse(ReaderMemoryPressure.shouldClearImageCache(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertFalse(ReaderMemoryPressure.shouldClearImageCache(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
    }

    @Test
    fun actualMemoryPressurePreservesPreviousCacheEviction() {
        listOf(
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
        ).forEach { level ->
            assertTrue("pressure level $level", ReaderMemoryPressure.shouldClearImageCache(level))
        }
    }
}
