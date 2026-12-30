package eu.kanade.tachiyomi.data.download.model

/** Only entries whose membership changed need rebinding or progress cancellation. */
internal data class QueueReplacementPlan<T>(
    val removed: List<T>,
    val added: List<T>,
) {
    companion object {
        fun <T> between(previous: List<T>, replacement: List<T>): QueueReplacementPlan<T> {
            val previousSet = previous.toHashSet()
            val replacementSet = replacement.toHashSet()
            return QueueReplacementPlan(
                removed = previous.filterNot { it in replacementSet }.distinct(),
                added = replacement.filterNot { it in previousSet }.distinct(),
            )
        }
    }
}
