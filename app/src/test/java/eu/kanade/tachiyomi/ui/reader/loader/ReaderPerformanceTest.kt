package eu.kanade.tachiyomi.ui.reader.loader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ReaderPerformanceTest {
    private val mib = 1024L * 1024L

    @Test
    fun overlappingRequestsCoalesceWithoutLosingOtherHolders() {
        val queue = ReaderRequestQueue<Int>()
        val first = queue.offer(3, ReaderRequestQueue.Priority.PREFETCH)
        queue.offer(3, ReaderRequestQueue.Priority.PREFETCH)
        val display = queue.offer(3, ReaderRequestQueue.Priority.DISPLAY)
        queue.offer(4, ReaderRequestQueue.Priority.DISPLAY)
        assertEquals(2, queue.pendingPageCount)
        queue.remove(first)
        queue.remove(display)
        assertEquals(4, queue.take())
        assertEquals(3, queue.take())
        assertEquals(0, queue.pendingPageCount)
    }

    @Test
    fun retryAndVisibleRequestsTakePriorityOverSpeculation() {
        val queue = ReaderRequestQueue<Int>()
        queue.offer(1, ReaderRequestQueue.Priority.PREFETCH)
        queue.offer(2, ReaderRequestQueue.Priority.PREFETCH)
        queue.offer(2, ReaderRequestQueue.Priority.DISPLAY)
        queue.offer(3, ReaderRequestQueue.Priority.DISPLAY)
        queue.offer(4, ReaderRequestQueue.Priority.RETRY)
        assertEquals(listOf(4, 2, 3, 1), List(4) { queue.take() })
    }

    @Test
    fun cancelledHoldersRemoveOnlyTheirPendingRequests() {
        val queue = ReaderRequestQueue<Int>()
        val oldRequest = queue.offer(10, ReaderRequestQueue.Priority.DISPLAY)
        assertEquals(10, queue.take())
        val newRequest = queue.offer(10, ReaderRequestQueue.Priority.DISPLAY)
        queue.remove(oldRequest)
        assertEquals(1, queue.pendingPageCount)
        queue.remove(newRequest)
        assertEquals(0, queue.pendingPageCount)
    }

    @Test
    fun closeWakesConsumerAndDisallowsFutureRequests() {
        val queue = ReaderRequestQueue<Int>()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val blocked = executor.submit<Int?> { queue.take() }
            queue.close()
            assertNull(blocked.get(2, TimeUnit.SECONDS))
            queue.offer(1, ReaderRequestQueue.Priority.DISPLAY)
            assertEquals(0, queue.pendingPageCount)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun rapidPageNavigationBoundsPendingWork() {
        val queue = ReaderRequestQueue<Int>()
        var oldRequests = emptyList<ReaderRequestQueue.Request<Int>>()
        repeat(100) { page ->
            val requests = (page..page + 6).map {
                queue.offer(it, if (it == page) ReaderRequestQueue.Priority.DISPLAY else ReaderRequestQueue.Priority.PREFETCH)
            }
            oldRequests.forEach(queue::remove)
            assertEquals(7, queue.pendingPageCount)
            oldRequests = requests
        }
        assertEquals(99, queue.take())
        assertEquals((100..105).toList(), List(6) { queue.take() })
    }

    @Test
    fun lowMemoryAndSlowNetworkConstrainOnlySpeculation() {
        assertEquals(0, ReaderPreloadPolicy.window(0, 512 * mib, 100))
        assertEquals(2, ReaderPreloadPolicy.window(20, 128 * mib, 100))
        assertEquals(4, ReaderPreloadPolicy.window(20, 256 * mib, 100))
        assertEquals(2, ReaderPreloadPolicy.window(20, 512 * mib, 3_000))
        assertEquals(4, ReaderPreloadPolicy.window(20, 512 * mib, 1_500))
        assertEquals(6, ReaderPreloadPolicy.window(20, 512 * mib, null))
        assertEquals(20, ReaderPreloadPolicy.window(20, 512 * mib, 100))
        assertEquals(4, ReaderPreloadPolicy.window(4, 512 * mib, 100))
    }

    @Test
    fun twentyRapidChapterSelectionsAcceptOnlyNewestEvenOutOfOrder() {
        val gate = ChapterSelectionGate()
        val tickets = List(20) { gate.begin() }
        assertEquals(listOf(tickets.last()), tickets.reversed().filter(gate::isCurrent))
        gate.invalidate()
        assertFalse(gate.isCurrent(tickets.last()))
        assertTrue(gate.isCurrent(gate.begin()))
    }

    @Test
    fun auxiliaryBackgroundSamplingBoundsDecodedPixelsNotDisplayResolution() {
        assertEquals(1, ReaderImageBudget.previewSampleSize(1000, 1000))
        assertEquals(8, ReaderImageBudget.previewSampleSize(2_000, 12_000))
        assertEquals(2, ReaderImageBudget.previewSampleSize(1025, 1024))
        val sample = ReaderImageBudget.previewSampleSize(Int.MAX_VALUE, Int.MAX_VALUE)
        val sampledSide = (Int.MAX_VALUE.toLong() + sample - 1) / sample
        assertTrue(sampledSide * sampledSide <= 1_048_576L)
    }

    @Test
    fun oversizedWebtoonSpreadFallsBackWithoutIntegerOverflow() {
        assertTrue(ReaderImageBudget.canStackSpread(1801, 1000, 15, 512 * mib))
        assertFalse(ReaderImageBudget.canStackSpread(1801, 3000, 15, 512 * mib))
        assertFalse(ReaderImageBudget.canStackSpread(16000, 9000, 15, 512 * mib))
        assertFalse(ReaderImageBudget.canStackSpread(Int.MAX_VALUE, Int.MAX_VALUE - 1, 15, Long.MAX_VALUE))
        assertFalse(ReaderImageBudget.canStackSpread(0, 0, 15, 512 * mib))
    }
}
