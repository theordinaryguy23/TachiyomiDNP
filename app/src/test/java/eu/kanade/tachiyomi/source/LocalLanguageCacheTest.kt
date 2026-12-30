package eu.kanade.tachiyomi.source

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalLanguageCacheTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test fun unchangedLanguageUsesOneDecodeAndChangedFileIsReopened() {
        val folder = temporary.newFolder()
        val info = File(folder, "info.json").apply { writeText("en") }
        val cache = LocalLanguageCache()
        var reads = 0
        fun read() = cache.get("story", listOf(folder)) { reads++; it.readText() }
        assertEquals("en", read())
        assertEquals("en", read())
        assertEquals(1, reads)
        info.writeText("indonesian")
        assertEquals("indonesian", read())
        assertEquals(2, reads)
        info.delete()
        assertEquals("other", read())
    }

    @Test fun explicitInvalidationAndExpiryRefreshSameStamp() {
        val folder = temporary.newFolder()
        File(folder, "info.json").writeText("en")
        var tick = 0L
        var reads = 0
        val cache = LocalLanguageCache(maxAgeNanos = 10L, now = { tick })
        fun read() = cache.get("story", listOf(folder)) { reads++; it.readText() }
        read()
        read()
        assertEquals(1, reads)
        cache.invalidate("story")
        read()
        assertEquals(2, reads)
        tick += 10
        read()
        assertEquals(3, reads)
    }

    @Test fun lruCapacityAndDirectoryIdentityPreventStaleCrossRootResults() {
        val first = temporary.newFolder()
        val second = temporary.newFolder()
        val third = temporary.newFolder()
        File(first, "info.json").writeText("en")
        File(second, "info.json").writeText("id")
        File(third, "info.json").writeText("ja")
        val cache = LocalLanguageCache(capacity = 2)
        var reads = 0
        fun read(key: String, folder: File) = cache.get(key, listOf(folder)) { reads++; it.readText() }
        assertEquals("en", read("a", first))
        assertEquals("id", read("a", second))
        assertEquals("id", read("a", second))
        assertEquals(2, reads)
        read("b", first)
        read("c", third)
        assertEquals("id", read("a", second))
        assertEquals(5, reads)
    }

    @Test fun invalidationDuringFirstReadDoesNotCacheTheOldValue() {
        val folder = temporary.newFolder()
        File(folder, "info.json").writeText("en")
        val cache = LocalLanguageCache()
        assertEquals("old", cache.get("story", listOf(folder)) {
            cache.invalidate("story")
            "old"
        })
        assertEquals("new", cache.get("story", listOf(folder)) { "new" })
    }
}
