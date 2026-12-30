package eu.kanade.tachiyomi.data.updater

/**
 * Execution-time policy, not just a scheduling constraint: settings can change while work
 * is queued. A manual action never depends on an automatic-update preference.
 */
internal object AutomaticUpdatePolicy {
    fun appDownloadAllowed(automatic: Boolean, updateMode: Int): Boolean =
        !automatic || updateMode != AppDownloadInstallJob.NEVER

    fun extensionCheckAllowed(automatic: Boolean, checkEnabled: Boolean): Boolean =
        !automatic || checkEnabled
}
