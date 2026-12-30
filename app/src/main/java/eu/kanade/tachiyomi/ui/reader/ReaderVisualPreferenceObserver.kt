package eu.kanade.tachiyomi.ui.reader

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.conflate

/**
 * One active, cancellable value subscription for a reader visual preference.
 * The enabling state owns the value stream: disabling cancels it before resetting
 * the overlay, and re-enabling applies the latest saved value immediately.
 */
internal suspend fun <T> observeReaderVisualPreference(
    enabled: Flow<Boolean>,
    values: Flow<T>,
    isEnabled: () -> Boolean,
    currentValue: () -> T,
    apply: (T) -> Unit,
    disable: () -> Unit,
    minUpdateIntervalMillis: Long = 100L,
) {
    enabled.distinctUntilChanged().collectLatest { active ->
        if (!active || !isEnabled()) {
            disable()
            return@collectLatest
        }

        var lastApplied = currentValue()
        apply(lastApplied)
        // Conflate only during a short delay after a real change: no periodic ticker while idle.
        values.distinctUntilChanged().conflate().collect { value ->
            // A preference change can precede delivery of its flow notification.
            // Do not allow a queued value to undo the disabled state in that gap.
            if (isEnabled() && value != lastApplied) {
                apply(value)
                lastApplied = value
                delay(minUpdateIntervalMillis)
            }
        }
    }
}
