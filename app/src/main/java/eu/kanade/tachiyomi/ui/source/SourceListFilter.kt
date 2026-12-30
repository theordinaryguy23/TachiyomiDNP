package eu.kanade.tachiyomi.ui.source

/** Local catalogue filtering only. Never sends a query to an extension or alters its preferences. */
internal object SourceListFilter {
    fun matches(query: String, sourceName: String, language: String): Boolean =
        query.trim().split(Regex("\\s+")).filter(String::isNotEmpty).all { token ->
            sourceName.contains(token, ignoreCase = true) || language.contains(token, ignoreCase = true)
        }
}
