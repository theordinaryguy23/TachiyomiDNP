package eu.kanade.tachiyomi.data.sync

import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.database.models.CategoryImpl
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.database.models.MangaCategory
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import timber.log.Timber

/**
 * Manages syncing library state (manga, categories, favorites) between devices via Firestore.
 *
 * Firestore structure (odd segments for collections, even segments for documents):
 *   users/{userId}/library_mangas/m_{hash} -> { mangaId, source, url, title, favorite, dateAdded, lastUpdate, viewerFlags, chapterFlags, updatedAt }
 *   users/{userId}/library_categories/c_{hash} -> { categoryId, name, order, updatedAt }
 *   users/{userId}/library_manga_categories/mc_{mangaHash}_{catHash} -> { mangaId, categoryId, source, mangaUrl, categoryName, updatedAt }
 */
class LibrarySyncManager(
    private val db: DatabaseHelper,
    private val preferences: PreferencesHelper,
) {
    companion object {
        private const val COLLECTION_USERS = "users"
        private const val COLLECTION_MANGAS = "library_mangas"
        private const val COLLECTION_CATEGORIES = "library_categories"
        private const val COLLECTION_MANGA_CATEGORIES = "library_manga_categories"
    }

    private val firestore by lazy { FirebaseFirestore.getInstance() }

    /**
     * Uploads a single manga's library entry to Firestore.
     */
    suspend fun uploadManga(userId: String, manga: Manga) {
        if (manga.url.isBlank()) return
        try {
            val data = hashMapOf(
                "mangaId" to (manga.id ?: 0L),
                "source" to manga.source,
                "url" to manga.url,
                "title" to manga.title,
                "favorite" to manga.favorite,
                "dateAdded" to manga.date_added,
                "lastUpdate" to manga.last_update,
                "viewerFlags" to manga.viewer_flags,
                "chapterFlags" to manga.chapter_flags,
                "updatedAt" to Timestamp.now(),
            )
            getMangaDoc(userId, manga.source, manga.url)
                .set(data, SetOptions.merge())
                .await()
            Timber.d("Uploaded manga: ${manga.title}")
        } catch (e: Exception) {
            Timber.e(e, "Failed to upload manga: ${manga.title}")
        }
    }

    /**
     * Downloads all library manga from Firestore for a user.
     * Legacy documents without a natural URL key are skipped to avoid cross-device ID collisions.
     */
    suspend fun downloadMangas(userId: String): List<LibraryMangaSyncData> {
        return try {
            val collectionPath = "$COLLECTION_USERS/$userId/$COLLECTION_MANGAS"
            val snapshot = firestore.collection(collectionPath)
                .get()
                .await()
            snapshot.documents.mapNotNull { doc ->
                val parsed = doc.toObject(LibraryMangaSyncData::class.java) ?: return@mapNotNull null
                if (parsed.url.isBlank()) return@mapNotNull null
                parsed
            }
        } catch (e: Exception) {
            Timber.e(e, "Failed to download mangas")
            emptyList()
        }
    }

    /**
     * Uploads local library manga to Firestore (full sync), including previously synced
     * entries that were unfavorited locally so removals propagate across devices.
     */
    suspend fun uploadAllMangas(userId: String) {
        try {
            val existingKeys = try {
                firestore.collection("$COLLECTION_USERS/$userId/$COLLECTION_MANGAS")
                    .get()
                    .await()
                    .documents
                    .map { it.id }
                    .toSet()
            } catch (e: Exception) {
                Timber.w(e, "Could not fetch existing cloud manga keys; uploading favorites only")
                emptySet()
            }

            val mangasToUpload = db.getMangas().executeAsBlocking().filter { manga ->
                manga.url.isNotBlank() && (
                    manga.favorite ||
                        existingKeys.contains(SyncKeyHelper.mangaKey(manga.source, manga.url))
                    )
            }

            val uploadTimestamp = Timestamp.now()
            var count = 0
            val batches = mangasToUpload.chunked(500)
            for (batch in batches) {
                val writeBatch = firestore.batch()
                batch.forEach { manga ->
                    val data = hashMapOf(
                        "mangaId" to (manga.id ?: 0L),
                        "source" to manga.source,
                        "url" to manga.url,
                        "title" to manga.title,
                        "favorite" to manga.favorite,
                        "dateAdded" to manga.date_added,
                        "lastUpdate" to manga.last_update,
                        "viewerFlags" to manga.viewer_flags,
                        "chapterFlags" to manga.chapter_flags,
                        "updatedAt" to uploadTimestamp,
                    )
                    writeBatch.set(getMangaDoc(userId, manga.source, manga.url), data, SetOptions.merge())
                }
                writeBatch.commit().await()
                count += batch.size
            }
            val uploadedMillis = uploadTimestamp.toDate().time
            if (uploadedMillis > preferences.lastLibrarySyncTime().get()) {
                preferences.lastLibrarySyncTime().set(uploadedMillis)
            }
            Timber.d("Full library sync: uploaded $count manga entries")
        } catch (e: Exception) {
            Timber.e(e, "Failed to upload all mangas")
        }
    }

    /**
     * Merges remote manga library with local using natural (source, url) keys.
     * For each remote manga:
     * - If exists locally: sync favorite status, date_added, and flags when remote is newer than last sync watermark
     * - If not exists locally: insert with SQLite-assigned local ID, preserving remote favorite status
     * Returns number of entries merged/updated.
     */
    suspend fun mergeMangas(userId: String): Int {
        val remoteMangas = downloadMangas(userId)
        if (remoteMangas.isEmpty()) return 0

        val lastSyncMillis = preferences.lastLibrarySyncTime().get()
        var maxRemoteUpdatedMillis = lastSyncMillis
        var mergedCount = 0

        for (remote in remoteMangas) {
            try {
                val localManga = db.getManga(remote.url, remote.source).executeAsBlocking()
                val updatedMillis = remote.updatedAt?.toDate()?.time ?: 0L
                if (updatedMillis > maxRemoteUpdatedMillis) {
                    maxRemoteUpdatedMillis = updatedMillis
                }

                if (localManga == null) {
                    // Manga not in local library — let SQLite assign a local ID
                    val newManga = Manga.create(remote.url, remote.title, remote.source).apply {
                        favorite = remote.favorite
                        date_added = remote.dateAdded
                        last_update = remote.lastUpdate
                        viewer_flags = remote.viewerFlags
                        chapter_flags = remote.chapterFlags
                    }
                    db.insertManga(newManga).executeAsBlocking()
                    mergedCount++
                } else if (SyncKeyHelper.isRemoteNewer(updatedMillis, lastSyncMillis)) {
                    val hasChanges =
                        localManga.favorite != remote.favorite ||
                            localManga.date_added != remote.dateAdded ||
                            localManga.viewer_flags != remote.viewerFlags ||
                            localManga.chapter_flags != remote.chapterFlags
                    if (hasChanges) {
                        localManga.favorite = remote.favorite
                        localManga.date_added = remote.dateAdded
                        localManga.viewer_flags = remote.viewerFlags
                        localManga.chapter_flags = remote.chapterFlags
                        db.updateManga(localManga).executeAsBlocking()
                        mergedCount++
                    }
                }
            } catch (e: Exception) {
                Timber.e(e, "Failed to merge manga: ${remote.title}")
            }
        }
        if (maxRemoteUpdatedMillis > lastSyncMillis) {
            preferences.lastLibrarySyncTime().set(maxRemoteUpdatedMillis)
        }
        Timber.d("Library merge complete: $mergedCount entries updated/added")
        return mergedCount
    }

    /**
     * Uploads all categories to Firestore keyed by normalized category name.
     */
    suspend fun uploadCategories(userId: String) {
        try {
            val categories = db.getCategories().executeAsBlocking().filter { it.name.isNotBlank() }
            val uploadTimestamp = Timestamp.now()
            val batches = categories.chunked(500)
            for (batch in batches) {
                val writeBatch = firestore.batch()
                batch.forEach { category ->
                    val categoryId = category.id?.toLong() ?: 0L
                    val data = hashMapOf(
                        "categoryId" to categoryId,
                        "name" to category.name,
                        "order" to category.order,
                        "updatedAt" to uploadTimestamp,
                    )
                    writeBatch.set(getCategoryDoc(userId, category.name), data, SetOptions.merge())
                }
                writeBatch.commit().await()
            }
            val uploadedMillis = uploadTimestamp.toDate().time
            if (uploadedMillis > preferences.lastCategorySyncTime().get()) {
                preferences.lastCategorySyncTime().set(uploadedMillis)
            }
            Timber.d("Uploaded ${categories.size} categories")
        } catch (e: Exception) {
            Timber.e(e, "Failed to upload categories")
        }
    }

    /**
     * Downloads categories from Firestore.
     * Legacy documents without a category name are skipped.
     */
    suspend fun downloadCategories(userId: String): List<CategorySyncData> {
        return try {
            val snapshot = firestore.collection("$COLLECTION_USERS/$userId/$COLLECTION_CATEGORIES")
                .get()
                .await()
            snapshot.documents.mapNotNull { doc ->
                val parsed = doc.toObject(CategorySyncData::class.java) ?: return@mapNotNull null
                if (parsed.name.isBlank()) return@mapNotNull null
                parsed
            }
        } catch (e: Exception) {
            Timber.e(e, "Failed to download categories")
            emptyList()
        }
    }

    /**
     * Merges remote categories with local by normalized name.
     * Creates missing categories with SQLite-assigned IDs and updates order only when remote is newer.
     */
    suspend fun mergeCategories(userId: String): Int {
        val remoteCategories = downloadCategories(userId)
        if (remoteCategories.isEmpty()) return 0

        val lastSyncMillis = preferences.lastCategorySyncTime().get()
        var maxRemoteUpdatedMillis = lastSyncMillis
        val localByName = db.getCategories().executeAsBlocking()
            .associateBy { SyncKeyHelper.normalizeCategoryName(it.name) }
            .toMutableMap()

        var mergedCount = 0
        for (remote in remoteCategories) {
            try {
                val normalizedName = SyncKeyHelper.normalizeCategoryName(remote.name)
                val updatedMillis = remote.updatedAt?.toDate()?.time ?: 0L
                if (updatedMillis > maxRemoteUpdatedMillis) {
                    maxRemoteUpdatedMillis = updatedMillis
                }

                val localCategory = localByName[normalizedName]
                if (localCategory == null) {
                    // Category doesn't exist locally — let SQLite assign a local ID
                    val newCategory = CategoryImpl().apply {
                        name = remote.name
                        order = remote.order
                    }
                    db.insertCategory(newCategory).executeAsBlocking()
                    localByName[normalizedName] = newCategory
                    mergedCount++
                } else if (
                    SyncKeyHelper.isRemoteNewer(updatedMillis, lastSyncMillis) &&
                    localCategory.order != remote.order
                ) {
                    localCategory.order = remote.order
                    db.updateCategory(localCategory).executeAsBlocking()
                    mergedCount++
                }
            } catch (e: Exception) {
                Timber.e(e, "Failed to merge category: ${remote.name}")
            }
        }
        if (maxRemoteUpdatedMillis > lastSyncMillis) {
            preferences.lastCategorySyncTime().set(maxRemoteUpdatedMillis)
        }
        Timber.d("Categories merge complete: $mergedCount entries updated/added")
        return mergedCount
    }

    /**
     * Uploads manga-category relationships keyed by natural (source, mangaUrl, categoryName) keys.
     */
    suspend fun uploadMangaCategories(userId: String) {
        try {
            val mangasById = db.getMangas().executeAsBlocking()
                .mapNotNull { m -> m.id?.let { it to m } }
                .toMap()
            val categoriesById = db.getCategories().executeAsBlocking()
                .mapNotNull { c -> c.id?.toLong()?.let { it to c } }
                .toMap()
            val mangaCategories = db.getMangaCategories().executeAsBlocking()

            val uploadTimestamp = Timestamp.now()
            val resolvedPairs = mangaCategories.mapNotNull { mc ->
                val manga = mangasById[mc.manga_id] ?: return@mapNotNull null
                val category = categoriesById[mc.category_id.toLong()] ?: return@mapNotNull null
                if (manga.url.isBlank() || category.name.isBlank()) return@mapNotNull null
                Triple(mc, manga, category)
            }

            val batches = resolvedPairs.chunked(500)
            for (batch in batches) {
                val writeBatch = firestore.batch()
                batch.forEach { (mc, manga, category) ->
                    val data = hashMapOf(
                        "mangaId" to mc.manga_id,
                        "categoryId" to mc.category_id,
                        "source" to manga.source,
                        "mangaUrl" to manga.url,
                        "categoryName" to category.name,
                        "updatedAt" to uploadTimestamp,
                    )
                    writeBatch.set(
                        getMangaCategoryDoc(userId, manga.source, manga.url, category.name),
                        data,
                        SetOptions.merge(),
                    )
                }
                writeBatch.commit().await()
            }
            Timber.d("Uploaded ${resolvedPairs.size} manga-category relationships")
        } catch (e: Exception) {
            Timber.e(e, "Failed to upload manga-categories")
        }
    }

    /**
     * Downloads manga-category relationships from Firestore.
     * Legacy documents without natural keys are skipped.
     */
    suspend fun downloadMangaCategories(userId: String): List<MangaCategorySyncData> {
        return try {
            val snapshot = firestore.collection("$COLLECTION_USERS/$userId/$COLLECTION_MANGA_CATEGORIES")
                .get()
                .await()
            snapshot.documents.mapNotNull { doc ->
                val parsed = doc.toObject(MangaCategorySyncData::class.java) ?: return@mapNotNull null
                if (parsed.mangaUrl.isBlank() || parsed.categoryName.isBlank()) return@mapNotNull null
                parsed
            }
        } catch (e: Exception) {
            Timber.e(e, "Failed to download manga-categories")
            emptyList()
        }
    }

    /**
     * Merges manga-category relationships by resolving local manga and category records
     * via natural keys. Skips relationships whose target manga or category does not exist locally.
     */
    suspend fun mergeMangaCategories(userId: String): Int {
        val remote = downloadMangaCategories(userId)
        if (remote.isEmpty()) return 0

        val categoriesByName = db.getCategories().executeAsBlocking()
            .associateBy { SyncKeyHelper.normalizeCategoryName(it.name) }

        var mergedCount = 0
        for (item in remote) {
            try {
                val localManga = db.getManga(item.mangaUrl, item.source).executeAsBlocking() ?: continue
                val localMangaId = localManga.id ?: continue
                val localCategory = categoriesByName[SyncKeyHelper.normalizeCategoryName(item.categoryName)] ?: continue
                val localCategoryId = localCategory.id?.toLong() ?: continue

                val exists = db.getMangaCategory(localMangaId, localCategoryId).executeAsBlocking()
                if (exists == null) {
                    db.insertMangaCategory(MangaCategory.create(localManga, localCategory)).executeAsBlocking()
                    mergedCount++
                }
            } catch (e: Exception) {
                Timber.e(e, "Failed to merge manga-category: ${item.mangaUrl} -> ${item.categoryName}")
            }
        }
        Timber.d("Manga-categories merge complete: $mergedCount entries added")
        return mergedCount
    }

    /**
     * Deletes all library data for the user from Firestore.
     */
    suspend fun clearCloudLibrary(userId: String) {
        try {
            val collections = listOf(COLLECTION_MANGAS, COLLECTION_CATEGORIES, COLLECTION_MANGA_CATEGORIES)
            for (collection in collections) {
                val docs = firestore.collection("$COLLECTION_USERS/$userId/$collection")
                    .get()
                    .await()
                docs.documents.chunked(500).forEach { chunk ->
                    val batch = firestore.batch()
                    chunk.forEach { batch.delete(it.reference) }
                    batch.commit().await()
                }
            }
            preferences.lastLibrarySyncTime().set(0L)
            preferences.lastCategorySyncTime().set(0L)
            Timber.d("Cleared all cloud library for user: $userId")
        } catch (e: Exception) {
            Timber.e(e, "Failed to clear cloud library")
        }
    }

    private fun getMangaDoc(userId: String, source: Long, url: String) =
        firestore.document("$COLLECTION_USERS/$userId/$COLLECTION_MANGAS/${SyncKeyHelper.mangaKey(source, url)}")

    private fun getCategoryDoc(userId: String, name: String) =
        firestore.document("$COLLECTION_USERS/$userId/$COLLECTION_CATEGORIES/${SyncKeyHelper.categoryKey(name)}")

    private fun getMangaCategoryDoc(userId: String, source: Long, mangaUrl: String, categoryName: String) =
        firestore.document(
            "$COLLECTION_USERS/$userId/$COLLECTION_MANGA_CATEGORIES/${SyncKeyHelper.mangaCategoryKey(source, mangaUrl, categoryName)}",
        )
}

/**
 * Data class for syncing manga library entries.
 */
data class LibraryMangaSyncData(
    val mangaId: Long = 0L,
    val source: Long = 0L,
    val url: String = "",
    val title: String = "",
    val favorite: Boolean = false,
    val dateAdded: Long = 0L,
    val lastUpdate: Long = 0L,
    val viewerFlags: Int = 0,
    val chapterFlags: Int = 0,
    val updatedAt: Timestamp? = null,
)

/**
 * Data class for syncing categories.
 */
data class CategorySyncData(
    val categoryId: Long = 0L,
    val name: String = "",
    val order: Int = 0,
    val updatedAt: Timestamp? = null,
)

/**
 * Data class for syncing manga-category relationships.
 */
data class MangaCategorySyncData(
    val mangaId: Long = 0L,
    val categoryId: Long = 0L,
    val source: Long = 0L,
    val mangaUrl: String = "",
    val categoryName: String = "",
    val updatedAt: Timestamp? = null,
)
