package eu.kanade.tachiyomi.data.track

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import timber.log.Timber
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.TimeUnit

class DelayedTrackingUpdateJob(
    context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val preferences = Injekt.get<PreferencesHelper>()
        val snapshot = DelayedTrackingQueue.snapshot(preferences)
        if (snapshot.isEmpty()) return@withContext Result.success()

        val validEntries = snapshot.mapNotNull(DelayedTrackingQueue::parse)
        // Malformed legacy values cannot be sent. Never erase another entry along with them.
        DelayedTrackingQueue.acknowledge(preferences, snapshot - validEntries.map { it.raw }.toSet())
        if (validEntries.isEmpty()) return@withContext Result.success()

        val db = Injekt.get<DatabaseHelper>()
        val trackManager = Injekt.get<TrackManager>()
        var retryNeeded = false

        for ((mangaId, entries) in validEntries.groupBy { it.mangaId }) {
            ensureActive()
            val manga = db.getManga(mangaId).executeAsBlocking()
            if (manga == null) {
                // A deleted manga has no local tracking target; continue with the other titles.
                DelayedTrackingQueue.acknowledge(preferences, entries.map { it.raw }.toSet())
                continue
            }
            val trackList = db.getTracks(manga).executeAsBlocking()
            for ((syncId, requests) in entries.groupBy { it.syncId }) {
                ensureActive()
                val request = requests.maxBy { it.chapter }
                val rawEntries = requests.map { it.raw }.toSet()
                val service = trackManager.getService(syncId)
                val track = trackList.find { it.sync_id == syncId }
                if (service == null || track == null || request.chapter <= track.last_chapter_read) {
                    // Removed binding or progress already synced online: do not send a stale update.
                    DelayedTrackingQueue.acknowledge(preferences, rawEntries)
                    continue
                }
                // Logged-out services cannot usefully retry. Keep the pending entry for a future
                // tracking request, without waking the radio repeatedly against an absent account.
                if (!service.isLogged) continue
                if (request.raw !in DelayedTrackingQueue.snapshot(preferences)) continue

                try {
                    track.last_chapter_read = request.chapter
                    service.update(track, true)
                    db.insertTrack(track).executeAsBlocking()
                    DelayedTrackingQueue.acknowledge(preferences, rawEntries)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.e(e)
                    // Do not discard a failed item or erase newer entries from the live preference.
                    retryNeeded = true
                }
            }
        }
        when {
            retryNeeded && runAttemptCount < 3 -> Result.retry()
            retryNeeded -> Result.failure()
            else -> Result.success()
        }
    }

    companion object {
        private const val TAG = "DelayedTrackingUpdate"

        fun setupTask(context: Context) {
            val constraints =
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            val request =
                OneTimeWorkRequestBuilder<DelayedTrackingUpdateJob>()
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 20, TimeUnit.SECONDS)
                    .addTag(TAG)
                    .build()

            WorkManager
                .getInstance(context)
                .enqueueUniqueWork(TAG, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
