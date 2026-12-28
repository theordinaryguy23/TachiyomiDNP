package eu.kanade.tachiyomi.data.sync

import android.content.Context
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.database.models.CategoryImpl
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.History
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.database.models.MangaCategory
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Additive migration of legacy Firestore records. Explicitly initiated by the
 * signed-in user. No Firestore writes, deletes, watermark updates or remote ID
 * reuse; all four reads must complete before editing local data.
 */
internal class LegacySyncRecovery(private val context: Context, private val db: DatabaseHelper) {
    data class Outcome(val imported: Int, val skipped: Int)

    suspend fun importLegacyData(userId: String): Outcome {
        val auth = GoogleAuthManager(context)
        check(auth.getUserId() == userId) { "Legacy sync account changed" }
        val firestore = FirebaseFirestore.getInstance()
        val root = firestore.collection("users").document(userId)
        val mangaDocs = root.collection("library_mangas").get(Source.SERVER).await().documents
        val categoryDocs = root.collection("library_categories").get(Source.SERVER).await().documents
        val relationDocs = root.collection("library_manga_categories").get(Source.SERVER).await().documents
        val historyDocs = root.collection("history").get(Source.SERVER).await().documents
        val coroutine = currentCoroutineContext()
        coroutine.ensureActive()
        check(auth.getUserId() == userId) { "Legacy sync account changed" }

        var imported = 0
        var skipped = 0
        // Malformed old documents remain remote for a future migration; never
        // guess which local manga a device-local numeric ID belongs to.
        val mangas = mangaDocs.mapNotNull {
            runCatching { it.toObject(LibraryMangaSyncData::class.java) }.getOrNull()
                ?.takeIf { entry -> entry.url.isNotBlank() && entry.title.isNotBlank() }
                ?: run { skipped++; null }
        }
        val categories = categoryDocs.mapNotNull {
            runCatching { it.toObject(CategorySyncData::class.java) }.getOrNull()
                ?.takeIf { entry -> entry.name.isNotBlank() }
                ?: run { skipped++; null }
        }
        val relations = relationDocs.mapNotNull {
            runCatching { it.toObject(MangaCategorySyncData::class.java) }.getOrNull()
                ?.takeIf { entry -> entry.mangaUrl.isNotBlank() && entry.categoryName.isNotBlank() }
                ?: run { skipped++; null }
        }
        val history = historyDocs.mapNotNull {
            runCatching { it.toObject(HistorySyncData::class.java) }.getOrNull()
                ?.takeIf { entry -> entry.mangaUrl.isNotBlank() && entry.chapterUrl.isNotBlank() }
                ?: run { skipped++; null }
        }

        db.inTransaction {
            for (remote in mangas) {
                coroutine.ensureActive()
                val local = db.getManga(remote.url, remote.source).executeAsBlocking()
                if (local == null) {
                    val newManga = Manga.create(remote.url, remote.title, remote.source).apply {
                        favorite = remote.favorite
                        date_added = remote.dateAdded
                        last_update = remote.lastUpdate
                        viewer_flags = remote.viewerFlags
                        chapter_flags = remote.chapterFlags
                    }
                    checkNotNull(db.insertManga(newManga).executeAsBlocking().insertedId())
                    imported++
                } else if (remote.favorite && !local.favorite) {
                    // Explicit recovery may add favorites; never remove or replace
                    // the local user's settings, categories or reading progress.
                    local.favorite = true
                    db.updateManga(local).executeAsBlocking()
                    imported++
                }
            }
            for (remote in categories) {
                coroutine.ensureActive()
                val existing = db.getCategories().executeAsBlocking().any {
                    SyncKeyHelper.normalizeCategoryName(it.name) == SyncKeyHelper.normalizeCategoryName(remote.name)
                }
                if (!existing) {
                    val category = CategoryImpl().apply {
                        name = remote.name
                        // Append new categories without colliding with local order.
                        order = (db.getCategories().executeAsBlocking().maxOfOrNull { it.order } ?: 0) + 1
                    }
                    checkNotNull(db.insertCategory(category).executeAsBlocking().insertedId())
                    imported++
                }
            }
            for (remote in relations) {
                coroutine.ensureActive()
                val manga = db.getManga(remote.mangaUrl, remote.source).executeAsBlocking()
                val category = db.getCategories().executeAsBlocking().firstOrNull {
                    SyncKeyHelper.normalizeCategoryName(it.name) == SyncKeyHelper.normalizeCategoryName(remote.categoryName)
                }
                val mangaId = manga?.id
                val categoryId = category?.id
                if (manga == null || category == null || mangaId == null || categoryId == null) {
                    skipped++
                    continue
                }
                if (db.getMangaCategory(mangaId, categoryId.toLong()).executeAsBlocking() == null) {
                    db.insertMangaCategory(MangaCategory.create(manga, category)).executeAsBlocking()
                    imported++
                }
            }
            for (remote in history) {
                coroutine.ensureActive()
                var manga = db.getManga(remote.mangaUrl, remote.source).executeAsBlocking()
                if (manga == null && remote.mangaTitle.isNotBlank()) {
                    val draft = Manga.create(remote.mangaUrl, remote.mangaTitle, remote.source)
                    draft.id = checkNotNull(db.insertManga(draft).executeAsBlocking().insertedId())
                    manga = draft
                    imported++
                }
                val mangaId = manga?.id
                if (mangaId == null) {
                    skipped++
                    continue
                }
                var chapter = db.getChapter(remote.chapterUrl, mangaId).executeAsBlocking()
                if (chapter == null && remote.chapterName.isNotBlank()) {
                    val draft = Chapter.create().apply {
                        manga_id = mangaId
                        url = remote.chapterUrl
                        name = remote.chapterName
                    }
                    draft.id = checkNotNull(db.insertChapter(draft).executeAsBlocking().insertedId())
                    chapter = draft
                    imported++
                }
                val chapterId = chapter?.id
                if (chapter == null || chapterId == null) {
                    skipped++
                    continue
                }
                val existing = db.getHistoryByChapterId(chapterId).executeAsBlocking()
                val merged = existing ?: History.create(chapter)
                if (existing == null || remote.lastRead > merged.last_read || remote.timeRead > merged.time_read) {
                    merged.last_read = maxOf(merged.last_read, remote.lastRead)
                    merged.time_read = maxOf(merged.time_read, remote.timeRead)
                    db.upsertHistoryLastRead(merged).executeAsBlocking()
                    imported++
                }
            }
            coroutine.ensureActive()
            check(auth.getUserId() == userId) { "Legacy sync account changed" }
        }
        return Outcome(imported, skipped)
    }
}
