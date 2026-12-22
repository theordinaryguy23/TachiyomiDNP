package eu.kanade.tachiyomi.data.sync

import java.security.MessageDigest
import java.util.Locale

/**
 * Generates deterministic, Firestore-safe natural keys for cross-device cloud sync
 * so records never collide on device-local SQLite auto-increment IDs.
 */
object SyncKeyHelper {
    fun normalizeUrl(url: String): String = url.trim()

    fun normalizeCategoryName(name: String): String = name.trim().lowercase(Locale.ROOT)

    fun mangaKey(source: Long, url: String): String =
        "m_${sha256Hex("$source|${normalizeUrl(url)}").take(32)}"

    fun categoryKey(name: String): String =
        "c_${sha256Hex(normalizeCategoryName(name)).take(32)}"

    fun mangaCategoryKey(source: Long, mangaUrl: String, categoryName: String): String {
        val mangaPart = sha256Hex("$source|${normalizeUrl(mangaUrl)}").take(16)
        val catPart = sha256Hex(normalizeCategoryName(categoryName)).take(16)
        return "mc_${mangaPart}_$catPart"
    }

    fun historyKey(source: Long, mangaUrl: String, chapterUrl: String): String =
        "h_${sha256Hex("$source|${normalizeUrl(mangaUrl)}|${normalizeUrl(chapterUrl)}").take(32)}"

    fun resolveMergedTimeRead(localTimeRead: Long, remoteTimeRead: Long): Long =
        maxOf(localTimeRead, remoteTimeRead)

    /**
     * Returns true when a remote record's cloud update timestamp is newer than the last
     * successful sync watermark recorded on this device.
     */
    fun isRemoteNewer(remoteUpdatedMillis: Long, lastSyncMillis: Long): Boolean {
        if (remoteUpdatedMillis <= 0L) return false
        return remoteUpdatedMillis > lastSyncMillis
    }

    internal fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                val hex = (b.toInt() and 0xff).toString(16)
                if (hex.length == 1) append('0')
                append(hex)
            }
        }
    }
}
