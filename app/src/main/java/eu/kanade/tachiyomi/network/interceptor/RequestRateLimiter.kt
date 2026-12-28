package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import kotlin.math.max
import kotlin.math.min

/**
 * A request/retry shares its limiter with every other request on this instance.
 * Every attempt obtains a permit. All 429s establish a shared cooldown, including when
 * the response cannot be retried. No thread sleeps while holding the queue lock.
 */
internal class RequestRateLimiter(
    private val permits: Int,
    private val periodMillis: Long,
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
    private val wallTime: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    init {
        require(permits > 0)
        require(periodMillis > 0)
    }

    private val requests = ArrayDeque<Long>()
    private var cooldownUntil: Long? = null

    private fun checkCanceled(chain: Interceptor.Chain) {
        if (chain.call().isCanceled()) throw IOException("Canceled")
    }

    @Synchronized
    private fun permitDelay(): Pair<Long, Long> {
        val time = now()
        while (requests.isNotEmpty() && time - requests.first() >= periodMillis) requests.removeFirst()
        val cooldown = cooldownUntil?.let { remaining(it, time) } ?: 0L
        val rateDelay = if (requests.size >= permits) {
            (periodMillis - (time - requests.first())).coerceAtLeast(0L)
        } else {
            0L
        }
        val delay = max(cooldown, rateDelay)
        if (delay == 0L) requests.addLast(time)
        return delay to cooldown
    }

    @Synchronized
    private fun establishCooldown(delayMillis: Long) {
        val deadline = addClamped(now(), delayMillis)
        cooldownUntil = max(deadline, cooldownUntil ?: deadline)
    }

    private fun awaitPermit(chain: Interceptor.Chain, deadline: Long) {
        while (true) {
            checkCanceled(chain)
            if (now() > deadline) throw RateLimitWaitException()
            val (delay, cooldown) = permitDelay()
            if (delay == 0L) {
                checkCanceled(chain)
                return
            }
            if (cooldown > MAX_RETRY_WAIT_MS || delay > remaining(deadline, now())) throw RateLimitWaitException()
            try {
                // Check cancellation regularly rather than holding a dispatcher thread for minutes.
                sleep(min(delay, 100L))
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Interrupted during rate limit wait", e)
            }
        }
    }

    fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val initialDeadline = addClamped(now(), MAX_INITIAL_WAIT_MS)
        var retryDeadline: Long? = null
        var retries = 0
        while (true) {
            awaitPermit(chain, retryDeadline ?: initialDeadline)
            val response = chain.proceed(request)
            if (response.code != 429) return response
            // A website verification response is not a transient rate-limit failure.
            if (response.header("cf-mitigated")?.trim()?.equals("challenge", ignoreCase = true) == true) {
                return response
            }

            val delay = parseRetryAfterMillis(response.header("Retry-After"), wallTime())
                ?: (1000L shl retries)
            establishCooldown(delay)
            // Only safe, bodyless methods may be replayed. Never replay an operation with a body.
            if ((request.method != "GET" && request.method != "HEAD") || request.body != null ||
                retries == MAX_RETRIES || chain.call().isCanceled()
            ) return response

            val deadline = retryDeadline ?: addClamped(now(), MAX_RETRY_WAIT_MS).also { retryDeadline = it }
            // Leave long waits to an explicit retry / worker rescheduling, without waiting early.
            if (delay > remaining(deadline, now())) return response
            response.close()
            retries++
        }
    }

    internal companion object {
        private const val MAX_RETRIES = 3
        private const val MAX_RETRY_WAIT_MS = 10_000L
        private const val MAX_INITIAL_WAIT_MS = 120_000L

        /** Accept Retry-After delta-seconds and HTTP-date; never truncate an excessive wait. */
        internal fun parseRetryAfterMillis(header: String?, nowMillis: Long): Long? {
            val value = header?.trim().orEmpty()
            if (value.isEmpty()) return null
            if (value.all { it in '0'..'9' }) {
                val seconds = value.toLongOrNull() ?: return Long.MAX_VALUE
                return if (seconds > Long.MAX_VALUE / 1000L) Long.MAX_VALUE else seconds * 1000L
            }
            return try {
                remaining(ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli(), nowMillis)
            } catch (_: Exception) {
                null
            }
        }

        private fun addClamped(first: Long, delta: Long): Long =
            if (delta > 0 && first > Long.MAX_VALUE - delta) Long.MAX_VALUE else first + delta

        private fun remaining(deadline: Long, time: Long): Long =
            if (deadline <= time) 0L else if (time < 0 && deadline > Long.MAX_VALUE + time) Long.MAX_VALUE else deadline - time
    }
}

/** User-facing classification, not a retryable transport timeout. */
internal class RateLimitWaitException : IOException("HTTP error 429: Please wait before retrying")
