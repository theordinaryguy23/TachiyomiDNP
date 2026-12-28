package eu.kanade.tachiyomi.network.interceptor

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.SourceSearchFailure
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

class NetworkReliabilityTest {
    private val request = Request.Builder()
        .url("https://example.test/chapter")
        .header("User-Agent", "Fixture-UA")
        .header("Cookie", "session=fixture")
        .build()

    private fun response(
        req: Request,
        code: Int,
        headers: Map<String, String> = emptyMap(),
        body: String = "",
    ): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("Fixture response")
            .body(body.toResponseBody())
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .build()

    @Test
    fun challengeHeaderIsAuthoritativeEvenFor200Or429() {
        for (code in listOf(200, 403, 429, 503)) {
            response(request, code, mapOf("cf-mitigated" to "challenge")).use {
                assertTrue(CloudflareInterceptor.isChallengeResponse(it))
            }
        }
    }

    @Test
    fun ordinary403429451503AreNotChallenges() {
        for (code in listOf(403, 429, 451, 503)) {
            response(request, code, mapOf("Server" to "cloudflare"), "<title>Access restricted</title>").use {
                assertFalse(CloudflareInterceptor.isChallengeResponse(it))
            }
        }
        response(request, 403, mapOf("Server" to "cloudflare"), "<title>Attention Required</title><div id='cf-wrapper'>Access denied</div>").use {
            assertFalse(CloudflareInterceptor.isChallengeResponse(it))
        }
        response(request, 503, mapOf("Server" to "nginx"), "<title>Just a moment</title>").use {
            assertFalse(CloudflareInterceptor.isChallengeResponse(it))
        }
        response(request, 503, mapOf("Server" to "CloudFlare"), "<title>Just a moment</title>").use {
            assertTrue(CloudflareInterceptor.isChallengeResponse(it))
        }
    }

    @Test
    fun challengeDoesNotReplayOrChangeUserAgentOrCookie() {
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder()
            .addInterceptor(UncaughtExceptionInterceptor())
            .addInterceptor { chain ->
                CloudflareInterceptor.requireNoChallenge(chain.proceed(chain.request())) { "Verify in browser" }
            }
            .addInterceptor { chain ->
                requests.incrementAndGet()
                assertEquals("Fixture-UA", chain.request().header("User-Agent"))
                assertEquals("session=fixture", chain.request().header("Cookie"))
                response(chain.request(), 200, mapOf("cf-mitigated" to "challenge"))
            }
            .build()

        repeat(20) {
            val failure = assertThrows(CloudflareVerificationRequiredException::class.java) {
                client.newCall(request).execute()
            }
            assertEquals("Verify in browser", failure.message)
        }
        assertEquals(20, requests.get())
    }

    @Test
    fun healthySourceResponseUnaffected() {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                CloudflareInterceptor.requireNoChallenge(chain.proceed(chain.request())) { "Verify in browser" }
            }
            .addInterceptor { chain -> response(chain.request(), 200, body = "healthy result") }
            .build()
        client.newCall(request).execute().use {
            assertEquals("healthy result", it.body.string())
        }
    }

    @Test
    fun retryAfterSupportsSecondsAndHttpDateWithoutEarlyTruncation() {
        val now = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
        assertEquals(3000L, RequestRateLimiter.parseRetryAfterMillis("3", now))
        assertEquals(0L, RequestRateLimiter.parseRetryAfterMillis("0", now))
        assertEquals(120_000L, RequestRateLimiter.parseRetryAfterMillis("Thu, 1 Jan 2026 00:02:00 GMT", now))
        assertEquals(Long.MAX_VALUE, RequestRateLimiter.parseRetryAfterMillis("999999999999999999999", now))
        assertEquals(null, RequestRateLimiter.parseRetryAfterMillis("invalid", now))
    }

    @Test
    fun retriesAcquireFreshPermitAndRespectRetryAfter() {
        var clock = 0L
        val attempts = mutableListOf<Long>()
        val limiter = RequestRateLimiter(1, 2000L, { clock }, { 0L }, { clock += it })
        val client = OkHttpClient.Builder()
            .addInterceptor { limiter.intercept(it) }
            .addInterceptor { chain ->
                attempts.add(clock)
                if (attempts.size == 1) response(chain.request(), 429, mapOf("Retry-After" to "1"))
                else response(chain.request(), 200)
            }.build()
        client.newCall(request).execute().use { assertEquals(200, it.code) }
        assertEquals(listOf(0L, 2000L), attempts)
    }

    @Test
    fun long429CooldownIsSharedAndNoRequestWaitsEarly() {
        var clock = 0L
        var attempts = 0
        val limiter = RequestRateLimiter(5, 1000L, { clock }, { 0L }, { clock += it })
        val client = OkHttpClient.Builder()
            .addInterceptor { limiter.intercept(it) }
            .addInterceptor { chain ->
                attempts++
                response(chain.request(), 429, mapOf("Retry-After" to "120"))
            }.build()
        client.newCall(request).execute().use { assertEquals(429, it.code) }
        assertThrows(RateLimitWaitException::class.java) { client.newCall(request).execute() }
        assertEquals(0L, clock)
        assertEquals(1, attempts)
    }

    @Test
    fun unsafePostAndChallenge429AreNotRetried() {
        for (challenge in listOf(false, true)) {
            var clock = 0L
            var attempts = 0
            val limiter = RequestRateLimiter(5, 1000L, { clock }, { 0L }, { clock += it })
            val client = OkHttpClient.Builder()
                .addInterceptor { limiter.intercept(it) }
                .addInterceptor { chain ->
                    attempts++
                    val headers = if (challenge) mapOf("cf-mitigated" to "challenge") else mapOf("Retry-After" to "1")
                    response(chain.request(), 429, headers)
                }.build()
            val req = if (challenge) request else request.newBuilder().post("fixture".toRequestBody()).build()
            client.newCall(req).execute().use { assertEquals(429, it.code) }
            assertEquals(1, attempts)
            assertEquals(0L, clock)
        }
    }

    @Test
    fun cancellationDuringWaitDoesNotReplay() {
        var clock = 0L
        var attempts = 0
        lateinit var call: Call
        val limiter = RequestRateLimiter(5, 1000L, { clock }, { 0L }, {
            clock += it
            call.cancel()
        })
        val client = OkHttpClient.Builder()
            .addInterceptor { limiter.intercept(it) }
            .addInterceptor { chain ->
                attempts++
                response(chain.request(), 429, mapOf("Retry-After" to "1"))
            }.build()
        call = client.newCall(request)
        assertThrows(IOException::class.java) { call.execute() }
        assertEquals(1, attempts)
        assertTrue(clock <= 100L)
    }

    @Test
    fun failedSourceClassificationNeverIncludesExceptionSecrets() {
        assertEquals(SourceSearchFailure.VERIFICATION_REQUIRED, SourceSearchFailure.from(IOException("wrapper", CloudflareVerificationRequiredException("verify"))))
        assertEquals(SourceSearchFailure.RATE_LIMITED, SourceSearchFailure.from(HttpException(429)))
        assertEquals(SourceSearchFailure.AUTH_REQUIRED, SourceSearchFailure.from(HttpException(401)))
        assertEquals(SourceSearchFailure.BLOCKED, SourceSearchFailure.from(HttpException(451)))
        assertEquals(SourceSearchFailure.UNAVAILABLE, SourceSearchFailure.from(HttpException(503)))
        assertEquals(SourceSearchFailure.CONNECTION, SourceSearchFailure.from(UnknownHostException("private.example")))
        val error = SourceSearchFailure.from(IOException("https://example.test/?token=PRIVATE")).asException()
        assertEquals("UNKNOWN", error.message)
        assertEquals(SourceSearchFailure.UNKNOWN, SourceSearchFailure.fromToken("UNKNOWN"))
    }

    @Test
    fun firstPartyHttpsPolicyRejectsBeforeTransmittingCredentials() {
        var networkCalls = 0
        val client = OkHttpClient.Builder()
            .addInterceptor(RequireHttpsInterceptor())
            .addInterceptor { chain ->
                networkCalls++
                response(chain.request(), 200)
            }.build()
        val insecure = request.newBuilder().url("http://example.test/token").header("Authorization", "Bearer fixture").build()
        assertThrows(IOException::class.java) { client.newCall(insecure).execute() }
        assertEquals(0, networkCalls)
        client.newCall(request).execute().close()
        assertEquals(1, networkCalls)
    }
}
