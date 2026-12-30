package eu.kanade.tachiyomi.data.backup

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.util.system.localeContext
import eu.kanade.tachiyomi.util.system.notificationManager
import timber.log.Timber
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class BackupCreatorJob(
    private val context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val preferences = Injekt.get<PreferencesHelper>()
        val isAutoBackup = inputData.getBoolean(IS_AUTO_BACKUP_KEY, true)
        if (!BackupPreferencePolicy.localBackupAllowed(isAutoBackup, preferences.backupInterval().get())) {
            return@withContext Result.success()
        }
        val notifier = BackupNotifier(context.localeContext)
        val uri =
            inputData.getString(LOCATION_URI_KEY)?.let { Uri.parse(it) }
                ?: preferences.backupsDirectory().get().toUri()
        val flags = inputData.getInt(BACKUP_FLAGS_KEY, BackupConst.BACKUP_ALL)

        notifier.showBackupProgress()
        try {
            val location = BackupOperationGate.database.withLock {
                ensureActive()
                // An automatic backup may have been waiting behind a restore or manual backup.
                if (!BackupPreferencePolicy.localBackupAllowed(isAutoBackup, preferences.backupInterval().get())) {
                    return@withLock null
                }
                BackupCreator(context).createBackup(uri, flags, isAutoBackup)
            }
            ensureActive()
            if (location == null) return@withContext Result.success()
            if (!isAutoBackup) notifier.showBackupComplete(UniFile.fromUri(context, location.toUri()))
            // A local (possibly partial) export never becomes a cloud snapshot.
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e)
            if (!isAutoBackup) notifier.showBackupError(e.message)
            Result.failure()
        } finally {
            context.notificationManager.cancel(Notifications.ID_BACKUP_PROGRESS)
        }
    }

    companion object {
        fun isManualJobRunning(context: Context): Boolean {
            val list = WorkManager.getInstance(context).getWorkInfosByTag(TAG_MANUAL).get()
            return list.any { !it.state.isFinished }
        }

        fun setupTask(
            context: Context,
            prefInterval: Int? = null,
        ) {
            val preferences = Injekt.get<PreferencesHelper>()
            val interval = prefInterval ?: preferences.backupInterval().get()
            CloudBackupJob.setupTask(context, interval)
            val workManager = WorkManager.getInstance(context)
            if (interval > 0) {
                val request =
                    PeriodicWorkRequestBuilder<BackupCreatorJob>(
                        interval.toLong(),
                        TimeUnit.HOURS,
                        10,
                        TimeUnit.MINUTES,
                    ).addTag(TAG_AUTO)
                        .setInputData(workDataOf(IS_AUTO_BACKUP_KEY to true))
                        .build()

                workManager.enqueueUniquePeriodicWork(TAG_AUTO, ExistingPeriodicWorkPolicy.UPDATE, request)
            } else {
                workManager.cancelUniqueWork(TAG_AUTO)
            }
        }

        fun startNow(
            context: Context,
            uri: Uri,
            flags: Int,
        ) {
            val inputData =
                workDataOf(
                    IS_AUTO_BACKUP_KEY to false,
                    LOCATION_URI_KEY to uri.toString(),
                    BACKUP_FLAGS_KEY to flags,
                )
            val request =
                OneTimeWorkRequestBuilder<BackupCreatorJob>()
                    .addTag(TAG_MANUAL)
                    .setInputData(inputData)
                    .build()
            WorkManager.getInstance(context).enqueueUniqueWork(TAG_MANUAL, ExistingWorkPolicy.KEEP, request)
        }
    }
}

private const val TAG_AUTO = "BackupCreator"
private const val TAG_MANUAL = "$TAG_AUTO:manual"

private const val IS_AUTO_BACKUP_KEY = "is_auto_backup" // Boolean
private const val LOCATION_URI_KEY = "location_uri" // String
private const val BACKUP_FLAGS_KEY = "backup_flags" // Int
