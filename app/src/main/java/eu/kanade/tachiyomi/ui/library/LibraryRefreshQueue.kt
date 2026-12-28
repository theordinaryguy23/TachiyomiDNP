package eu.kanade.tachiyomi.ui.library

import kotlinx.coroutines.channels.Channel

/** Coalesce repeated refresh requests without losing a distinct type of pending change. */
internal class LibraryRefreshQueue<T> {
    private val changed = Channel<Unit>(Channel.CONFLATED)
    private val pending = linkedSetOf<T>()

    @Synchronized
    fun request(kind: T) {
        pending.add(kind)
        changed.trySend(Unit)
    }

    @Synchronized
    fun hasPending(kind: T): Boolean = kind in pending

    suspend fun next(): Set<T> {
        while (true) {
            changed.receive()
            val batch = synchronized(this) {
                pending.toSet().also { pending.clear() }
            }
            if (batch.isNotEmpty()) return batch
        }
    }
}

/** The original list.indexOf comparator was O(n) per comparison on large manual categories. */
internal class LibraryOrderIndex(order: List<Long>) {
    // Keep the first index for duplicate IDs, just as List.indexOf did.
    private val positions = buildMap {
        order.forEachIndexed { index, id -> if (id !in this) put(id, index) }
    }

    fun compare(first: Long?, second: Long?): Int =
        (positions[first] ?: -1).compareTo(positions[second] ?: -1)
}
