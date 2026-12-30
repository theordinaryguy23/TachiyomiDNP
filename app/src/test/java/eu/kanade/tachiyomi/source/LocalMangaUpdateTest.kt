package eu.kanade.tachiyomi.source

import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class LocalMangaUpdateTest {
    private val original = SManga.create().apply {
        url = "Local folder"
        title = "Local folder"
    }
    private val details = SManga.create().apply {
        title = "Metadata title"
    }
    private val cached = listOf(SChapter.create().apply { name = "Cached chapter" })
    private val discovered = listOf(SChapter.create().apply { name = "Chapter 1" })

    @Test
    fun combinedRefreshReadsBothUsingOriginalFolderKey() = runBlocking {
        val calls = mutableListOf<String>()
        val update = localMangaUpdate(
            original, cached, fetchDetails = true, fetchChapters = true,
            getDetails = {
                assertEquals("Local folder", it.url)
                calls.add("details")
                details
            },
            getChapters = {
                assertSame(original, it)
                calls.add("chapters")
                discovered
            },
        )
        assertSame(details, update.manga)
        assertSame(discovered, update.chapters)
        assertEquals(listOf("details", "chapters"), calls)
    }

    @Test
    fun chapterOnlyRefreshNeverReadsMetadata() = runBlocking {
        val update = localMangaUpdate(
            original, cached, fetchDetails = false, fetchChapters = true,
            getDetails = { error("unrequested metadata") },
            getChapters = { discovered },
        )
        assertSame(original, update.manga)
        assertSame(discovered, update.chapters)
    }

    @Test
    fun detailsOnlyRefreshKeepsExistingChapters() = runBlocking {
        val update = localMangaUpdate(
            original, cached, fetchDetails = true, fetchChapters = false,
            getDetails = { details },
            getChapters = { error("unrequested chapters") },
        )
        assertSame(details, update.manga)
        assertSame(cached, update.chapters)
    }

    @Test
    fun noRequestedFieldsPreservesBothInputsWithoutIo() = runBlocking {
        val update = localMangaUpdate(
            original, cached, fetchDetails = false, fetchChapters = false,
            getDetails = { error("unrequested metadata") },
            getChapters = { error("unrequested chapters") },
        )
        assertSame(original, update.manga)
        assertSame(cached, update.chapters)
    }

    @Test
    fun emptyLocalFolderIsSuccessfulEmptyResult() = runBlocking {
        val update = localMangaUpdate(
            original, cached, fetchDetails = false, fetchChapters = true,
            getDetails = { error("unrequested metadata") },
            getChapters = { emptyList() },
        )
        assertEquals(0, update.chapters.size)
    }

    @Test
    fun realIoFailurePropagatesInsteadOfReportingEmptySuccess() {
        val failure = IOException("directory read failed")
        val thrown = assertThrows(IOException::class.java) {
            runBlocking {
                localMangaUpdate(
                    original, cached, fetchDetails = true, fetchChapters = true,
                    getDetails = { details },
                    getChapters = { throw failure },
                )
            }
        }
        assertEquals(failure.message, thrown.message)
    }

    @Test
    fun cancellationPropagatesAndStopsRemainingReads() {
        val cancellation = CancellationException("refresh cancelled")
        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking {
                localMangaUpdate(
                    original, cached, fetchDetails = true, fetchChapters = true,
                    getDetails = { throw cancellation },
                    getChapters = { error("cancelled fetch must not read chapters") },
                )
            }
        }
        assertEquals(cancellation.message, thrown.message)
    }
}
