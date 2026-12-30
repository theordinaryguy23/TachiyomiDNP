package eu.kanade.tachiyomi.ui.reader

import android.content.ComponentCallbacks2

/** UI_HIDDEN reports visibility, not memory pressure. Keep warm images across normal app switches. */
internal object ReaderMemoryPressure {
    fun shouldClearImageCache(level: Int): Boolean = when (level) {
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
        ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
        ComponentCallbacks2.TRIM_MEMORY_MODERATE,
        ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
        -> true
        else -> false
    }
}
