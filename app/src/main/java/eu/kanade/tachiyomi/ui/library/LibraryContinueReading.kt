package eu.kanade.tachiyomi.ui.library

import com.pushtorefresh.storio.sqlite.queries.RawQuery
import eu.kanade.tachiyomi.data.database.DatabaseHelper
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.database.tables.ChapterTable
import eu.kanade.tachiyomi.data.database.tables.HistoryTable

internal data class LibraryResumeEntry(val manga: Manga, val chapter: Chapter)

/** Read-only, local history queries. Call from IO, and only outside incognito mode. */
internal object LibraryContinueReading {
    // Bound discovery to the user's most recent titles, then resolve the exact chapter ID
    // to avoid ambiguous chapter URL joins. No history is written by this feature.
    fun latest(db: DatabaseHelper): LibraryResumeEntry? =
        db.getRecentMangaLimit(offset = 50, isResuming = true).executeAsBlocking()
            .asSequence()
            .filter { it.manga.favorite && !it.chapter.read && it.history.last_read > 0L }
            .mapNotNull { recent ->
                val mangaId = recent.manga.id ?: return@mapNotNull null
                val chapterId = recent.history.chapter_id
                if (recent.chapter.id != chapterId) return@mapNotNull null
                resolve(db, mangaId, chapterId)
            }
            .firstOrNull()

    fun resolve(db: DatabaseHelper, mangaId: Long, chapterId: Long): LibraryResumeEntry? {
        val manga = db.getManga(mangaId).executeAsBlocking() ?: return null
        if (!manga.favorite) return null
        val chapter = db.getChapter(chapterId).executeAsBlocking() ?: return null
        if (chapter.manga_id != mangaId || chapter.read) return null
        val history = db.getHistoryByChapterId(chapterId).executeAsBlocking() ?: return null
        if (history.last_read <= 0L) return null
        return LibraryResumeEntry(manga, chapter)
    }

    /** Includes a first chapter in progress when the library's read count is still zero. */
    fun partialMangaIds(db: DatabaseHelper): Set<Long> {
        val c = ChapterTable
        val h = HistoryTable
        val query = """
            SELECT DISTINCT ${c.TABLE}.${c.COL_MANGA_ID}
            FROM ${c.TABLE}
            JOIN ${h.TABLE} ON ${h.TABLE}.${h.COL_CHAPTER_ID} = ${c.TABLE}.${c.COL_ID}
            WHERE ${c.TABLE}.${c.COL_READ} = 0
                AND ${h.TABLE}.${h.COL_LAST_READ} > 0
        """.trimIndent()
        return db.db.lowLevel().rawQuery(RawQuery.builder().query(query).build()).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getLong(0)) }
        }
    }
}
