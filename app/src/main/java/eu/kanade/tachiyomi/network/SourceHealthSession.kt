package eu.kanade.tachiyomi.network

import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.MangasPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Process-local catalogue observations only. No queries, URLs, headers, or exception text. */
internal class SourceHealthLedger(
    private val capacity: Int = 512,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    init {
        require(capacity > 0)
    }

    data class Observation(val failure: SourceSearchFailure?, val checkedAtMillis: Long)

    private val latest = LinkedHashMap<Long, Long>()
    private var sequence = 0L
    private val mutableObservations = MutableStateFlow<Map<Long, Observation>>(emptyMap())
    val observations = mutableObservations.asStateFlow()

    @Synchronized
    fun begin(sourceId: Long): Long {
        val ticket = ++sequence
        latest.remove(sourceId)
        latest[sourceId] = ticket
        while (latest.size > capacity) {
            latest.remove(latest.keys.first())
        }
        return ticket
    }

    /** A slow result from an older request must not replace the newest attempt's state. */
    @Synchronized
    fun finish(sourceId: Long, ticket: Long, failure: SourceSearchFailure?) {
        if (latest[sourceId] != ticket) return
        latest.remove(sourceId)
        val next = LinkedHashMap(mutableObservations.value)
        next.remove(sourceId)
        next[sourceId] = Observation(failure, clock())
        while (next.size > capacity) {
            next.remove(next.keys.first())
        }
        mutableObservations.value = next
    }

    @Synchronized
    fun abandon(sourceId: Long, ticket: Long) {
        if (latest[sourceId] == ticket) latest.remove(sourceId)
    }

    /** Clear also invalidates in-flight tickets, avoiding repopulation after a privacy reset. */
    @Synchronized
    fun clear() {
        latest.clear()
        mutableObservations.value = emptyMap()
    }

    /**
     * Explicitly aggregate only enum/count pairs. Source identifiers and observation times are
     * omitted as well as browsing data, even if an extension supplied a malicious error string.
     */
    fun redactedSummary(sourceIds: Set<Long>): String {
        val snapshot = mutableObservations.value
        val results = sourceIds.mapNotNull(snapshot::get)
        return buildList {
            add("Source health (session catalogue requests; redacted)")
            add("NOT_CHECKED: ${sourceIds.size - results.size}")
            add("HEALTHY: ${results.count { it.failure == null }}")
            SourceSearchFailure.entries.forEach { failure ->
                add("${failure.name}: ${results.count { it.failure == failure }}")
            }
        }.joinToString("\n")
    }
}

internal object SourceHealthSession {
    val ledger = SourceHealthLedger()

    /** The same first-page operation used by Source Health's manual Check catalogue action. */
    suspend fun checkCatalogue(source: CatalogueSource, enabled: () -> Boolean): MangasPage =
        observe(source.id, enabled) { source.getPopularManga(1) }

    /** Exactly one caller-initiated operation. Never schedules retries or verification. */
    suspend fun <T> observe(
        sourceId: Long,
        enabled: () -> Boolean,
        request: suspend () -> T,
    ): T {
        // Incognito disables observations, not isolation from a faulty extension.
        val ticket = if (enabled()) ledger.begin(sourceId) else null
        return try {
            val result = request()
            currentCoroutineContext().ensureActive()
            if (ticket != null && enabled()) ledger.finish(sourceId, ticket, null)
            result
        } catch (e: CancellationException) {
            throw e
        } catch (_: LinkageError) {
            // Includes ExceptionInInitializerError and subsequent NoClassDefFoundError.
            // Do not catch VM errors, cancellation, or retry a broken initializer.
            currentCoroutineContext().ensureActive()
            if (ticket != null && enabled()) ledger.finish(sourceId, ticket, SourceSearchFailure.EXTENSION_INCOMPATIBLE)
            throw ExtensionCompatibilityException()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (ticket != null && enabled()) ledger.finish(sourceId, ticket, SourceSearchFailure.from(e))
            throw e
        } finally {
            if (ticket != null) ledger.abandon(sourceId, ticket)
        }
    }
}
