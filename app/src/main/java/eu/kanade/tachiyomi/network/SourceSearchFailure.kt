package eu.kanade.tachiyomi.network

import eu.kanade.tachiyomi.network.interceptor.CloudflareVerificationRequiredException
import eu.kanade.tachiyomi.network.interceptor.RateLimitWaitException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** A broken extension must not crash its host or expose its implementation error text. */
internal class ExtensionCompatibilityException : IOException("EXTENSION_INCOMPATIBLE")

/** Stable, non-sensitive error categories for the shared search boundary. */
internal enum class SourceSearchFailure {
    VERIFICATION_REQUIRED,
    RATE_LIMITED,
    AUTH_REQUIRED,
    BLOCKED,
    CONNECTION,
    UNAVAILABLE,
    EXTENSION_INCOMPATIBLE,
    UNKNOWN,
    ;

    fun asException(): IOException = IOException(name)

    companion object {
        fun from(error: Throwable): SourceSearchFailure {
            val causes = generateSequence(error) { it.cause }.take(8).toList()
            if (causes.any { it is LinkageError || it is ExtensionCompatibilityException }) return EXTENSION_INCOMPATIBLE
            if (causes.any { it is CloudflareVerificationRequiredException }) return VERIFICATION_REQUIRED
            if (causes.any { it is RateLimitWaitException }) return RATE_LIMITED
            val code = causes.filterIsInstance<HttpException>().firstOrNull()?.code
            return when {
                code == 429 -> RATE_LIMITED
                code == 401 -> AUTH_REQUIRED
                code == 403 || code == 451 -> BLOCKED
                code != null && code in 500..599 -> UNAVAILABLE
                causes.any { it is UnknownHostException || it is ConnectException || it is SocketTimeoutException } -> CONNECTION
                else -> UNKNOWN
            }
        }

        fun fromToken(token: String): SourceSearchFailure = entries.firstOrNull { it.name == token } ?: UNKNOWN
    }
}
