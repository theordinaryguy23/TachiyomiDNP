package eu.kanade.tachiyomi.data.sync

import android.content.Context
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.database.models.History
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.database.models.MangaChapterHistory
import eu.kanade.tachiyomi.data.database.tables.ChapterTable
import eu.kanade.tachiyomi.data.database.tables.HistoryTable
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import timber.log.Timber
import java.util.Date

/**
 * Manages syncing reading history between devices via Firestore.
 *
 * Firestore structure:
 *   users/{userId}/history/h_{hash} -> { source, mangaId, mangaTitle, mangaUrl, chapterId, chapterUrl, chapterName, lastRead, timeRead, updatedAt }
 */
class HistorySyncManager(
    private val db: DatabaseHelper,
    private val preferences: PreferencesHelper,
) {
    companion object {
        private const val COLLECTION_USERS = "users"
        private const val COLLECTION_HISTORY = "history"
    }

    private val firestore: FirebaseFirestore by lazy { FirebaseFirestore.getInstance() }

    /**
     * Uploads a single history entry to Firestore when a chapter is read.
     * Called from ReaderViewModel after saving history locally.
     */
    suspend fun uploadHistoryEntry(userId: String, history: History, manga: Manga) {
        if (manga.url.isBlank()) return
        try {
            val chapter = db.getChapter(history.chapter_id).executeAsBlocking() ?: return
            if (chapter.url.isBlank()) return
            val data = hashMapOf(
                "source" to manga.source,
                "mangaId" to (manga.id ?: 0L),
                "mangaTitle" to manga.title,
                "mangaUrl" to manga.url,
                "chapterId" to history.chapter_id,
                "chapterUrl" to chapter.url,
                "chapterName" to chapter.name,
                "lastRead" to history.last_read,
                "timeRead" to history.time_read,
                "updatedAt" to Timestamp.now(),
            )
            getHistoryDoc(userId, manga.source, manga.url, chapter.url)
                .set(data, SetOptions.merge())
                .await()
            Timber.d("Uploaded history: ${manga.title} - ${chapter.name}")
        } catch (e: Exception) {
            Timber.e(e, "Failed to upload history entry")
        }
    }

    /**
     * Downloads all history entries from Firestore for a user.
     * Legacy documents lacking mangaUrl or chapterUrl are skipped to avoid cross-device ID collisions.
     */
    suspend fun downloadHistoryEntries(userId: String): List<HistorySyncData> {
        return try {
            val snapshot = firestore.collection("$COLLECTION_USERS/$userId/$COLLECTION_HISTORY")
                .get()
                .await()
            snapshot.documents.mapNotNull { doc ->
                val parsed = doc.toObject(HistorySyncData::class.java) ?: return@mapNotNull null
                if (parsed.mangaUrl.isBlank() || parsed.chapterUrl.isBlank()) return@mapNotNull null
                parsed
            }
        } catch (e: Exception) {
            Timber.e(e, "Failed to download history entries")
            emptyList()
        }
    }

    /**
     * Uploads all local history to Firestore (full sync).
     * Uses batch writes for efficiency.
     */
    suspend fun uploadAllHistory(userId: String) {
        try {
            val recentHistory = db.getAllRecentsTypes(
                search = "",
                includeRead = true,
                endless = true,
                offset = 0,
                isResuming = false,
                customLimit = 10000,
            ).executeAsBlocking()

            val validEntries = recentHistory.filter {
                it.manga.url.isNotBlank() && it.chapter.url.isNotBlank()
            }
            val uploadTimestamp = Timestamp.now()
            var count = 0
            val batches = validEntries.chunked(500)
            for (batch in batches) {
                val writeBatch = firestore.batch()
                batch.forEach { item ->
                    val chapterId = item.history.chapter_id
                    val data = hashMapOf(
                        "source" to item.manga.source,
                        "mangaId" to (item.manga.id ?: 0L),
                        "mangaTitle" to item.manga.title,
                        "mangaUrl" to item.manga.url,
                        "chapterId" to chapterId,
                        "chapterUrl" to item.chapter.url,
                        "chapterName" to item.chapter.name,
                        "lastRead" to item.history.last_read,
                        "timeRead" to item.history.time_read,
                        "updatedAt" to uploadTimestamp,
                    )
                    writeBatch.set(
                        getHistoryDoc(userId, item.manga.source, item.manga.url, item.chapter.url),
                        data,
                        SetOptions.merge(),
                    )
                }
                writeBatch.commit().await()
                count += batch.size
            }
            Timber.d("Full sync: uploaded $count history entries")
        } catch (e: Exception) {
            Timber.e(e, "Failed to upload all history")
        }
    }

    /**
     * Merges remote history with local history using natural (source, mangaUrl, chapterUrl) keys.
     * For each remote entry:
     * - Resolves local manga and chapter via natural keys
     * - Inserts missing history rows if the chapter exists locally
     * - Preserves the maximum last_read and time_read across devices
     * Returns the number of entries merged/updated.
     */
    suspend fun mergeHistory(userId: String): Int {
        val remoteEntries = downloadHistoryEntries(userId)
        if (remoteEntries.isEmpty()) return 0

        var mergedCount = 0
        for (remote in remoteEntries) {
            try {
                val localManga = db.getManga(remote.mangaUrl, remote.source).executeAsBlocking() ?: continue
                val localMangaId = localManga.id ?: continue
                val localChapter = db.getChapter(remote.chapterUrl, localMangaId).executeAsBlocking() ?: continue
                val localChapterId = localChapter.id ?: continue
                val localHistory = db.getHistoryByChapterId(localChapterId).executeAsBlocking()

                if (localHistory == null) {
                    val newHistory = History.create(localChapter).apply {
                        last_read = remote.lastRead
                        time_read = remote.timeRead
                    }
                    db.upsertHistoryLastRead(newHistory).executeAsBlocking()
                    mergedCount++
                } else if (
                    remote.lastRead > localHistory.last_read ||
                    remote.timeRead > localHistory.time_read
                ) {
                    val updatedHistory = History.create(localChapter).apply {
                        id = localHistory.id
                        last_read = maxOf(localHistory.last_read, remote.lastRead)
                        time_read = SyncKeyHelper.resolveMergedTimeRead(localHistory.time_read, remote.timeRead)
                    }
                    db.upsertHistoryLastRead(updatedHistory).executeAsBlocking()
                    mergedCount++
                }
            } catch (e: Exception) {
                Timber.e(e, "Failed to merge history for ${remote.mangaUrl} / ${remote.chapterUrl}")
            }
        }
        Timber.d("Merge complete: $mergedCount entries updated")
        return mergedCount
    }

    /**
     * Deletes all cloud history for the user.
     */
    suspend fun clearCloudHistory(userId: String) {
        try {
            val docs = firestore.collection("$COLLECTION_USERS/$userId/$COLLECTION_HISTORY")
                .get()
                .await()
            docs.documents.chunked(500).forEach { chunk ->
                val batch = firestore.batch()
                chunk.forEach { batch.delete(it.reference) }
                batch.commit().await()
            }
            Timber.d("Cleared all cloud history for user: $userId")
        } catch (e: Exception) {
            Timber.e(e, "Failed to clear cloud history")
        }
    }

    /**
     * Returns the Firestore document reference for a history entry by natural keys.
     */
    private fun getHistoryDoc(userId: String, source: Long, mangaUrl: String, chapterUrl: String) =
        firestore.document(
            "$COLLECTION_USERS/$userId/$COLLECTION_HISTORY/${SyncKeyHelper.historyKey(source, mangaUrl, chapterUrl)}",
        )
}

/**
 * Data class for syncing history entries to/from Firestore.
 */
data class HistorySyncData(
    val source: Long = 0L,
    val mangaId: Long? = null,
    val mangaTitle: String = "",
    val mangaUrl: String = "",
    val chapterId: Long = 0L,
    val chapterUrl: String = "",
    val chapterName: String = "",
    val lastRead: Long = 0L,
    val timeRead: Long = 0L,
    val updatedAt: Timestamp? = null,
)
