package eu.kanade.tachiyomi.ui.webview

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Restrict source-provided browsing context to the origin the source declares. */
internal object SourceWebViewPolicy {
    fun sameOrigin(first: HttpUrl, second: HttpUrl): Boolean =
        first.scheme == second.scheme && first.host == second.host && first.port == second.port

    // WebView owns cookies and navigation. Never supply raw auth, cookie, referrer, API key or
    // arbitrary custom headers through loadUrl, which may automatically follow redirects.
    fun initialHeaders(baseUrl: String, targetUrl: String, headers: Map<String, String>): Map<String, String> {
        val base = baseUrl.toHttpUrlOrNull() ?: return emptyMap()
        val target = targetUrl.toHttpUrlOrNull() ?: return emptyMap()
        if (!sameOrigin(base, target)) return emptyMap()
        return headers.filterKeys { it.equals("Accept", true) || it.equals("Accept-Language", true) }
    }

    fun canNavigate(url: String): Boolean =
        url.toHttpUrlOrNull() != null || url.startsWith("blob:https://") || url.startsWith("blob:http://")
}
