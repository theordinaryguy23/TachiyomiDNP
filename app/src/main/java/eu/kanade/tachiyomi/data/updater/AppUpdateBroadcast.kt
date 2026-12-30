package eu.kanade.tachiyomi.data.updater

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.preference.PreferenceManager
import eu.kanade.tachiyomi.util.system.localeContext

class AppUpdateBroadcast : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AppDownloadInstallJob.PACKAGE_INSTALLED_ACTION -> {
                if (!intent.hasExtra(PackageInstaller.EXTRA_STATUS)) return
                val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
                if (sessionId < 0 || OtaInstallState.read(context)?.sessionId != sessionId) return
                when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION ->
                        OtaInstallState.confirmation(context, sessionId, intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
                    PackageInstaller.STATUS_SUCCESS ->
                        OtaInstallState.terminal(context, sessionId, true)
                    PackageInstaller.STATUS_FAILURE, PackageInstaller.STATUS_FAILURE_ABORTED,
                    PackageInstaller.STATUS_FAILURE_BLOCKED, PackageInstaller.STATUS_FAILURE_CONFLICT,
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE, PackageInstaller.STATUS_FAILURE_INVALID,
                    PackageInstaller.STATUS_FAILURE_STORAGE ->
                        OtaInstallState.terminal(context, sessionId, false)
                }
            }
            OtaInstallState.RETRY_ACTION -> {
                val id = intent.getIntExtra(OtaInstallState.EXTRA_ATTEMPT, Int.MIN_VALUE)
                if (OtaInstallState.read(context)?.sessionId == id) OtaInstallState.reconcile(context, userRetry = true, expectedSessionId = id)
            }
            OtaInstallState.CANCEL_ACTION -> {
                val id = intent.getIntExtra(OtaInstallState.EXTRA_ATTEMPT, Int.MIN_VALUE)
                OtaInstallState.cancel(context, id)
            }
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                // Also clean legacy stale Installing notifications after updating from 1.9.8.
                val notify = PreferenceManager.getDefaultSharedPreferences(context)
                    .getBoolean(AppDownloadInstallJob.NOTIFY_ON_INSTALL_KEY, false)
                OtaInstallState.clear(context, true)
                AppDownloadInstallJob.stop(context)
                if (notify) AppUpdateNotifier(context.localeContext).onInstallFinished()
            }
        }
    }
}
