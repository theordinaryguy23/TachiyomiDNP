package eu.kanade.tachiyomi.data.download.model

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.interceptor.CloudflareVerificationRequiredException
import eu.kanade.tachiyomi.network.interceptor.RateLimitWaitException
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class DownloadFailureTest {
    @Test
    fun `verification and ordinary access error are not conflated`() {
        assertEquals(
            DownloadFailure.VERIFICATION_REQUIRED,
            DownloadFailure.classify(CloudflareVerificationRequiredException("https://secret.example/token"), DownloadFailure.UNKNOWN),
        )
        assertEquals(DownloadFailure.ACCESS_DENIED, DownloadFailure.classify(HttpException(403), DownloadFailure.UNKNOWN))
        assertEquals(DownloadFailure.HTTP, DownloadFailure.classify(HttpException(500), DownloadFailure.UNKNOWN))
    }

    @Test
    fun `rate limit network timeout and storage error remain actionable`() {
        assertEquals(DownloadFailure.RATE_LIMITED, DownloadFailure.classify(HttpException(429), DownloadFailure.UNKNOWN))
        assertEquals(DownloadFailure.RATE_LIMITED, DownloadFailure.classify(RateLimitWaitException(), DownloadFailure.UNKNOWN))
        assertEquals(DownloadFailure.NETWORK, DownloadFailure.classify(SocketTimeoutException(), DownloadFailure.UNKNOWN))
        assertEquals(DownloadFailure.STORAGE_PERMISSION, DownloadFailure.classify(SecurityException(), DownloadFailure.UNKNOWN))
        assertEquals(DownloadFailure.SAVE_FAILED, DownloadFailure.classify(IOException("private path"), DownloadFailure.SAVE_FAILED))
    }
}
