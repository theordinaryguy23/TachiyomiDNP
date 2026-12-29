package eu.kanade.tachiyomi.data.updater

import android.app.Activity
import android.app.Notification
import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.localeContext
import eu.kanade.tachiyomi.util.system.notificationManager
import eu.kanade.tachiyomi.util.system.toast
import timber.log.Timber
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * A single persisted self-update attempt. No extension session is inspected or
 * abandoned. A staged APK was already checked by AppDownloadInstallJob.
 * Calls from the worker, startup, and the non-exported receiver are serialized.
 */
internal object OtaInstallState {
    private const val ID = "ota_self_session"
    private const val APK = "ota_self_apk"
    private const val VERSION = "ota_self_version"
    private const val TIME = "ota_self_started"
    private const val CONFIRM = "ota_self_confirmation"

    const val RETRY_ACTION = "${BuildConfig.APPLICATION_ID}.OTA_RETRY"
    const val CANCEL_ACTION = "${BuildConfig.APPLICATION_ID}.OTA_CANCEL"
    const val EXTRA_ATTEMPT = "ota_attempt"

    internal data class Attempt(
        val sessionId: Int,
        val apkName: String,
        val version: Long,
        val started: Long,
        val awaiting: Boolean = false,
    ) {
        fun file(context: Context): File? =
            apkName.takeIf { it.startsWith("update-") && it.endsWith(".apk") && File(it).name == it }
                ?.let { File(File(context.cacheDir, "app_updates"), it) }
    }

    private fun prefs(context: Context) = PreferenceManager.getDefaultSharedPreferences(context)
    private fun notifier(context: Context) = AppUpdateNotifier(context.localeContext)

    private fun hasReadyNotification(context: Context): Boolean =
        context.notificationManager.activeNotifications.any {
            it.id == Notifications.ID_INSTALL &&
                it.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ==
                context.localeContext.getString(R.string.ota_ready_to_install)
        }

    @Synchronized
    fun read(context: Context): Attempt? {
        val p = prefs(context)
        val name = p.getString(APK, null) ?: return null
        return Attempt(p.getInt(ID, OtaInstallPolicy.MANUAL_SESSION), name, p.getLong(VERSION, 0L), p.getLong(TIME, 0L), p.getBoolean(CONFIRM, false))
    }

    @Synchronized
    fun save(context: Context, attempt: Attempt) {
        check(prefs(context).edit().putInt(ID, attempt.sessionId)
            .putString(APK, attempt.apkName).putLong(VERSION, attempt.version)
            .putLong(TIME, attempt.started).putBoolean(CONFIRM, attempt.awaiting).commit()) {
            "Could not persist OTA attempt"
        }
    }

    @Synchronized
    fun clear(context: Context, deleteApk: Boolean) {
        val file = read(context)?.file(context)
        prefs(context).edit {
            remove(ID); remove(APK); remove(VERSION); remove(TIME); remove(CONFIRM)
            remove(AppDownloadInstallJob.NOTIFY_ON_INSTALL_KEY)
        }
        notifier(context).cancelInstallNotification()
        notifier(context).cancel()
        if (deleteApk) file?.delete()
    }

    @Synchronized
    fun ready(context: Context, attempt: Attempt) {
        val file = attempt.file(context)
        if (file == null || !file.isFile) {
            clear(context, false)
            notifier(context).onInstallUnavailable()
            return
        }
        save(context, attempt.copy(sessionId = OtaInstallPolicy.MANUAL_SESSION, awaiting = false))
        notifier(context).cancel()
        // Android enqueues notifications asynchronously. Cancel an older visible
        // install-state notification once, not a ready notification still being posted.
        if (attempt.sessionId != OtaInstallPolicy.MANUAL_SESSION &&
            context.notificationManager.activeNotifications.any { it.id == Notifications.ID_INSTALL }
        ) {
            notifier(context).cancelInstallNotification()
        }
        notifier(context).onDownloadFinished(file.getUriCompat(context))
    }

    @Synchronized
    fun commitIfCurrent(context: Context, sessionId: Int, commit: () -> Unit) {
        if (read(context)?.sessionId != sessionId) throw kotlinx.coroutines.CancellationException("OTA cancelled")
        commit()
    }

    @Synchronized
    fun confirmation(context: Context, sessionId: Int, intent: Intent?) {
        val attempt = read(context)?.takeIf { it.sessionId == sessionId } ?: return
        if (intent == null) {
            notifier(context).onInstallStalled(sessionId)
            return
        }
        save(context, attempt.copy(awaiting = true))
        notifier(context).cancelInstallNotification()
        notifier(context).onInstallConfirmation(sessionId, intent)
    }

    @Synchronized
    fun terminal(context: Context, sessionId: Int, success: Boolean) {
        val attempt = read(context)?.takeIf { it.sessionId == sessionId } ?: return
        if (success) {
            val notify = prefs(context).getBoolean(AppDownloadInstallJob.NOTIFY_ON_INSTALL_KEY, false)
            clear(context, true)
            if (notify) notifier(context).onInstallFinished()
        } else {
            // A terminal failure/abort ends the OS session. Retain the verified file.
            ready(context, attempt)
        }
    }

    /**
     * Reconcile without blindly creating another session. The only session we
     * may abandon is our own persisted self-update attempt. If Android does not
     * allow it, show an actionable stalled state instead of duplicating commits.
     */
    @Synchronized
    fun reconcile(context: Context, timeout: Boolean = false, userRetry: Boolean = false, expectedSessionId: Int? = null): Boolean {
        val attempt = read(context) ?: return false
        if (expectedSessionId != null && attempt.sessionId != expectedSessionId) return false
        val installer = context.packageManager.packageInstaller
        val file = attempt.file(context)
        val session = if (attempt.sessionId == OtaInstallPolicy.MANUAL_SESSION) null
            else runCatching { installer.getSessionInfo(attempt.sessionId) }
        val exists = session?.let { it.isFailure || it.getOrNull() != null } ?: false
        val expired = timeout || userRetry ||
            System.currentTimeMillis() - attempt.started >= OtaInstallPolicy.TIMEOUT_MS
        when (OtaInstallPolicy.recover(BuildConfig.VERSION_CODE.toLong(), attempt.version, file?.isFile == true,
            attempt.sessionId, exists, attempt.awaiting && !userRetry, expired)) {
            OtaInstallPolicy.Recovery.INSTALLED -> {
                clear(context, true)
                return false
            }
            OtaInstallPolicy.Recovery.READY -> {
                if (attempt.sessionId != OtaInstallPolicy.MANUAL_SESSION ||
                    !hasReadyNotification(context)) {
                    ready(context, attempt)
                }
            }
            OtaInstallPolicy.Recovery.MISSING_APK -> {
                clear(context, false)
                notifier(context).onInstallUnavailable()
                return false
            }
            OtaInstallPolicy.Recovery.WAIT_FOR_CONFIRMATION -> {
                // The system PendingIntent survives our process. If it disappeared,
                // explicitly let the user recover the session rather than launching in background.
                if (context.notificationManager.activeNotifications.none { it.id == Notifications.ID_INSTALL }) {
                    notifier(context).onInstallStalled(attempt.sessionId)
                }
            }
            OtaInstallPolicy.Recovery.WAIT_FOR_SESSION -> Unit
            OtaInstallPolicy.Recovery.RESOLVE_STALLED -> {
                // Do not interrupt actively progressing platform installation on a timer.
                // An explicit Retry may resolve/abandon it; the OS still decides.
                if (OtaInstallPolicy.mayAbandon(userRetry, session?.getOrNull()?.isActive)) {
                    runCatching { installer.abandonSession(attempt.sessionId) }
                }
                val gone = runCatching { installer.getSessionInfo(attempt.sessionId) == null }.getOrDefault(false)
                if (gone) {
                    ready(context, attempt)
                } else {
                    notifier(context).onInstallStalled(attempt.sessionId)
                }
            }
        }
        return true
    }

    @Synchronized
    fun cancel(context: Context, sessionId: Int) {
        val attempt = read(context)?.takeIf { it.sessionId == sessionId } ?: return
        if (sessionId != OtaInstallPolicy.MANUAL_SESSION) {
            val installer = context.packageManager.packageInstaller
            runCatching { installer.abandonSession(sessionId) }.onFailure { Timber.w(it, "OTA cancel failed") }
            if (!runCatching { installer.getSessionInfo(sessionId) == null }.getOrDefault(false)) {
                notifier(context).onInstallStalled(sessionId)
                return
            }
        }
        clear(context, true)
    }

    @Synchronized
    fun openReady(activity: Activity): Boolean {
        val attempt = read(activity) ?: return false
        if (attempt.sessionId != OtaInstallPolicy.MANUAL_SESSION) {
            val visible = activity.notificationManager.activeNotifications.any { it.id == Notifications.ID_INSTALL }
            reconcile(activity, userRetry = !visible, expectedSessionId = attempt.sessionId)
            if (read(activity)?.sessionId == OtaInstallPolicy.MANUAL_SESSION) return openReady(activity)
            activity.toast(R.string.ota_check_notification)
            return true
        }
        val file = attempt.file(activity)
        if (file == null || !file.isFile || attempt.version <= BuildConfig.VERSION_CODE) {
            clear(activity, true)
            return false
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(file.getUriCompat(activity), "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { activity.startActivity(intent) }
            .onFailure { activity.toast(R.string.could_not_install_update) }
        return true
    }

    fun schedule(context: Context, sessionId: Int) {
        val request = OneTimeWorkRequestBuilder<OtaInstallRecoveryJob>()
            .setInitialDelay(OtaInstallPolicy.TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(EXTRA_ATTEMPT to sessionId))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("ota-self-recovery-$sessionId", ExistingWorkPolicy.REPLACE, request)
    }
}

class OtaInstallRecoveryJob(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val sessionId = inputData.getInt(OtaInstallState.EXTRA_ATTEMPT, OtaInstallPolicy.MANUAL_SESSION)
        if (OtaInstallState.read(applicationContext)?.sessionId == sessionId) {
            OtaInstallState.reconcile(applicationContext, timeout = true, expectedSessionId = sessionId)
        }
        return Result.success()
    }
}
