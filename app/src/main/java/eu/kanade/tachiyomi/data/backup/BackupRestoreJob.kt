package eu.kanade.tachiyomi.data.backup

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.localeContext
import eu.kanade.tachiyomi.util.system.notificationManager
import eu.kanade.tachiyomi.util.system.tryToSetForeground
import eu.kanade.tachiyomi.util.system.withIOContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import java.io.File

class BackupRestoreJob(
    val context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    private val notifier = BackupNotifier(context.localeContext)
    private val restorer = BackupRestorer(context, notifier)

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = notifier.showRestoreProgress(progress = -1).build()
        val id = Notifications.ID_RESTORE_PROGRESS
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(id, notification)
        }
    }

    override suspend fun doWork(): Result {
        tryToSetForeground()

        return withIOContext {
            // One work ID owns one file. A duplicate request cannot replace an
            // active worker's file or cancel a restore half-way through.
            val cloudAccount = inputData.getString(KEY_CLOUD_ACCOUNT)
            val stage = cloudAccount?.let { File(context.cacheDir, "drive-restore-$id.tachibk") }
            try {
                val uri = if (cloudAccount != null && stage != null) {
                    GoogleDriveSyncHelper.downloadSnapshot(context, cloudAccount, stage)
                    ensureActive()
                    check(cloudAccount == GoogleDriveSyncHelper.accountKey()) { "Google account changed" }
                    Uri.fromFile(stage)
                } else {
                    Uri.parse(inputData.getString(BackupConst.EXTRA_URI) ?: return@withIOContext Result.failure())
                }
                ensureActive()
                val errors = BackupOperationGate.database.withLock {
                    ensureActive()
                    if (cloudAccount != null) {
                        check(cloudAccount == GoogleDriveSyncHelper.accountKey()) { "Google account changed" }
                    }
                    restorer.restoreBackup(uri)
                }
                if (errors == 0) Result.success() else Result.failure(workDataOf("restoreErrors" to errors))
            } catch (e: CancellationException) {
                notifier.showRestoreError(context.getString(R.string.restoring_backup_canceled))
                throw e
            } catch (e: Exception) {
                runCatching { restorer.writeErrorLog() }
                notifier.showRestoreError(e.message)
                Result.failure()
            } finally {
                stage?.delete()
                context.notificationManager.cancel(Notifications.ID_RESTORE_PROGRESS)
            }
        }
    }

    companion object {
        private const val TAG = "BackupRestorer"
        private const val KEY_CLOUD_ACCOUNT = "cloudAccountFingerprint"

        fun start(context: Context, uri: Uri) {
            val request = OneTimeWorkRequestBuilder<BackupRestoreJob>()
                .addTag(TAG)
                .setInputData(workDataOf(BackupConst.EXTRA_URI to uri.toString()))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(TAG, ExistingWorkPolicy.KEEP, request)
        }

        fun startFromCloud(context: Context): Boolean {
            val account = GoogleDriveSyncHelper.accountKey() ?: return false
            val request = OneTimeWorkRequestBuilder<BackupRestoreJob>()
                .addTag(TAG)
                .setInputData(workDataOf(KEY_CLOUD_ACCOUNT to account))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(TAG, ExistingWorkPolicy.KEEP, request)
            return true
        }

        fun stop(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(TAG)
        }

        fun isRunning(context: Context) =
            WorkManager.getInstance(context).getWorkInfosForUniqueWork(TAG).get().any { !it.state.isFinished }
    }
}
