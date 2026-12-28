package eu.kanade.tachiyomi.data.download.model

import androidx.annotation.StringRes
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.interceptor.CloudflareVerificationRequiredException
import eu.kanade.tachiyomi.network.interceptor.RateLimitWaitException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Localized chapter failure. Never display a URL, header, or raw exception in the UI. */
enum class DownloadFailure(@StringRes val message: Int, val priority: Int) {
    UNKNOWN(R.string.could_not_download_unexpected_error, 0),
    MISSING_PAGES(R.string.download_failure_pages, 1),
    SAVE_FAILED(R.string.download_failure_save, 2),
    INVALID_LOCATION(R.string.invalid_download_location, 3),
    NO_PAGES(R.string.no_pages_found, 4),
    NETWORK(R.string.download_failure_network, 5),
    HTTP(R.string.download_failure_http, 6),
    ACCESS_DENIED(R.string.download_failure_access, 7),
    RATE_LIMITED(R.string.download_failure_rate_limit, 8),
    VERIFICATION_REQUIRED(R.string.download_failure_verify, 9),
    LOW_SPACE(R.string.couldnt_download_low_space, 10),
    STORAGE_PERMISSION(R.string.download_failure_permission, 11),
    INTERRUPTED(R.string.download_failure_interrupted, 1),
    ;

    companion object {
        fun classify(error: Throwable, fallback: DownloadFailure): DownloadFailure =
            when (error) {
                is CloudflareVerificationRequiredException -> VERIFICATION_REQUIRED
                is RateLimitWaitException -> RATE_LIMITED
                is HttpException -> when (error.code) {
                    429 -> RATE_LIMITED
                    401, 403 -> ACCESS_DENIED
                    else -> HTTP
                }
                is SecurityException -> STORAGE_PERMISSION
                is SocketTimeoutException, is ConnectException, is SocketException, is UnknownHostException -> NETWORK
                else -> fallback
            }
    }
}
