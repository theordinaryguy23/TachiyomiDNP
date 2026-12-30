package eu.kanade.tachiyomi.data.updater

/** Pure routing/recovery rules; Android remains the final install authority. */
internal object OtaInstallPolicy {
    const val MANUAL_SESSION = -1
    const val TIMEOUT_MS = 120_000L

    fun useSession(sdk: Int, manufacturer: String, miuiOrHyperOs: Boolean): Boolean =
        sdk >= 31 && !miuiOrHyperOs &&
            manufacturer.lowercase(java.util.Locale.ROOT) !in setOf("xiaomi", "redmi", "poco")

    fun mayAbandon(userRetry: Boolean, active: Boolean?): Boolean =
        userRetry || active == false

    enum class Recovery { INSTALLED, READY, WAIT_FOR_CONFIRMATION, WAIT_FOR_SESSION, RESOLVE_STALLED, MISSING_APK }

    fun recover(
        installedVersion: Long,
        targetVersion: Long,
        hasApk: Boolean,
        sessionId: Int,
        sessionExists: Boolean,
        awaitingConfirmation: Boolean,
        timedOut: Boolean,
    ): Recovery = when {
        installedVersion >= targetVersion -> Recovery.INSTALLED
        sessionId != MANUAL_SESSION && sessionExists && awaitingConfirmation -> Recovery.WAIT_FOR_CONFIRMATION
        sessionId != MANUAL_SESSION && sessionExists && !timedOut -> Recovery.WAIT_FOR_SESSION
        sessionId != MANUAL_SESSION && sessionExists -> Recovery.RESOLVE_STALLED
        !hasApk -> Recovery.MISSING_APK
        else -> Recovery.READY
    }
}
