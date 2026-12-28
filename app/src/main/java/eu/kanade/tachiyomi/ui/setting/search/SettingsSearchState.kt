package eu.kanade.tachiyomi.ui.setting.search

/**
 * View-independent state for settings search. A failed or building index is never presented as
 * an empty result. The current query is evaluated when the complete index arrives.
 */
internal class SettingsSearchState<T>(
    private val matches: (T, String) -> Boolean,
) {
    private var index: List<T>? = null
    private var failed = false
    var query: String = ""
        private set

    fun updateQuery(query: String?) {
        this.query = query.orEmpty()
    }

    fun startLoading() {
        index = null
        failed = false
    }

    fun finishLoading(items: List<T>) {
        index = items.toList()
        failed = false
    }

    fun failLoading() {
        index = null
        failed = true
    }

    fun snapshot(): Snapshot<T> {
        if (failed) return Snapshot(Status.ERROR)
        val items = index ?: return Snapshot(Status.LOADING)
        val normalizedQuery = query.trim()
        if (normalizedQuery.isEmpty()) return Snapshot(Status.PROMPT)
        val results = items.filter { matches(it, normalizedQuery) }
        return Snapshot(
            if (results.isEmpty()) Status.EMPTY else Status.RESULTS,
            results,
            normalizedQuery,
        )
    }

    enum class Status { LOADING, PROMPT, RESULTS, EMPTY, ERROR }

    data class Snapshot<T>(
        val status: Status,
        val results: List<T> = emptyList(),
        val normalizedQuery: String = "",
    )
}
