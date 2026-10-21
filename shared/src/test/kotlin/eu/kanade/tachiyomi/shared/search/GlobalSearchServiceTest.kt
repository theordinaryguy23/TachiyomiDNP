package eu.kanade.tachiyomi.shared.search

import eu.kanade.tachiyomi.shared.model.Manga
import eu.kanade.tachiyomi.shared.source.MangaSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GlobalSearchServiceTest {
    @Test
    fun blankQueryDoesNotCallSources() = runTest {
        var called = false
        val service = GlobalSearchService(sources = {
            called = true
            emptyList()
        })

        assertTrue(service.search("   ").isEmpty())
        assertTrue(service.searchFlow("   ").toList().isEmpty())
        assertEquals(false, called)
    }

    @Test
    fun searchesAllSourcesAndPreservesSourceErrors() = runTest {
        val good = object : MangaSource {
            override val id = 1L
            override val name = "Good"

            override suspend fun search(query: String) =
                listOf(
                    Manga(
                        sourceId = id,
                        title = query,
                        url = "/$query",
                    ),
                )
        }

        val bad = object : MangaSource {
            override val id = 2L
            override val name = "Bad"

            override suspend fun search(query: String): List<Manga> {
                error("boom")
            }
        }

        val results = GlobalSearchService(sources = { listOf(good, bad) }).search("naruto")

        assertEquals(2, results.size)
        assertEquals("naruto", results[0].manga.single().title)
        assertEquals(1L, results[0].manga.single().sourceId)
        assertEquals("/naruto", results[0].manga.single().url)
        assertEquals("boom", results[1].error)
    }

    @Test
    fun searchFlowStreamsFasterSourceBeforeSlowSource() = runTest {
        val slow = object : MangaSource {
            override val id = 1L
            override val name = "Slow"

            override suspend fun search(query: String): List<Manga> {
                delay(200)
                return listOf(Manga(sourceId = id, title = "Slow $query", url = "/slow"))
            }
        }

        val fast = object : MangaSource {
            override val id = 2L
            override val name = "Fast"

            override suspend fun search(query: String): List<Manga> {
                delay(10)
                return listOf(Manga(sourceId = id, title = "Fast $query", url = "/fast"))
            }
        }

        val emitted = GlobalSearchService(sources = { listOf(slow, fast) }).searchFlow("bleach").toList()

        assertEquals(2, emitted.size)
        assertEquals(2L, emitted[0].sourceId)
        assertEquals(1L, emitted[1].sourceId)
    }
}
