package eu.kanade.tachiyomi.network.interceptor

import android.content.Context
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.network.AndroidCookieJar
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException

/** A source needs browser verification. This is not a transient transport failure. */
class CloudflareVerificationRequiredException(message: String) : IOException(message)

/**
 * Recognize challenge pages without trying to solve a website's verification in the background.
 * Leave cookies and the configured User-Agent alone; the user can open the source in WebView
 * and explicitly retry after the site's own verification. Ordinary HTTP failures pass through.
 *
 * Constructor/superclass remain compatible with the previous extension runtime.
 */
@Suppress("UNUSED_PARAMETER")
class CloudflareInterceptor(
    private val context: Context,
    cookieManager: AndroidCookieJar,
    defaultUserAgentProvider: () -> String,
    rotateUserAgent: (() -> String)? = null,
) : WebViewInterceptor(context, defaultUserAgentProvider) {

    override fun shouldIntercept(response: Response): Boolean = isChallengeResponse(response)

    // Do not enter WebViewInterceptor's hidden WebView initialization path.
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        return intercept(chain, request, chain.proceed(request))
    }

    override fun intercept(
        chain: Interceptor.Chain,
        request: Request,
        response: Response,
    ): Response = requireNoChallenge(response) {
        context.getString(R.string.cloudflare_verification_required)
    }

    internal companion object {
        internal val ERROR_CODES = listOf(403, 503)
        private val SERVER_CHECK = arrayOf("cloudflare-nginx", "cloudflare")

        internal fun isCloudflareErrorCode(code: Int): Boolean = code in ERROR_CODES

        internal fun hasChallengeMarkers(document: Document): Boolean =
            document.getElementById("challenge-error-title") != null ||
                document.getElementById("challenge-error-text") != null ||
                document.getElementById("challenge-form") != null ||
                document.getElementById("challenge-running") != null ||
                document.getElementById("cf-challenge") != null ||
                document.getElementById("cf-wrapper") != null ||
                document.getElementsByClass("cf-turnstile").isNotEmpty() ||
                document.title().contains("Just a moment", ignoreCase = true) ||
                document.title().contains("Attention Required", ignoreCase = true)

        internal fun isChallengeResponse(response: Response): Boolean {
            // Cloudflare documents this for every Challenge Page type, independent of status.
            // https://developers.cloudflare.com/cloudflare-challenges/challenge-types/challenge-pages/detect-response/
            if (response.header("cf-mitigated")?.trim()?.equals("challenge", ignoreCase = true) == true) {
                return true
            }
            // Conservative compatibility fallback; don't classify generic 429/451/503 as challenges.
            val server = response.header("Server")?.trim() ?: return false
            if (!isCloudflareErrorCode(response.code) || SERVER_CHECK.none { server.equals(it, ignoreCase = true) }) {
                return false
            }
            return try {
                val document = Jsoup.parse(response.peekBody(1024 * 1024L).string())
                // Legacy pages: generic CF error wrappers and "Attention Required" alone
                // also appear on access-denied pages. Require an actual challenge marker.
                document.getElementById("challenge-form") != null ||
                    document.getElementById("challenge-running") != null ||
                    document.getElementById("cf-challenge") != null ||
                    document.getElementsByClass("cf-turnstile").isNotEmpty() ||
                    document.title().contains("Just a moment", ignoreCase = true)
            } catch (_: IOException) {
                false
            }
        }

        internal fun requireNoChallenge(response: Response, message: () -> String): Response {
            if (!isChallengeResponse(response)) return response
            response.close()
            throw CloudflareVerificationRequiredException(message())
        }
    }
}
