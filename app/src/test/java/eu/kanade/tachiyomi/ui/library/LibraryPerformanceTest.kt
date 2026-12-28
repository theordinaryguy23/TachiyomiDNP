package eu.kanade.tachiyomi.ui.library

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.system.measureNanoTime

class LibraryPerformanceTest {
    private data class Entry(
        val id: Int,
        val title: String,
        val author: String?,
        val artist: String?,
        val source: String,
        val genre: String?,
        val seriesType: String?,
        val blank: Boolean = false,
    )

    private val entries = List(5_000) { id ->
        Entry(
            id,
            "Series " + id.toString().padStart(4, '0') + " " + listOf("The Moon", "Dragon", "Étoile", "花", "Journey")[id % 5],
            listOf("A. Writer", "Another Author", null, "Äsa")[id % 4],
            if (id % 3 == 0) "Artist B" else null,
            listOf("MangaDex", "WEBTOON", "Local", "Other")[id % 4],
            listOf("Action, Drama", "Romance", "Comedy, Action", null, "")[id % 5],
            listOf("manga", "manhwa", "webtoon", "comic")[id % 4],
        )
    } + listOf(
        Entry(-1, "", null, null, "", null, "manga", blank = true),
        Entry(-2, "Hidden Drama-Author 1", null, null, "", null, "manga", blank = true),
        Entry(-3, "No context", null, null, "", "Action", null),
    )

    private fun Entry.matches(query: LibrarySearchQuery): Boolean =
        query.matches(title, author, artist, blank, { source }, { genre }, seriesType?.let { type -> { type } })

    /** Reference predicate from the pre-1.9.8 LibraryItem.filter/containsGenre. */
    private fun Entry.legacyMatch(constraint: String): Boolean {
        if (blank && title.isBlank()) return constraint.isEmpty()
        if (title.contains(constraint, true) || author?.contains(constraint, true) == true ||
            artist?.contains(constraint, true) == true || source.contains(constraint, true)
        ) {
            return true
        }
        fun containsGenre(tag: String, genres: List<String>?): Boolean {
            if (tag.trim().isEmpty()) return true
            val type = seriesType ?: return false
            val excluded = tag.startsWith("-")
            val realTag = if (excluded) tag.substringAfter("-") else tag
            val hasGenre = genres?.find {
                it.trim().equals(realTag, ignoreCase = true) || type.equals(realTag, true)
            } != null
            return if (excluded) !hasGenre else hasGenre
        }
        return if (constraint.contains(",")) {
            val genres = genre?.split(", ")
            constraint.split(",").all { containsGenre(it.trim(), genres) }
        } else {
            containsGenre(constraint, genre?.split(", "))
        }
    }

    @Test
    fun fiveThousandTitleSearchPreservesLegacyResultsAndOrder() = runBlocking {
        val selector = LatestLibraryQuery<Entry>()
        selector.replaceItems(entries)
        val queries = listOf(
            "dragon", "0001", "Writer", "Artist B", "MangaDex", "éTOILE", "花",
            "Action", "action, Drama", "Action,-Comedy", "-Drama", "webtoon",
            "Romance, -Action", "comic", "Action,", "hidden drama", "no matches",
        )
        val expected = queries.map { query -> entries.filter { it.legacyMatch(query) } }
        queries.forEach { selector.evaluate(selector.request(it)) { entry, query -> entry.matches(query) } }
        var actual = emptyList<List<Entry>>()
        val optimizedNs = measureNanoTime {
            actual = queries.map { selector.evaluate(selector.request(it)) { entry, query -> entry.matches(query) } }
        }
        val baselineNs = measureNanoTime { queries.forEach { query -> entries.filter { it.legacyMatch(query) } } }
        assertEquals(expected, actual)
        val cleared = selector.request("")
        assertEquals(entries, selector.evaluate(cleared) { _, _ -> error("Blank query should not scan") })
        println("Library fixture: " + entries.size + " rows × " + queries.size + " queries, reference " +
            baselineNs / 1_000_000.0 + " ms, current " + optimizedNs / 1_000_000.0 + " ms (host JVM, not device FPS)")
    }

    @Test
    fun cancelledSearchStopsBeforeProcessingRestOfLibrary() = runBlocking {
        val selector = LatestLibraryQuery<Entry>()
        selector.replaceItems(entries)
        val oldRequest = selector.request("Action")
        val entered = CompletableDeferred<Unit>()
        val continueWorker = CountDownLatch(1)
        val visits = AtomicInteger()
        val old = async(Dispatchers.Default) {
            selector.evaluate(oldRequest) { entry, query ->
                if (visits.incrementAndGet() == 1) {
                    entered.complete(Unit)
                    check(continueWorker.await(5, TimeUnit.SECONDS))
                }
                entry.matches(query)
            }
        }

        val replacement = withTimeout(5_000) {
            entered.await()
            old.cancel()
            val latest = selector.request("Étoile")
            continueWorker.countDown()
            old.cancelAndJoin()
            latest
        }
        assertEquals(1, visits.get())
        assertFalse(selector.isCurrent(oldRequest))
        assertTrue(selector.isCurrent(replacement))
        assertEquals(entries.filter { it.legacyMatch("Étoile") }, selector.evaluate(replacement) { e, q -> e.matches(q) })
    }

    @Test
    fun newCategorySnapshotInvalidatesEvenAlreadyComputedResults() = runBlocking {
        val selector = LatestLibraryQuery<Entry>()
        selector.replaceItems(entries)
        val request = selector.request("Dragon")
        val staleResult = selector.evaluate(request) { entry, query -> entry.matches(query) }
        assertTrue(staleResult.isNotEmpty())
        val replacement = entries.filter { it.id % 2 == 0 }
        selector.replaceItems(replacement)
        assertFalse(selector.isCurrent(request))
        val latest = selector.request("Dragon")
        val current = selector.evaluate(latest) { e, q -> e.matches(q) }
        assertTrue(selector.isCurrent(latest))
        assertEquals(replacement.filter { it.legacyMatch("Dragon") }, current)
    }

    @Test
    fun sourceAndGenreAreLazyWhenTitleMatches() {
        val query = LibrarySearchQuery("Dragon")
        assertTrue(query.matches("Dragon", null, null, false, { error("source unnecessary") }, { error("genre unnecessary") }, null))
        assertFalse(query.matches("", null, null, true, { error("blank source") }, { error("blank genre") }, null))
    }

    @Test
    fun manualCategorySortMatchesIndexOfIncludingUnknownAndDuplicateIds() {
        val ids = (0L..<5_000L).shuffled(Random(198))
        val manualOrder = ids.dropLast(27) + ids.first()
        val input = ids.shuffled(Random(197))
        val rank = LibraryOrderIndex(manualOrder)
        val old: Comparator<Long> = compareBy<Long> { manualOrder.indexOf(it) }.thenBy { it }
        val current = Comparator<Long> { a, b -> rank.compare(a, b).let { if (it == 0) a.compareTo(b) else it } }
        // Warm up both comparators before the observed timings. Equality, not time, is the gate.
        input.sortedWith(old)
        input.sortedWith(current)
        lateinit var reference: List<Long>
        lateinit var optimized: List<Long>
        val baselineNs = measureNanoTime { reference = input.sortedWith(old) }
        val optimizedNs = measureNanoTime { optimized = input.sortedWith(current) }
        assertEquals(reference, optimized)
        assertEquals(0, rank.compare(-1, -2))
        assertTrue(rank.compare(-1, ids.first()) < 0)
        assertEquals(0, rank.compare(ids.first(), ids.first()))
        println("Manual category fixture: " + input.size + " titles, reference " + baselineNs / 1_000_000.0 +
            " ms, indexed " + optimizedNs / 1_000_000.0 + " ms (host JVM)")
    }

    @Test
    fun repeatedRefreshesCoalesceButDistinctRequestsAreNotDropped() = runBlocking {
        val queue = LibraryRefreshQueue<String>()
        repeat(100) {
            queue.request("load")
            queue.request("filter")
        }
        queue.request("download")
        assertEquals(setOf("load", "filter", "download"), withTimeout(1_000) { queue.next() })
        repeat(100) { queue.request("sort") }
        queue.request("load")
        assertEquals(setOf("sort", "load"), withTimeout(1_000) { queue.next() })
    }
}
