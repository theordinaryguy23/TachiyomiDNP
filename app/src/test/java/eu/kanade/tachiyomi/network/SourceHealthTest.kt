package eu.kanade.tachiyomi.network

import eu.kanade.tachiyomi.network.interceptor.CloudflareVerificationRequiredException
import eu.kanade.tachiyomi.network.interceptor.RateLimitWaitException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException

class SourceHealthTest {
    @Before
    fun reset() = SourceHealthSession.ledger.clear()

    @After
    fun cleanup() = SourceHealthSession.ledger.clear()

    @Test
    fun newestAttemptWinsAndSourcesRemainIndependent() {
        val ledger = SourceHealthLedger(clock = { 123456L })
        val old = ledger.begin(11)
        val newer = ledger.begin(11)
        val different = ledger.begin(22)
        ledger.finish(11, newer, SourceSearchFailure.RATE_LIMITED)
        ledger.finish(22, different, null)
        ledger.finish(11, old, null)
        assertEquals(SourceSearchFailure.RATE_LIMITED, ledger.observations.value[11]?.failure)
        assertEquals(SourceHealthLedger.Observation(null, 123456L), ledger.observations.value[22])
        assertNull(ledger.observations.value[33])
    }

    @Test
    fun representativeErrorsAreClassifiedAndNoExtraRequestIsStarted() = runBlocking {
        val cases = listOf(
            HttpException(429) to SourceSearchFailure.RATE_LIMITED,
            RateLimitWaitException() to SourceSearchFailure.RATE_LIMITED,
            IOException("wrapped", CloudflareVerificationRequiredException("private token")) to SourceSearchFailure.VERIFICATION_REQUIRED,
            HttpException(401) to SourceSearchFailure.AUTH_REQUIRED,
            HttpException(403) to SourceSearchFailure.BLOCKED,
            HttpException(503) to SourceSearchFailure.UNAVAILABLE,
            UnknownHostException("private host") to SourceSearchFailure.CONNECTION,
            IOException("cookie=private query=secret") to SourceSearchFailure.UNKNOWN,
        )
        var calls = 0
        cases.forEachIndexed { index, (error, category) ->
            val sourceId = 100L + index
            try {
                SourceHealthSession.observe(sourceId, { true }) {
                    calls++
                    throw error
                }
                fail("Original error must propagate")
            } catch (actual: Exception) {
                assertTrue(error === actual)
            }
            assertEquals(category, SourceHealthSession.ledger.observations.value[sourceId]?.failure)
        }
        assertEquals(cases.size, calls)
    }

    @Test
    fun linkageErrorsAreIsolatedAndRedactedWithoutAutomaticRetry() = runBlocking {
        val ledger = SourceHealthSession.ledger
        val errors = listOf(
            ExceptionInInitializerError("fixture secret"),
            NoClassDefFoundError("private.class"),
            NoSuchMethodError("private method"),
        )
        var calls = 0
        errors.forEach { error ->
            try {
                SourceHealthSession.observe(500, { true }) {
                    calls++
                    throw error
                }
                fail("Expected a recoverable compatibility error")
            } catch (actual: ExtensionCompatibilityException) {
                assertEquals("EXTENSION_INCOMPATIBLE", actual.message)
                assertNull(actual.cause)
                assertEquals(SourceSearchFailure.EXTENSION_INCOMPATIBLE, SourceSearchFailure.from(actual))
            }
            assertEquals(SourceSearchFailure.EXTENSION_INCOMPATIBLE, ledger.observations.value[500]?.failure)
        }
        assertEquals(3, calls)
        assertFalse(ledger.redactedSummary(setOf(500L)).contains("private"))
        SourceHealthSession.observe(501, { true }) { "healthy" }
        assertNull(ledger.observations.value[501]?.failure)
        assertTrue(ledger.observations.value.containsKey(501L))
    }

    @Test
    fun disabledObservationsStillIsolateErrorsButDoNotRecordThem() = runBlocking {
        try {
            SourceHealthSession.observe(600, { false }) { throw NoClassDefFoundError("private") }
            fail("Expected a recoverable compatibility error")
        } catch (_: ExtensionCompatibilityException) {
            assertTrue(SourceHealthSession.ledger.observations.value.isEmpty())
        }
    }

    @Test
    fun fatalVmErrorsAreNotConvertedOrRecorded() = runBlocking {
        val fatal = OutOfMemoryError("synthetic only")
        try {
            SourceHealthSession.observe(700, { true }) { throw fatal }
            fail("Fatal errors must not be converted")
        } catch (actual: OutOfMemoryError) {
            assertTrue(actual === fatal)
        }
        assertTrue(SourceHealthSession.ledger.observations.value.isEmpty())
    }

    @Test
    fun explicitSuccessReplacesFailureEvenWhenEmpty() = runBlocking {
        val ledger = SourceHealthSession.ledger
        ledger.finish(1, ledger.begin(1), SourceSearchFailure.BLOCKED)
        val empty = SourceHealthSession.observe(1, { true }) { emptyList<String>() }
        assertTrue(empty.isEmpty())
        assertTrue(ledger.observations.value.containsKey(1))
        assertNull(ledger.observations.value[1]?.failure)
    }

    @Test
    fun cancellationAndIncognitoDoNotCreateObservations() = runBlocking {
        val ledger = SourceHealthSession.ledger
        try {
            SourceHealthSession.observe(101, { true }) { throw CancellationException("not an error") }
        } catch (_: CancellationException) {
            // Cancelled catalogue query is not a failed source.
        }
        SourceHealthSession.observe(102, { false }) { "ok" }
        var incognito = false
        SourceHealthSession.observe(103, { !incognito }) { incognito = true }
        assertTrue(ledger.observations.value.isEmpty())
    }

    @Test
    fun clearInvalidatesInflightAndAbandonCannotOverrideOtherAttempt() {
        val ledger = SourceHealthLedger()
        val old = ledger.begin(1)
        val newer = ledger.begin(1)
        ledger.abandon(1, old)
        ledger.finish(1, newer, null)
        assertTrue(ledger.observations.value.containsKey(1))
        val pending = ledger.begin(2)
        ledger.clear()
        ledger.finish(2, pending, SourceSearchFailure.UNKNOWN)
        assertTrue(ledger.observations.value.isEmpty())
    }

    @Test
    fun boundedHistoryAndPendingState() {
        val ledger = SourceHealthLedger(2)
        for (id in 1L..3L) ledger.finish(id, ledger.begin(id), null)
        assertEquals(setOf(2L, 3L), ledger.observations.value.keys)
        val old = ledger.begin(4)
        ledger.begin(5)
        ledger.begin(6)
        ledger.finish(4, old, SourceSearchFailure.BLOCKED)
        assertFalse(ledger.observations.value.containsKey(4))
    }

    @Test
    fun diagnosticsExportOnlyStatusCountsForInstalledSources() {
        val ledger = SourceHealthLedger(clock = { 172839456L })
        ledger.finish(987654L, ledger.begin(987654L), SourceSearchFailure.VERIFICATION_REQUIRED)
        ledger.finish(876543L, ledger.begin(876543L), null)
        ledger.finish(765432L, ledger.begin(765432L), SourceSearchFailure.BLOCKED)
        val summary = ledger.redactedSummary(setOf(987654L, 876543L, 654321L))
        assertTrue(summary.contains("NOT_CHECKED: 1"))
        assertTrue(summary.contains("HEALTHY: 1"))
        assertTrue(summary.contains("VERIFICATION_REQUIRED: 1"))
        assertTrue(summary.contains("BLOCKED: 0"))
        listOf("987654", "876543", "765432", "654321", "172839456", "http", "query", "cookie").forEach {
            assertFalse(summary.contains(it))
        }
    }
}
