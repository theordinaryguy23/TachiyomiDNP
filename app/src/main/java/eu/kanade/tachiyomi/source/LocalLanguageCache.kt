package eu.kanade.tachiyomi.source

import java.io.File
import java.util.concurrent.TimeUnit

/** Small, stat-validated cache for the local-language badge. Never retain streams or full metadata. */
internal class LocalLanguageCache(
    private val capacity: Int = 256,
    private val maxAgeNanos: Long = TimeUnit.SECONDS.toNanos(30),
    private val now: () -> Long = System::nanoTime,
) {
    private data class Stamp(val path: String, val exists: Boolean, val modified: Long, val size: Long)
    private data class Entry(
        val directories: List<Stamp>,
        val file: File?,
        val fileStamp: Stamp?,
        val language: String,
        val loadedAt: Long,
    )

    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private var invalidation = 0L

    init {
        require(capacity > 0)
        require(maxAgeNanos > 0)
    }

    private fun stamp(file: File): Stamp =
        Stamp(file.absolutePath, file.exists(), file.lastModified(), if (file.isFile) file.length() else 0L)

    fun get(url: String, directories: List<File>, decode: (File) -> String): String {
        val directoryStamps = directories.map(::stamp)
        val (cached, generation) = synchronized(entries) { entries[url] to invalidation }
        if (cached != null && cached.directories == directoryStamps &&
            cached.fileStamp == cached.file?.let(::stamp) && now() - cached.loadedAt < maxAgeNanos
        ) {
            return cached.language
        }

        val file = directories.asSequence()
            .mapNotNull { it.listFiles()?.asSequence() }
            .flatten()
            .firstOrNull { it.extension.equals("json", ignoreCase = true) }
        val before = file?.let(::stamp)
        val language = file?.let(decode) ?: "other"
        // A writer may change the metadata while it is being decoded; do not cache that snapshot.
        if (before == file?.let(::stamp) && directoryStamps == directories.map(::stamp)) {
            synchronized(entries) {
                // Do not let an explicit invalidation/concurrent newer read restore a stale snapshot.
                if (generation == invalidation && entries[url] === cached) {
                    entries[url] = Entry(directoryStamps, file, before, language, now())
                    if (entries.size > capacity) {
                        val iterator = entries.entries.iterator()
                        iterator.next()
                        iterator.remove()
                    }
                }
            }
        }
        return language
    }

    fun invalidate(url: String) {
        synchronized(entries) {
            invalidation++
            entries.remove(url)
        }
    }
}
