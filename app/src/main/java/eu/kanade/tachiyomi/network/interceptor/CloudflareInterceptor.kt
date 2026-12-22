package eu.kanade.tachiyomi.network.interceptor

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebView
import android.widget.Toast
import androidx.core.content.ContextCompat
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.network.AndroidCookieJar
import eu.kanade.tachiyomi.util.system.WebViewClientCompat
import eu.kanade.tachiyomi.util.system.isOutdated
import eu.kanade.tachiyomi.util.system.launchUI
import eu.kanade.tachiyomi.util.system.toast
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import timber.log.Timber

class CloudflareInterceptor(
    private val context: Context,
    private val cookieManager: AndroidCookieJar,
    private val defaultUserAgentProvider: () -> String,
    private val rotateUserAgent: (() -> String)? = null,
) : WebViewInterceptor(context, defaultUserAgentProvider) {
    private val executor = ContextCompat.getMainExecutor(context)

    override fun shouldIntercept(response: Response): Boolean {
        // Check if Cloudflare anti-bot is on AND it's actually a JS challenge, not a geo-block
        if (!isCloudflareErrorCode(response.code) || (response.header("Server") !in SERVER_CHECK)) return false
        // Peek at the body: only trigger WebView solving on an actual Cloudflare challenge
        // page (presence of the challenge-error elements). Geo-blocks (HTTP 451/522 etc.)
        // or generic 403s should NOT trigger the WebView bypass — doing so causes an
        // infinite-loop where the WebView keeps retrying forever.
        return try {
            val document = org.jsoup.Jsoup.parse(
                response.peekBody(1024 * 1024L).string(),
                response.request.url.toString(),
            )
            hasChallengeMarkers(document)
        } catch (e: Exception) {
            Timber.w(e, "Failed to parse response body for Cloudflare check")
            false
        }
    }

    override fun intercept(
        chain: Interceptor.Chain,
        request: Request,
        response: Response,
    ): Response {
        var currentRequest = request
        var currentResponse = response
        var currentUserAgent = request.header("User-Agent") ?: defaultUserAgentProvider()
        var attempts = 0
        val maxAttempts = 2

        while (attempts < maxAttempts) {
            try {
                currentResponse.close()
                // Read old cf_clearance BEFORE removing it so bypass detection can compare accurately.
                val oldCookie =
                    cookieManager
                        .get(currentRequest.url)
                        .firstOrNull { it.name == "cf_clearance" }
                cookieManager.remove(currentRequest.url, COOKIE_NAMES, 0)
                resolveWithWebView(currentRequest, oldCookie)

                val newRequest = currentRequest.newBuilder()
                    .removeHeader("User-Agent")
                    .addHeader("User-Agent", currentUserAgent)
                    .build()

                val newResponse = chain.proceed(newRequest)
                if (!shouldIntercept(newResponse)) {
                    return newResponse
                }
                currentRequest = newRequest
                currentResponse = newResponse
                attempts++
            } catch (e: CloudflareBypassException) {
                attempts++
                if (attempts < maxAttempts && rotateUserAgent != null) {
                    val newUa = rotateUserAgent.invoke()
                    Timber.d("Cloudflare bypass failed on attempt $attempts. Rotating User-Agent to: $newUa")
                    currentUserAgent = newUa
                    currentRequest = currentRequest.newBuilder()
                        .removeHeader("User-Agent")
                        .addHeader("User-Agent", currentUserAgent)
                        .build()
                } else {
                    launchUI {
                        context.toast(R.string.failed_to_bypass_cloudflare, Toast.LENGTH_LONG)
                    }
                    throw IOException(context.getString(R.string.failed_to_bypass_cloudflare))
                }
            } catch (e: Exception) {
                throw IOException(e)
            }
        }
        currentResponse.close()
        launchUI {
            context.toast(R.string.failed_to_bypass_cloudflare, Toast.LENGTH_LONG)
        }
        throw IOException(context.getString(R.string.failed_to_bypass_cloudflare))
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun resolveWithWebView(
        originalRequest: Request,
        oldCookie: Cookie?,
    ) {
        // We need to lock this thread until the WebView finds the challenge solution url, because
        // OkHttp doesn't support asynchronous interceptors.
        val latch = CountDownLatch(1)

        var webView: WebView? = null

        val challengeFound = AtomicBoolean(false)
        val cloudflareBypassed = AtomicBoolean(false)
        val isWebViewOutdated = AtomicBoolean(false)

        val origRequestUrl = originalRequest.url.toString()
        val headers = parseHeaders(originalRequest.headers)

        executor.execute {
            webView = createWebView(originalRequest)

            webView?.webViewClient =
                object : WebViewClientCompat() {
                    override fun onPageFinished(
                        view: WebView,
                        url: String,
                    ) {
                        fun isCloudFlareBypassed(): Boolean {
                            try {
                                android.webkit.CookieManager.getInstance().flush()
                            } catch (_: Exception) {}
                            val webviewCookies = try {
                                android.webkit.CookieManager.getInstance().getCookie(origRequestUrl) ?: ""
                            } catch (_: Exception) { "" }
                            val hasWebviewClearance = webviewCookies.contains("cf_clearance")
                            val jarCookie = cookieManager
                                .get(origRequestUrl.toHttpUrl())
                                .firstOrNull { it.name == "cf_clearance" }
                            return hasWebviewClearance || (jarCookie != null && jarCookie != oldCookie)
                        }

                        if (isCloudFlareBypassed()) {
                            cloudflareBypassed.set(true)
                            latch.countDown()
                            return
                        }

                        if (url == origRequestUrl && !challengeFound.get()) {
                            // Some JS/Turnstile challenges return HTTP 200 without triggering onReceivedErrorCompat.
                            // Check page title/DOM before aborting so active challenges have time to resolve.
                            view.evaluateJavascript(
                                "(function(){return !!(document.title.match(/just a moment|attention required/i)||document.getElementById('challenge-form')||document.getElementById('challenge-running')||document.getElementById('cf-challenge')||document.getElementById('cf-wrapper')||document.querySelector('.cf-turnstile'));})()",
                            ) { result ->
                                if (result == "true") {
                                    challengeFound.set(true)
                                } else if (!challengeFound.get() && !cloudflareBypassed.get()) {
                                    latch.countDown()
                                }
                            }
                        }
                    }

                    override fun onReceivedErrorCompat(
                        view: WebView,
                        errorCode: Int,
                        description: String?,
                        failingUrl: String,
                        isMainFrame: Boolean,
                    ) {
                        if (isMainFrame) {
                            if (isCloudflareErrorCode(errorCode)) {
                                // Found the Cloudflare challenge page.
                                challengeFound.set(true)
                            } else {
                                // Unlock thread, the challenge wasn't found.
                                latch.countDown()
                            }
                        }
                    }
                }

            webView?.loadUrl(origRequestUrl, headers)
        }

        latch.awaitFor15Seconds()

        executor.execute {
            if (!cloudflareBypassed.get()) {
                isWebViewOutdated.set(webView?.isOutdated() == true)
                if (isWebViewOutdated.get()) {
                    context.toast(R.string.please_update_webview, Toast.LENGTH_LONG)
                }
            }

            webView?.run {
                stopLoading()
                destroy()
            }
        }

        // Throw exception if we failed to bypass Cloudflare
        if (!cloudflareBypassed.get()) {
            throw CloudflareBypassException()
        }
    }

    internal companion object {
        internal val ERROR_CODES = listOf(403, 503)
        private val SERVER_CHECK = arrayOf("cloudflare-nginx", "cloudflare")
        private val COOKIE_NAMES = listOf("cf_clearance")

        internal fun isCloudflareErrorCode(code: Int): Boolean = code in ERROR_CODES

        internal fun hasChallengeMarkers(document: org.jsoup.nodes.Document): Boolean =
            document.getElementById("challenge-error-title") != null ||
                document.getElementById("challenge-error-text") != null ||
                document.getElementById("challenge-form") != null ||
                document.getElementById("challenge-running") != null ||
                document.getElementById("cf-challenge") != null ||
                document.getElementById("cf-wrapper") != null ||
                document.getElementsByClass("cf-turnstile").isNotEmpty() ||
                document.title().contains("Just a moment", ignoreCase = true) ||
                document.title().contains("Attention Required", ignoreCase = true)
    }
}

private class CloudflareBypassException : Exception()
