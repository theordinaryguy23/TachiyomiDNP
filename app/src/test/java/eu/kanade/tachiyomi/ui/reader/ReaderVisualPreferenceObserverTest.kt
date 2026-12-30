package eu.kanade.tachiyomi.ui.reader

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderVisualPreferenceObserverTest {
    @Test
    fun repeatedTogglesLeaveExactlyOneValueObserverAndResetWhenDisabled() = runBlocking {
        val enabled = MutableStateFlow(false)
        val values = MutableStateFlow(20)
        val events = Channel<Int>(Channel.UNLIMITED)
        val observer = launch {
            observeReaderVisualPreference(
                enabled = enabled,
                values = values,
                isEnabled = { enabled.value },
                currentValue = { values.value },
                apply = { events.trySend(it) },
                disable = { events.trySend(-1) },
                minUpdateIntervalMillis = 10,
            )
        }
        try {
            assertEquals(-1, withTimeout(2_000) { events.receive() })
            repeat(5) { cycle ->
                values.value = 20 + cycle
                enabled.value = true
                assertEquals(20 + cycle, withTimeout(2_000) { events.receive() })
                withTimeout(2_000) {
                    while (values.subscriptionCount.value != 1) yield()
                }

                values.value = 70 + cycle
                assertEquals(70 + cycle, withTimeout(2_000) { events.receive() })

                enabled.value = false
                assertEquals(-1, withTimeout(2_000) { events.receive() })
                assertEquals(0, values.subscriptionCount.value)
                values.value = 99
                assertTrue(events.tryReceive().isFailure)
            }
        } finally {
            observer.cancelAndJoin()
        }
        assertEquals(0, values.subscriptionCount.value)
    }

    @Test
    fun filterModeAndValueUseOneObserverAndLatestSavedPair() = runBlocking {
        val enabled = MutableStateFlow(true)
        val values = MutableStateFlow(7 to 0)
        val events = Channel<Pair<Int, Int>?>(Channel.UNLIMITED)
        val observer = launch {
            observeReaderVisualPreference(
                enabled = enabled,
                values = values,
                isEnabled = { enabled.value },
                currentValue = { values.value },
                apply = { events.trySend(it) },
                disable = { events.trySend(null) },
                minUpdateIntervalMillis = 10,
            )
        }
        try {
            assertEquals(7 to 0, withTimeout(2_000) { events.receive() })
            withTimeout(2_000) {
                while (values.subscriptionCount.value != 1) yield()
            }
            values.value = 7 to 1
            assertEquals(7 to 1, withTimeout(2_000) { events.receive() })
            assertEquals(1, values.subscriptionCount.value)

            enabled.value = false
            assertEquals(null, withTimeout(2_000) { events.receive() })
            assertEquals(0, values.subscriptionCount.value)
            values.value = 25 to 2
            assertTrue(events.tryReceive().isFailure)

            enabled.value = true
            assertEquals(25 to 2, withTimeout(2_000) { events.receive() })
        } finally {
            observer.cancelAndJoin()
        }
        assertEquals(0, values.subscriptionCount.value)
    }
}
