package eu.kanade.tachiyomi.data.track

import eu.kanade.tachiyomi.data.preference.PreferencesHelper

/**
 * Existing on-disk format is mangaId:syncId:chapterNumber. Acknowledge exact records
 * only: a newer reading event may replace an entry while a remote update is in flight.
 */
internal object DelayedTrackingQueue {
    data class Entry(val raw: String, val mangaId: Long, val syncId: Int, val chapter: Float)

    private val lock = Any()

    fun parse(raw: String): Entry? {
        val fields = raw.split(':')
        if (fields.size != 3) return null
        val mangaId = fields[0].toLongOrNull() ?: return null
        val syncId = fields[1].toIntOrNull() ?: return null
        val chapter = fields[2].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
        return Entry(raw, mangaId, syncId, chapter)
    }

    fun merge(existing: Set<String>, mangaId: Long, syncId: Int, chapter: Float): Set<String> {
        if (!chapter.isFinite()) return existing
        val matching = existing.mapNotNull(::parse).filter { it.mangaId == mangaId && it.syncId == syncId }
        val newestChapter = maxOf(chapter, matching.maxOfOrNull { it.chapter } ?: chapter)
        return (existing - matching.map { it.raw }.toSet()) + "$mangaId:$syncId:$newestChapter"
    }

    fun removeExact(existing: Set<String>, acknowledged: Set<String>): Set<String> = existing - acknowledged

    fun snapshot(preferences: PreferencesHelper): Set<String> =
        synchronized(lock) { preferences.trackingsToAddOnline().get().toSet() }

    fun enqueue(preferences: PreferencesHelper, mangaId: Long?, syncId: Int, chapter: Float): Boolean {
        if (mangaId == null || !chapter.isFinite()) return false
        synchronized(lock) {
            val pref = preferences.trackingsToAddOnline()
            val current = pref.get()
            val updated = merge(current, mangaId, syncId, chapter)
            if (updated != current) pref.set(updated)
        }
        return true
    }

    fun acknowledge(preferences: PreferencesHelper, rawEntries: Set<String>) {
        if (rawEntries.isEmpty()) return
        synchronized(lock) {
            val pref = preferences.trackingsToAddOnline()
            val current = pref.get()
            val updated = removeExact(current, rawEntries)
            if (updated != current) pref.set(updated)
        }
    }
}
