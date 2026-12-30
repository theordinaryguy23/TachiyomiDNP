package eu.kanade.tachiyomi.ui.library

import kotlin.random.Random

internal object LibrarySuggestionTags {
    fun chooseGroup(distinctTags: List<String>, random: Random): Pair<String, String>? {
        val candidateCount = distinctTags.size / 2 - 2
        if (candidateCount < 2) return null
        val shortestTags = distinctTags.sortedBy { it.length }
        val first = random.nextInt(candidateCount)
        val other = random.nextInt(candidateCount - 1)
        val second = if (other >= first) other + 1 else other
        return shortestTags[first] to shortestTags[second]
    }
}
