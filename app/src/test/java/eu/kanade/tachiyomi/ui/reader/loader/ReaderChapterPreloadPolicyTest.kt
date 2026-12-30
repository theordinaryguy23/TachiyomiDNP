package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ReaderChapterPreloadPolicyTest {
    @Test
    fun failedSpeculationDoesNotRetryOnRepeatedScrollButUserCanRetry() {
        val failed = ReaderChapter.State.Error(IOException("fixture"))
        repeat(50) {
            assertFalse(ReaderChapterPreloadPolicy.shouldStart(failed, false, false, explicitRetry = false))
        }
        assertTrue(ReaderChapterPreloadPolicy.shouldStart(failed, false, false, explicitRetry = true))
    }

    @Test
    fun loadingRequestsAreNotDuplicatedAndUnloadedChapterCanBeStarted() {
        assertFalse(ReaderChapterPreloadPolicy.shouldStart(ReaderChapter.State.Loading, false, false, false))
        assertFalse(ReaderChapterPreloadPolicy.shouldStart(ReaderChapter.State.Loading, false, false, true))
        assertTrue(ReaderChapterPreloadPolicy.shouldStart(ReaderChapter.State.Wait, false, false, false))
    }

    @Test
    fun loadedLocalChaptersSkipWorkButOnlineChaptersRetainDownloadRefresh() {
        val loaded = ReaderChapter.State.Loaded(emptyList())
        repeat(50) {
            assertFalse(ReaderChapterPreloadPolicy.shouldStart(loaded, true, false, false))
        }
        assertTrue(ReaderChapterPreloadPolicy.shouldStart(loaded, true, true, false))
        assertTrue(ReaderChapterPreloadPolicy.shouldStart(loaded, false, false, false))
    }

    @Test
    fun continuousWebtoonLeadingTransitionOnlyEmitsOneRequest() {
        val latch = TransitionPreloadLatch<Any>()
        val previous = Any()
        val calls = (1..120).mapNotNull { latch.update(previous) }
        assertEquals(1, calls.size)
        assertSame(previous, calls.single())

        assertNull(latch.update(null))
        assertSame(previous, latch.update(previous))
        val another = Any()
        assertSame(another, latch.update(another))
        assertNull(latch.update(another))
    }
}
