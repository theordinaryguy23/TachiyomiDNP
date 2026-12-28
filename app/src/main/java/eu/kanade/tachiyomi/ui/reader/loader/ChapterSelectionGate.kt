package eu.kanade.tachiyomi.ui.reader.loader

import java.util.concurrent.atomic.AtomicLong

/** Latest chapter selection wins if a slow load completes out of order. */
internal class ChapterSelectionGate {
    private val sequence = AtomicLong()
    fun begin(): Long = sequence.incrementAndGet()
    fun isCurrent(ticket: Long): Boolean = sequence.get() == ticket
    fun invalidate() {
        sequence.incrementAndGet()
    }
}
