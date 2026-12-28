package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/** Fail before transmitting any credentials to a cleartext first-party endpoint. */
internal class RequireHttpsInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!request.url.isHttps) throw IOException("HTTPS connection required")
        return chain.proceed(request)
    }
}
