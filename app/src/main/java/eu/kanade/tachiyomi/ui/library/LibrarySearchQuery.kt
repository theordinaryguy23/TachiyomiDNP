package eu.kanade.tachiyomi.ui.library

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Build the search expression once per keystroke, rather than splitting and normalizing it
 * for every manga. Text matches still take precedence over genre inclusion/exclusion.
 */
internal class LibrarySearchQuery(val text: String) {
    private data class Tag(val text: String, val excluded: Boolean, val term: String)

    private val tags = text.split(',').map {
        val tag = it.trim()
        val excluded = tag.startsWith("-")
        Tag(tag, excluded, if (excluded) tag.substring(1) else tag)
    }

    fun matches(
        title: String,
        author: String?,
        artist: String?,
        isBlankPlaceholder: Boolean,
        sourceName: () -> String,
        genre: () -> String?,
        seriesType: (() -> String)?,
    ): Boolean {
        if (isBlankPlaceholder && title.isBlank()) return text.isEmpty()
        if (title.contains(text, ignoreCase = true) ||
            author?.contains(text, ignoreCase = true) == true ||
            artist?.contains(text, ignoreCase = true) == true ||
            sourceName().contains(text, ignoreCase = true)
        ) {
            return true
        }

        if (seriesType == null) return tags.all { it.text.isEmpty() }
        val genres = genre()?.split(", ")
        // Preserve the old null-genre convention: excluded tags match, included tags don't.
        if (genres == null) return tags.all { it.text.isEmpty() || it.excluded }
        var type: String? = null
        for (tag in tags) {
            if (tag.text.isEmpty()) continue
            val matchesGenre = genres.any { it.trim().equals(tag.term, ignoreCase = true) }
            val matches = matchesGenre || run {
                // Deriving the localized manga type can be relatively expensive. Compute it
                // only if no actual genre matches and only once for the entire expression.
                val resolvedType = type ?: seriesType().also { type = it }
                resolvedType.equals(tag.term, ignoreCase = true)
            }
            if (matches == tag.excluded) return false
        }
        return true
    }
}

/**
 * Main-thread owned dataset and request generation. Filtering works on a read-only list
 * snapshot; only the newest request for the current dataset is allowed to publish.
 */
internal class LatestLibraryQuery<T> {
    data class Request<T>(val generation: Long, val items: List<T>, val query: String)

    private var generation = 0L
    private var items: List<T> = emptyList()
    val hasItems: Boolean get() = items.isNotEmpty()

    fun replaceItems(newItems: List<T>) {
        items = newItems.toList()
        generation++
    }

    fun request(query: String): Request<T> = Request(++generation, items, query.trim())

    fun isCurrent(request: Request<T>): Boolean = request.generation == generation

    suspend fun evaluate(request: Request<T>, matches: (T, LibrarySearchQuery) -> Boolean): List<T> {
        val context = currentCoroutineContext()
        context.ensureActive()
        if (request.query.isEmpty()) return request.items
        val query = LibrarySearchQuery(request.query)
        return buildList {
            for (item in request.items) {
                context.ensureActive()
                if (matches(item, query)) add(item)
            }
        }
    }
}
