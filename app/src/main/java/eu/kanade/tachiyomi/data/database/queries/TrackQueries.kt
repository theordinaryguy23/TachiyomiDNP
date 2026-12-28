package eu.kanade.tachiyomi.data.database.queries

import com.pushtorefresh.storio.sqlite.queries.DeleteQuery
import com.pushtorefresh.storio.sqlite.queries.Query
import eu.kanade.tachiyomi.data.database.DbProvider
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.database.tables.MangaTable
import eu.kanade.tachiyomi.data.database.tables.TrackTable
import eu.kanade.tachiyomi.data.track.TrackService

interface TrackQueries : DbProvider {
    fun getTracks(manga: Manga) = getTracks(manga.id)

    fun getTracks(mangaId: Long?) =
        db
            .get()
            .listOfObjects(Track::class.java)
            .withQuery(
                Query
                    .builder()
                    .table(TrackTable.TABLE)
                    .where("${TrackTable.COL_MANGA_ID} = ?")
                    .whereArgs(mangaId)
                    .build(),
            ).prepare()

    /** One snapshot for library filters/grouping instead of a database query for every title. */
    fun getLibraryTracks() =
        db
            .get()
            .listOfObjects(Track::class.java)
            .withQuery(
                Query
                    .builder()
                    .table(TrackTable.TABLE)
                    .where(
                        "${TrackTable.COL_MANGA_ID} IN (" +
                            "SELECT ${MangaTable.COL_ID} FROM ${MangaTable.TABLE} WHERE ${MangaTable.COL_FAVORITE} = 1)",
                    )
                    .orderBy("${TrackTable.COL_MANGA_ID}, ${TrackTable.COL_SYNC_ID}")
                    .build(),
            ).prepare()

    fun insertTrack(track: Track) = db.put().`object`(track).prepare()

    fun insertTracks(tracks: List<Track>) = db.put().objects(tracks).prepare()

    fun deleteTrackForManga(
        manga: Manga,
        sync: TrackService,
    ) = db
        .delete()
        .byQuery(
            DeleteQuery
                .builder()
                .table(TrackTable.TABLE)
                .where("${TrackTable.COL_MANGA_ID} = ? AND ${TrackTable.COL_SYNC_ID} = ?")
                .whereArgs(manga.id, sync.id)
                .build(),
        ).prepare()
}
