package eu.kanade.tachiyomi.ui.library

import eu.kanade.tachiyomi.data.database.tables.ChapterTable
import eu.kanade.tachiyomi.data.database.tables.HistoryTable
import eu.kanade.tachiyomi.data.database.tables.MangaTable

internal object LibraryResumeCandidateQuery {
    // Filter only after the recent-title cap, and group across all history (including read chapters).
    // Otherwise an older unfinished chapter could incorrectly replace the latest completed chapter.
    val sql: String
        get() = """
            SELECT manga_id, chapter_id
            FROM (
                SELECT m.${MangaTable.COL_ID} AS manga_id,
                       c.${ChapterTable.COL_ID} AS chapter_id,
                       m.${MangaTable.COL_FAVORITE} AS favorite,
                       c.${ChapterTable.COL_READ} AS chapter_read,
                       latest.last_read AS last_read
                FROM ${MangaTable.TABLE} AS m
                JOIN ${ChapterTable.TABLE} AS c ON m.${MangaTable.COL_ID} = c.${ChapterTable.COL_MANGA_ID}
                JOIN ${HistoryTable.TABLE} AS h ON c.${ChapterTable.COL_ID} = h.${HistoryTable.COL_CHAPTER_ID}
                JOIN (
                    SELECT c.${ChapterTable.COL_MANGA_ID} AS manga_id,
                           c.${ChapterTable.COL_ID} AS chapter_id,
                           MAX(h.${HistoryTable.COL_LAST_READ}) AS last_read
                    FROM ${ChapterTable.TABLE} AS c
                    JOIN ${HistoryTable.TABLE} AS h ON c.${ChapterTable.COL_ID} = h.${HistoryTable.COL_CHAPTER_ID}
                    GROUP BY c.${ChapterTable.COL_MANGA_ID}
                ) AS latest ON c.${ChapterTable.COL_MANGA_ID} = latest.manga_id
                    AND h.${HistoryTable.COL_CHAPTER_ID} = latest.chapter_id
                    AND latest.last_read > 0
                ORDER BY latest.last_read DESC
                LIMIT 50
            )
            WHERE favorite = 1 AND chapter_read = 0
            ORDER BY last_read DESC
        """.trimIndent()
}
