package eu.kanade.tachiyomi.data.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notificationManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Keep the Worker class name so WorkManager can safely resolve jobs queued by
 * older versions. Their old sync_type payloads are retired no-ops; only the
 * explicit read-only recovery action is executable.
 */
class SyncWorker(
    context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (inputData.getString(KEY_SYNC_TYPE) != RECOVERY) {
            return@withContext Result.success()
        }
        val userId = inputData.getString(KEY_USER_ID) ?: return@withContext Result.failure()
        if (GoogleAuthManager(applicationContext).getUserId() != userId) return@withContext Result.failure()

        try {
            notify(ID_SYNC_PROGRESS, applicationContext.getString(R.string.legacy_sync_recovery_importing), ongoing = true)
            val outcome = LegacySyncRecovery(applicationContext, Injekt.get<DatabaseHelper>()).importLegacyData(userId)
            notify(
                ID_SYNC_COMPLETE,
                applicationContext.getString(R.string.legacy_sync_recovery_result, outcome.imported, outcome.skipped),
            )
            if (outcome.skipped == 0) Result.success() else Result.failure(workDataOf("skipped" to outcome.skipped))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // No record IDs, manga names or account tokens in notifications/logs.
            notify(ID_SYNC_COMPLETE, applicationContext.getString(R.string.legacy_sync_recovery_error))
            Result.failure()
        } finally {
            applicationContext.notificationManager.cancel(ID_SYNC_PROGRESS)
        }
    }

    private fun notify(id: Int, message: String, ongoing: Boolean = false) {
        val context = applicationContext
        val channel = if (ongoing) Notifications.CHANNEL_BACKUP_RESTORE_PROGRESS else Notifications.CHANNEL_BACKUP_RESTORE_COMPLETE
        val builder = context.notificationBuilder(channel) {
            setSmallIcon(R.drawable.ic_tachij2k_notification)
            setContentTitle(context.getString(R.string.legacy_sync_recovery))
            setContentText(message)
            setOngoing(ongoing)
            setAutoCancel(!ongoing)
        }
        context.notificationManager.notify(id, builder.build())
    }

    companion object {
        private const val LEGACY_PERIODIC = "history_sync"
        private const val RECOVERY = "legacy_cloud_recovery"
        private const val KEY_USER_ID = "user_id"
        private const val KEY_SYNC_TYPE = "sync_type"
        private const val ID_SYNC_PROGRESS = -510
        private const val ID_SYNC_COMPLETE = -511

        fun cancelPeriodic(context: Context) {
            // Preserve preferences, authentication and remote records.
            WorkManager.getInstance(context).cancelUniqueWork(LEGACY_PERIODIC)
        }

        fun startRecovery(context: Context, userId: String) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setInputData(workDataOf(KEY_USER_ID to userId, KEY_SYNC_TYPE to RECOVERY))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(RECOVERY, ExistingWorkPolicy.KEEP, request)
        }
    }
}
