package eu.kanade.tachiyomi.ui.recents

/** Index the first matching entry, equivalent to repeated List.find (including null keys). */
internal fun <T : Any, K> firstByKey(values: List<T>, key: (T) -> K): Map<K, T> =
    HashMap<K, T>(values.size).apply {
        values.forEach { putIfAbsent(key(it), it) }
    }
