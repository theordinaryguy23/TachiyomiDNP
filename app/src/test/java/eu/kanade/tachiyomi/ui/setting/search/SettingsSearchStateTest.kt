package eu.kanade.tachiyomi.ui.setting.search

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsSearchStateTest {
    private val state = SettingsSearchState<String> { item, query -> item.contains(query, ignoreCase = true) }
    private val index = listOf("Dark mode", "Daily backup", "Backup directory", "Download quality")

    @Test
    fun `query during indexing is rendered when index arrives`() {
        state.updateQuery("backup")
        assertEquals(SettingsSearchState.Status.LOADING, state.snapshot().status)

        state.finishLoading(index)
        assertEquals(SettingsSearchState.Status.RESULTS, state.snapshot().status)
        assertEquals(listOf("Daily backup", "Backup directory"), state.snapshot().results)
    }

    @Test
    fun `clearing and whitespace always return to prompt instead of old results`() {
        state.finishLoading(index)
        state.updateQuery("backup")
        assertEquals(SettingsSearchState.Status.RESULTS, state.snapshot().status)

        for (blank in listOf("", "   ", null)) {
            state.updateQuery(blank)
            assertEquals(SettingsSearchState.Status.PROMPT, state.snapshot().status)
            assertEquals(emptyList<String>(), state.snapshot().results)
        }
    }

    @Test
    fun `latest query wins and normalized highlight matches filtered rows`() {
        state.finishLoading(index)
        state.updateQuery("backup")
        state.updateQuery("  DOWNLOAD  ")
        val result = state.snapshot()
        assertEquals(listOf("Download quality"), result.results)
        assertEquals("DOWNLOAD", result.normalizedQuery)
    }

    @Test
    fun `empty results are not reported as loading or failure`() {
        state.finishLoading(index)
        state.updateQuery("nothing-matches")
        assertEquals(SettingsSearchState.Status.EMPTY, state.snapshot().status)
    }

    @Test
    fun `failed search index is recoverable using same query and no stale results`() {
        state.finishLoading(index)
        state.updateQuery("backup")
        state.startLoading()
        state.failLoading()
        assertEquals(SettingsSearchState.Status.ERROR, state.snapshot().status)
        assertEquals(emptyList<String>(), state.snapshot().results)

        state.startLoading()
        assertEquals(SettingsSearchState.Status.LOADING, state.snapshot().status)
        state.finishLoading(index)
        assertEquals(listOf("Daily backup", "Backup directory"), state.snapshot().results)
    }

    @Test
    fun `complete index is snapshotted without retaining mutable collection`() {
        val mutableIndex = index.toMutableList()
        state.finishLoading(mutableIndex)
        mutableIndex.clear()
        state.updateQuery("backup")
        assertEquals(2, state.snapshot().results.size)
    }
}
