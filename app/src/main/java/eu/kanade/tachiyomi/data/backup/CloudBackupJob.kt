package eu.kanade.tachiyomi.data.backup

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.util.system.localeContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Local backup success is independent from this network-only full snapshot work. */
class CloudBackupJob(
    context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val expectedAccount = inputData.getString(KEY_ACCOUNT)
            ?: return@withContext Result.failure()
        val automatic = inputData.getBoolean(KEY_AUTOMATIC, false)
        if (expectedAccount != GoogleDriveSyncHelper.accountKey() ||
            (automatic && !GoogleDriveSyncHelper.isAutoSyncEnabled(context))) {
            return@withContext Result.failure()
        }

        val stage = File(context.cacheDir, "drive-backup-$id.tachibk")
        val notifier = BackupNotifier(context.localeContext)
        try {
            GoogleDriveSyncHelper.uploadFullSnapshot(context, expectedAccount, stage)
            notifier.showCloudBackupComplete()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (expectedAccount != GoogleDriveSyncHelper.accountKey()) return@withContext Result.failure()
            val transient = when (e) {
                is DriveHttpException -> e.status == 408 || e.status == 429 || e.status == 308 || e.status in 500..599
                is IOException -> true
                else -> false
            }
            // Do not spin on expired authorization, corrupted local backup or rejected accounts.
            if (transient && runAttemptCount < 3) {
                notifier.showCloudBackupRetry()
                Result.retry()
            } else {
                notifier.showCloudBackupError()
                Result.failure()
            }
        } finally {
            stage.delete()
        }
    }

    companion object {
        private const val PERIODIC = "DriveCloudBackup"
        private const val MANUAL = "$PERIODIC:manual"
        private const val KEY_ACCOUNT = "accountFingerprint"
        private const val KEY_AUTOMATIC = "automatic"
        private val networkConstraint = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun setupTask(context: Context, intervalHours: Int? = null, enabled: Boolean? = null) {
            val workManager = WorkManager.getInstance(context)
            val account = GoogleDriveSyncHelper.accountKey()
            val prefs = Injekt.get<PreferencesHelper>()
            if (account == null || !(enabled ?: prefs.googleSyncEnabled().get())) {
                workManager.cancelUniqueWork(PERIODIC)
                return
            }
            val interval = (intervalHours ?: prefs.backupInterval().get()).takeIf { it > 0 } ?: 24
            val request = PeriodicWorkRequestBuilder<CloudBackupJob>(interval.toLong(), TimeUnit.HOURS)
                .setInputData(workDataOf(KEY_ACCOUNT to account, KEY_AUTOMATIC to true))
                .setConstraints(networkConstraint)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            workManager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        fun startNow(context: Context): Boolean {
            val account = GoogleDriveSyncHelper.accountKey() ?: return false
            val request = OneTimeWorkRequestBuilder<CloudBackupJob>()
                .setInputData(workDataOf(KEY_ACCOUNT to account, KEY_AUTOMATIC to false))
                .setConstraints(networkConstraint)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(MANUAL, ExistingWorkPolicy.KEEP, request)
            return true
        }

        fun cancel(context: Context) {
            val manager = WorkManager.getInstance(context)
            manager.cancelUniqueWork(PERIODIC)
            manager.cancelUniqueWork(MANUAL)
        }
    }
}
