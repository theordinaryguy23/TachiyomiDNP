package eu.kanade.tachiyomi.ui.reader.loader

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Coalesces pending requests for a page, while retaining independent subscriptions.
 * Removing a recycled holder's request must not discard another holder's request.
 * A single consumer still owns fetching; this does not increase source concurrency.
 */
internal class ReaderRequestQueue<T : Any> {
    enum class Priority { PREFETCH, DISPLAY, RETRY }

    internal class Request<T : Any>(val page: T, val priority: Priority)

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val pending = LinkedHashMap<T, MutableSet<Request<T>>>()
    private var closed = false

    fun offer(page: T, priority: Priority): Request<T> =
        lock.withLock {
            val request = Request(page, priority)
            if (!closed) {
                pending.getOrPut(page) { LinkedHashSet() }.add(request)
                changed.signal()
            }
            request
        }

    fun remove(request: Request<T>) {
        lock.withLock {
            val requests = pending[request.page] ?: return
            requests.remove(request)
            if (requests.isEmpty()) pending.remove(request.page)
        }
    }

    /** Blocks interruptibly; visible/retry requests outrank prefetches, then FIFO. */
    @Throws(InterruptedException::class)
    fun take(): T? =
        lock.withLock {
            while (pending.isEmpty() && !closed) changed.await()
            if (closed) return null
            val page = pending.entries.maxByOrNull { (_, requests) -> requests.maxOf { it.priority.ordinal } }!!.key
            pending.remove(page)
            page
        }

    fun close() {
        lock.withLock {
            closed = true
            pending.clear()
            changed.signalAll()
        }
    }

    internal val pendingPageCount: Int
        get() = lock.withLock { pending.size }
}

/** User preference is an upper bound; displayed pages are never throttled by this limit. */
internal object ReaderPreloadPolicy {
    private const val MIB = 1024L * 1024L

    fun window(preference: Int, maxHeapBytes: Long, recentFetchMs: Long?): Int {
        val memoryLimit = when {
            maxHeapBytes <= 128 * MIB -> 2
            maxHeapBytes <= 256 * MIB -> 4
            else -> 20
        }
        val latencyLimit = when {
            recentFetchMs == null -> 6
            recentFetchMs >= 2_500 -> 2
            recentFetchMs >= 1_000 -> 4
            else -> 20
        }
        return minOf(preference.coerceAtLeast(0), memoryLimit, latencyLimit)
    }
}
